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
import io.netty.handler.codec.http.DefaultFullHttpResponse
import io.netty.handler.codec.http.HttpContent
import io.netty.handler.codec.http.HttpHeaderNames
import io.netty.handler.codec.http.HttpHeaderValues
import io.netty.handler.codec.http.HttpRequest
import io.netty.handler.codec.http.HttpResponse
import io.netty.handler.codec.http.HttpResponseStatus
import io.netty.handler.codec.http.HttpUtil
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.codec.http.LastHttpContent
import io.netty.handler.timeout.ReadTimeoutHandler
import io.netty.util.ReferenceCountUtil

internal const val READ_TIMEOUT_HANDLER = "readTimeout"
internal const val MAX_REQUEST_BODY_BYTES = 4_096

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
    // handler; replace it with a request-scoped gate (see MirrorRequestTimeoutGate).
    channelPipelineConfig = { pipeline: ChannelPipeline ->
        pipeline.remove(READ_TIMEOUT_HANDLER)
        pipeline.addFirst(
            READ_TIMEOUT_HANDLER,
            ReadTimeoutHandler(readTimeoutSeconds)
        )
        pipeline.addAfter(
            "codec",
            "mirrorRequestTimeoutGate",
            MirrorRequestTimeoutGate(readTimeoutSeconds)
        )
        Unit
    }
}

/**
 * Request-scoped Netty channel gate for MirrorServer:
 * 1. Scopes the 2 s read timeout strictly to request parsing, releasing it while
 *    any decoded request (such as a 90 s pairing consent wait) is awaiting its
 *    response, and re-arming it once all in-flight responses finish.
 * 2. Flushes each completed response immediately so HTTP/1.1 pipelined requests
 *    (e.g. `/health` + `/pair/request`) do not stall an earlier write behind a
 *    long-running handler and trip `responseWriteTimeoutSeconds`.
 * 3. Rejects request bodies larger than [MAX_REQUEST_BODY_BYTES] with `413`
 *    before they reach Ktor (mirror endpoints use query params, not bodies).
 * 4. Drains half-closed clients cleanly once pending responses finish.
 */
internal class MirrorRequestTimeoutGate(
    private val timeoutSeconds: Int,
    private val maxBodyBytes: Int = MAX_REQUEST_BODY_BYTES
) : ChannelDuplexHandler() {
    private var requestSeen = false
    private var readingRequest = false
    private var pendingResponses = 0
    private var bodyBytes = 0
    private var rejectingBody = false
    private var inputShutdown = false
    private var closeAfterResponse = false

    override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
        if (rejectingBody) {
            ReferenceCountUtil.release(msg)
            return
        }
        if (msg is HttpRequest) {
            requestSeen = true
            readingRequest = true
            bodyBytes = 0
            val declaredLength = HttpUtil.getContentLength(msg, -1L)
            if (declaredLength > maxBodyBytes) {
                rejectPayloadTooLarge(ctx, msg)
                return
            }
        }
        if (msg is HttpContent) {
            bodyBytes += msg.content().readableBytes()
            if (bodyBytes > maxBodyBytes) {
                rejectPayloadTooLarge(ctx, msg)
                return
            }
        }
        if (msg is LastHttpContent) {
            readingRequest = false
            pendingResponses++
            ctx.pipeline().get(READ_TIMEOUT_HANDLER)?.let { ctx.pipeline().remove(it) }
        }
        ctx.fireChannelRead(msg)
    }

    override fun write(ctx: ChannelHandlerContext, msg: Any, promise: ChannelPromise) {
        if (msg is HttpResponse) {
            closeAfterResponse = !HttpUtil.isKeepAlive(msg)
        }
        if (msg is LastHttpContent) {
            promise.addListener { future ->
                if (pendingResponses > 0) pendingResponses--
                if (!future.isSuccess || !ctx.channel().isActive) return@addListener
                if (closeAfterResponse || (inputShutdown && pendingResponses == 0)) {
                    ctx.close()
                } else if (pendingResponses == 0 && !readingRequest &&
                    ctx.pipeline().get(READ_TIMEOUT_HANDLER) == null
                ) {
                    ctx.pipeline().addFirst(
                        READ_TIMEOUT_HANDLER,
                        ReadTimeoutHandler(timeoutSeconds)
                    )
                }
            }
            // Flush each completed response immediately so a pipelined earlier response
            // (e.g. /health) is not held behind a later 90 s /pair/request handler.
            ctx.writeAndFlush(msg, promise)
            return
        }
        ctx.write(msg, promise)
    }

    override fun userEventTriggered(ctx: ChannelHandlerContext, evt: Any) {
        if (evt is ChannelInputShutdownEvent) {
            inputShutdown = true
            if (!requestSeen || (!readingRequest && pendingResponses == 0)) ctx.close()
        }
        ctx.fireUserEventTriggered(evt)
    }

    private fun rejectPayloadTooLarge(ctx: ChannelHandlerContext, msg: Any) {
        rejectingBody = true
        ReferenceCountUtil.release(msg)
        val response = DefaultFullHttpResponse(
            HttpVersion.HTTP_1_1,
            HttpResponseStatus.REQUEST_ENTITY_TOO_LARGE,
            Unpooled.EMPTY_BUFFER
        )
        response.headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store")
        response.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE)
        response.headers().set(HttpHeaderNames.CONTENT_LENGTH, 0)
        ctx.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE)
    }
}
