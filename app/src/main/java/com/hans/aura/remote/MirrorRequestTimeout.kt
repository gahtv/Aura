package com.hans.aura.remote

import io.ktor.server.netty.NettyApplicationEngine
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelDuplexHandler
import io.netty.channel.ChannelFutureListener
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelOption
import io.netty.channel.ChannelPipeline
import io.netty.channel.ChannelPromise
import io.netty.channel.socket.ChannelInputShutdownEvent
import io.netty.handler.codec.http.DefaultFullHttpRequest
import io.netty.handler.codec.http.DefaultFullHttpResponse
import io.netty.handler.codec.http.EmptyHttpHeaders
import io.netty.handler.codec.http.FullHttpRequest
import io.netty.handler.codec.http.HttpHeaderNames
import io.netty.handler.codec.http.HttpHeaderValues
import io.netty.handler.codec.http.HttpObjectAggregator
import io.netty.handler.codec.http.HttpResponse
import io.netty.handler.codec.http.HttpResponseStatus
import io.netty.handler.codec.http.HttpUtil
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.codec.http.LastHttpContent
import io.netty.handler.timeout.ReadTimeoutHandler
import io.netty.util.ReferenceCountUtil

internal const val READ_TIMEOUT_HANDLER = "readTimeout"
internal const val MAX_REQUEST_BODY_BYTES = 4_096
internal const val MAX_QUEUED_PIPELINED_REQUESTS = 8

internal fun NettyApplicationEngine.Configuration.configureMirrorTransport(
    readTimeoutSeconds: Int,
    maxInitialLineLength: Int,
    maxHeaderSize: Int
) {
    requestReadTimeoutSeconds = readTimeoutSeconds
    responseWriteTimeoutSeconds = 10
    this.maxInitialLineLength = maxInitialLineLength
    this.maxHeaderSize = maxHeaderSize
    configureBootstrap = { childOption(ChannelOption.ALLOW_HALF_CLOSURE, true) }
    // Ktor's read timeout is channel-wide and would cancel a suspended pairing
    // handler; aggregate full requests first (enforcing the 4 KiB body cap before
    // Ktor runs) and serialize one in-flight request per connection with a
    // request-scoped read timeout.
    channelPipelineConfig = { pipeline: ChannelPipeline ->
        pipeline.remove(READ_TIMEOUT_HANDLER)
        pipeline.addFirst(
            READ_TIMEOUT_HANDLER,
            ReadTimeoutHandler(readTimeoutSeconds)
        )
        pipeline.addAfter(
            "codec",
            "mirrorBodyAggregator",
            MirrorBodyAggregator(MAX_REQUEST_BODY_BYTES)
        )
        pipeline.addAfter(
            "mirrorBodyAggregator",
            "mirrorRequestTimeoutGate",
            MirrorRequestTimeoutGate(readTimeoutSeconds)
        )
        Unit
    }
}

private object OversizedRequestSentinel

/**
 * Buffers each HTTP request (including chunked bodies) up to [maxContentLength]
 * before Ktor sees it. Oversized messages emit [OversizedRequestSentinel] so
 * [MirrorRequestTimeoutGate] can return `413` in strict HTTP/1.1 response order.
 */
private class MirrorBodyAggregator(maxContentLength: Int) : HttpObjectAggregator(maxContentLength) {
    override fun handleOversizedMessage(ctx: ChannelHandlerContext, oversized: io.netty.handler.codec.http.HttpMessage) {
        ctx.fireChannelRead(OversizedRequestSentinel)
    }
}

/**
 * Serializes one in-flight [FullHttpRequest] per connection after [MirrorBodyAggregator]:
 * - Queues any extra pipelined requests that arrived in the same TCP read so
 *   Ktor only ever processes one request at a time per connection, flushing each
 *   completed response immediately in exact HTTP/1.1 order (including `413`s).
 * - Disarms the 2 s read timeout and pauses `autoRead` while a decoded request
 *   (e.g. a 90 s pairing consent wait) is awaiting its response, then re-arms
 *   the 2 s read timeout and resumes `autoRead` once the queue drains.
 * - Drains half-closed clients cleanly once all queued requests complete.
 */
internal class MirrorRequestTimeoutGate(private val timeoutSeconds: Int) : ChannelDuplexHandler() {
    private val queued = ArrayDeque<Any>()
    private var requestSeen = false
    private var responsePending = false
    private var inputShutdown = false
    private var closeAfterResponse = false

    override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
        if (msg is FullHttpRequest || msg === OversizedRequestSentinel) {
            requestSeen = true
            if (responsePending) {
                if (queued.size >= MAX_QUEUED_PIPELINED_REQUESTS) {
                    if (msg !== OversizedRequestSentinel) ReferenceCountUtil.release(msg)
                    closeAfterResponse = true
                    return
                }
                queued.addLast(msg)
                return
            }
            dispatchNext(ctx, msg)
            return
        }
        ctx.fireChannelRead(msg)
    }

    override fun read(ctx: ChannelHandlerContext) {
        // Suppress reads from upstream (including HttpObjectAggregator) while a
        // request is in flight so pipelined/incomplete requests cannot accumulate.
        if (responsePending) return
        ctx.read()
    }

    private fun dispatchNext(ctx: ChannelHandlerContext, msg: Any) {
        responsePending = true
        ctx.pipeline().get(READ_TIMEOUT_HANDLER)?.let { ctx.pipeline().remove(it) }
        ctx.channel().config().isAutoRead = false
        if (msg === OversizedRequestSentinel) {
            closeAfterResponse = true
            clearQueued()
            val response = DefaultFullHttpResponse(
                HttpVersion.HTTP_1_1,
                HttpResponseStatus.REQUEST_ENTITY_TOO_LARGE,
                Unpooled.EMPTY_BUFFER
            )
            response.headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store")
            response.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE)
            response.headers().set(HttpHeaderNames.CONTENT_LENGTH, 0)
            ctx.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE)
            return
        }
        val req = msg as FullHttpRequest
        // Mirror routes use query params only; discard the already-validated body
        // so Ktor never reads a CompositeByteBuf or double-releases the aggregated request.
        val strippedHeaders = req.headers().copy()
            .remove(HttpHeaderNames.TRANSFER_ENCODING)
            .set(HttpHeaderNames.CONTENT_LENGTH, 0)
        val bodyless = DefaultFullHttpRequest(
            req.protocolVersion(),
            req.method(),
            req.uri(),
            Unpooled.EMPTY_BUFFER,
            strippedHeaders,
            EmptyHttpHeaders.INSTANCE
        ).apply { decoderResult = req.decoderResult() }
        ReferenceCountUtil.release(req)
        ctx.fireChannelRead(bodyless)
    }

    override fun write(ctx: ChannelHandlerContext, msg: Any, promise: ChannelPromise) {
        if (msg is HttpResponse) {
            if (closeAfterResponse) {
                HttpUtil.setKeepAlive(msg, false)
            } else {
                closeAfterResponse = !HttpUtil.isKeepAlive(msg)
            }
        }
        if (msg is LastHttpContent) {
            promise.addListener { future ->
                responsePending = false
                if (!future.isSuccess || !ctx.channel().isActive) {
                    clearQueued()
                    return@addListener
                }
                if (closeAfterResponse) {
                    clearQueued()
                    ctx.close()
                } else if (queued.isNotEmpty()) {
                    dispatchNext(ctx, queued.removeFirst())
                } else if (inputShutdown) {
                    ctx.close()
                } else {
                    if (ctx.pipeline().get(READ_TIMEOUT_HANDLER) == null) {
                        ctx.pipeline().addFirst(
                            READ_TIMEOUT_HANDLER,
                            ReadTimeoutHandler(timeoutSeconds)
                        )
                    }
                    ctx.channel().config().isAutoRead = true
                    ctx.read()
                }
            }
            ctx.writeAndFlush(msg, promise)
            return
        }
        ctx.write(msg, promise)
    }

    override fun userEventTriggered(ctx: ChannelHandlerContext, evt: Any) {
        if (evt is ChannelInputShutdownEvent) {
            inputShutdown = true
            if (!requestSeen || (!responsePending && queued.isEmpty())) ctx.close()
        }
        ctx.fireUserEventTriggered(evt)
    }

    override fun channelInactive(ctx: ChannelHandlerContext) {
        clearQueued()
        super.channelInactive(ctx)
    }

    override fun handlerRemoved(ctx: ChannelHandlerContext) {
        clearQueued()
        super.handlerRemoved(ctx)
    }

    private fun clearQueued() {
        while (queued.isNotEmpty()) {
            val item = queued.removeFirst()
            if (item !== OversizedRequestSentinel) {
                io.netty.util.ReferenceCountUtil.release(item)
            }
        }
    }
}
