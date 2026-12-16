package com.hans.aura.remote

import io.ktor.server.netty.NettyApplicationEngine
import io.netty.channel.ChannelDuplexHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelOption
import io.netty.channel.ChannelPipeline
import io.netty.channel.ChannelPromise
import io.netty.channel.socket.ChannelInputShutdownEvent
import io.netty.handler.codec.http.HttpRequest
import io.netty.handler.codec.http.HttpResponse
import io.netty.handler.codec.http.HttpUtil
import io.netty.handler.codec.http.LastHttpContent
import io.netty.handler.timeout.ReadTimeoutHandler

internal const val READ_TIMEOUT_HANDLER = "readTimeout"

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
 * Ktor's Netty `requestReadTimeoutSeconds` installs a channel-wide read
 * timeout that would also cancel a long-running handler such as the 90 s
 * pairing consent wait, and its handler does not close an incomplete-request
 * socket. Release the timeout once the full request is decoded, and re-arm it
 * after a keep-alive response so a stalled next request still times out.
 *
 * Also drains half-closed clients: Netty drops a half-closed socket by default,
 * racing the response; with ALLOW_HALF_CLOSURE enabled, close it only once the
 * request has been answered (or immediately when no request was sent).
 */
internal class MirrorRequestTimeoutGate(private val timeoutSeconds: Int) : ChannelDuplexHandler() {
    private var requestSeen = false
    private var responsePending = false
    private var inputShutdown = false
    private var closeAfterResponse = false

    override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
        if (msg is HttpRequest) {
            requestSeen = true
            responsePending = true
        }
        if (msg is LastHttpContent) {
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
                responsePending = false
                if (!future.isSuccess || !ctx.channel().isActive) return@addListener
                if (closeAfterResponse || inputShutdown) {
                    ctx.close()
                } else if (ctx.pipeline().get(READ_TIMEOUT_HANDLER) == null) {
                    ctx.pipeline().addFirst(
                        READ_TIMEOUT_HANDLER,
                        ReadTimeoutHandler(timeoutSeconds)
                    )
                }
            }
        }
        ctx.write(msg, promise)
    }

    override fun userEventTriggered(ctx: ChannelHandlerContext, evt: Any) {
        if (evt is ChannelInputShutdownEvent) {
            inputShutdown = true
            if (!requestSeen || !responsePending) ctx.close()
        }
        ctx.fireUserEventTriggered(evt)
    }
}
