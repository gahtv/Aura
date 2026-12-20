package com.hans.aura.data.ha

import java.io.Closeable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * Live Home Assistant WebSocket subscription for one entity, reconnecting
 * with exponential backoff until closed or auth is rejected (`auth_invalid`).
 * Kept separate from [HomeAssistantClient] so the REST client and stream
 * lifecycle stay small.
 */
internal class HomeAssistantStateStream(
    private val httpClient: OkHttpClient,
    private val wsBase: String,
    private val token: String,
    private val entityId: String,
    private val onConnected: (Boolean) -> Unit,
    private val onUpdate: (HaMediaPlayerInfo) -> Unit,
    private val onError: (String) -> Unit
) : Closeable {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var closed = false
    private var permanentAuthFailure = false
    private var socket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var backoffMs = INITIAL_BACKOFF_MS
    private var isConnected = false

    private fun connect() {
        val shouldConnect = synchronized(lock) {
            !closed && !permanentAuthFailure
        }
        if (!shouldConnect) return
        val newSocket = try {
            val request = Request.Builder()
                .url("$wsBase/api/websocket")
                .build()
            httpClient.newWebSocket(request, listener)
        } catch (e: IllegalArgumentException) {
            synchronized(lock) { closed = true }
            onError("Invalid Home Assistant URL")
            return
        }
        synchronized(lock) {
            if (closed) {
                newSocket.cancel()
                socket = null
            } else {
                socket = newSocket
            }
        }
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            // Wait for HA's auth_required message before sending credentials.
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (closed) return
            val message = runCatching {
                json.decodeFromString(HaWsMessageDto.serializer(), text)
            }.getOrNull()
            if (message == null) {
                // Best-effort frame decode: malformed frames surface via onError.
                onError("Malformed Home Assistant message")
                return
            }
            when (message.type) {
                "auth_required" -> {
                    val auth = json.encodeToString(
                        HaWsAuthRequest.serializer(),
                        HaWsAuthRequest(accessToken = token)
                    )
                    webSocket.send(auth)
                }
                "auth_ok" -> {
                    val subscribe = json.encodeToString(
                        HaWsSubscribeRequest.serializer(),
                        HaWsSubscribeRequest()
                    )
                    webSocket.send(subscribe)
                }
                "result" -> {
                    if (message.id != HA_WS_SUBSCRIBE_ID) return
                    if (message.success == true) {
                        val notify = synchronized(lock) {
                            if (closed) return
                            backoffMs = INITIAL_BACKOFF_MS
                            val newlyConnected = !isConnected
                            isConnected = true
                            newlyConnected
                        }
                        if (notify) onConnected(true)
                    } else {
                        onError("Home Assistant subscription failed")
                    }
                }
                "auth_invalid" -> {
                    val reason = message.message?.takeIf { it.isNotBlank() }
                        ?: "Authentication failed"
                    // Permanent credential failure must not loop reconnects forever.
                    synchronized(lock) { permanentAuthFailure = true }
                    onError(reason)
                    webSocket.close(1008, "auth_invalid")
                }
                "event" -> {
                    val event = message.event ?: return
                    if (event.eventType != null && event.eventType != "state_changed") return
                    val data = event.data ?: return
                    if (data.entityId != entityId) return
                    val newState = data.newState ?: return
                    onUpdate(newState.toMediaPlayerInfo())
                }
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            notifyDisconnected()
            scheduleReconnect()
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (closed) return
            onError(t.message ?: t.javaClass.simpleName)
            notifyDisconnected()
            scheduleReconnect()
        }
    }

    private fun notifyDisconnected() {
        val wasConnected = synchronized(lock) {
            val prev = isConnected
            isConnected = false
            prev
        }
        if (wasConnected && !closed) onConnected(false)
    }

    private fun scheduleReconnect() {
        val delayMs = synchronized(lock) {
            if (closed || permanentAuthFailure) return
            if (reconnectJob?.isActive == true) return
            val current = backoffMs
            backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
            current
        }
        val job = scope.launch {
            delay(delayMs)
            if (!closed) connect()
        }
        synchronized(lock) {
            if (closed || permanentAuthFailure) {
                job.cancel()
            } else {
                reconnectJob = job
            }
        }
    }

    override fun close() {
        val toClose = synchronized(lock) {
            if (closed) return
            closed = true
            reconnectJob?.cancel()
            reconnectJob = null
            val s = socket
            socket = null
            isConnected = false
            s
        }
        toClose?.close(1000, "closed")
        scope.cancel()
    }

    init {
        connect()
    }

    private companion object {
        const val INITIAL_BACKOFF_MS = 2_000L
        const val MAX_BACKOFF_MS = 30_000L
    }
}
