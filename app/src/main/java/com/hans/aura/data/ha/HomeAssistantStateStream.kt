package com.hans.aura.data.ha

import java.io.Closeable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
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

/** Handle for a live HA state stream; [isAlive] turns false after close or terminal failure. */
interface HaStateStreamHandle : Closeable {
    val isAlive: Boolean
}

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
    private val onError: (String) -> Unit,
    private val onEntityRemoved: () -> Unit = {},
    private val initialBackoffMs: Long = INITIAL_BACKOFF_MS,
    private val maxBackoffMs: Long = MAX_BACKOFF_MS
) : HaStateStreamHandle {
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
    private var activeAttempt = 0L
    private var connectingAttempt = 0L
    private var activeListener: WebSocketListener? = null
    private var reconnectJob: Job? = null
    private var backoffMs = initialBackoffMs
    private var isConnected = false

    override val isAlive: Boolean
        get() = synchronized(lock) { !closed && !permanentAuthFailure }

    private fun connect() {
        val previous: WebSocket?
        val attempt: Long
        synchronized(lock) {
            if (closed || permanentAuthFailure) return
            previous = socket
            socket = null
            activeAttempt++
            attempt = activeAttempt
            connectingAttempt = attempt
        }
        previous?.cancel()
        val attemptListener = createListener(attempt)
        synchronized(lock) {
            if (activeAttempt == attempt) activeListener = attemptListener
        }
        val newSocket = try {
            val request = Request.Builder()
                .url("$wsBase/api/websocket")
                .build()
            httpClient.newWebSocket(request, attemptListener)
        } catch (e: IllegalArgumentException) {
            val current = synchronized(lock) {
                if (activeAttempt != attempt) {
                    false
                } else {
                    connectingAttempt = 0L
                    activeListener = null
                    socket = null
                    closed = true
                    true
                }
            }
            if (current) onError("Invalid Home Assistant URL")
            return
        }
        val discardSocket = synchronized(lock) {
            if (activeAttempt == attempt) connectingAttempt = 0L
            if (closed || permanentAuthFailure || activeAttempt != attempt) {
                true
            } else {
                socket = newSocket
                false
            }
        }
        if (discardSocket) newSocket.cancel()
    }

    private fun isCurrent(webSocket: WebSocket, attempt: Long): Boolean =
        synchronized(lock) {
            when {
                closed || permanentAuthFailure -> false
                activeAttempt != attempt -> false
                socket != null -> socket === webSocket
                // OkHttp may invoke callbacks synchronously from newWebSocket()
                // before `socket` is assigned; accept those for the live attempt.
                else -> connectingAttempt == attempt
            }
        }

    private fun createListener(attempt: Long): WebSocketListener =
        object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!isCurrent(webSocket, attempt)) return
                // Wait for HA's auth_required message before sending credentials.
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!isCurrent(webSocket, attempt)) return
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
                                if (closed || activeAttempt != attempt) return
                                backoffMs = initialBackoffMs
                                val newlyConnected = !isConnected
                                isConnected = true
                                newlyConnected
                            }
                            if (notify) onConnected(true)
                        } else {
                            val errorCode = message.error?.code?.takeIf { it.isNotBlank() }
                            val reason = message.error?.message?.takeIf { it.isNotBlank() }
                                ?: errorCode
                                ?: message.message?.takeIf { it.isNotBlank() }
                                ?: "Home Assistant subscription failed"
                            val permanent =
                                (errorCode != null && isPermanentSubscriptionFailure(errorCode)) ||
                                    isPermanentSubscriptionFailure(reason)
                            val abandoned = synchronized(lock) {
                                if (closed || activeAttempt != attempt) return
                                socket = null
                                activeAttempt++
                                connectingAttempt = 0L
                                activeListener = null
                                if (permanent) permanentAuthFailure = true
                                true
                            }
                            if (abandoned) {
                                onError(reason)
                                webSocket.close(1008, "subscribe_failed")
                                notifyDisconnected()
                                if (!permanent) scheduleReconnect()
                            }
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
                        val current = synchronized(lock) {
                            !closed && activeAttempt == attempt
                        }
                        if (!current) return
                        val newState = data.newState
                        if (newState == null) onEntityRemoved()
                        else onUpdate(newState.toMediaPlayerInfo())
                    }
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (!isCurrent(webSocket, attempt)) return
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!isCurrent(webSocket, attempt)) return
                notifyDisconnected()
                scheduleReconnect()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!isCurrent(webSocket, attempt)) return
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
            backoffMs = (backoffMs * 2).coerceAtMost(maxBackoffMs)
            current
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            delay(delayMs)
            val shouldConnect = synchronized(lock) {
                // Clear the job slot before connecting so a fast/synchronous
                // onFailure can schedule the next retry instead of seeing this
                // (still active) job and bailing out.
                if (reconnectJob === coroutineContext[Job]) reconnectJob = null
                !closed && !permanentAuthFailure
            }
            if (shouldConnect) connect()
        }
        val scheduled = synchronized(lock) {
            if (closed || permanentAuthFailure || reconnectJob?.isActive == true) {
                false
            } else {
                reconnectJob = job
                true
            }
        }
        if (scheduled) job.start() else job.cancel()
    }

    override fun close() {
        val toClose = synchronized(lock) {
            if (closed) return
            closed = true
            reconnectJob?.cancel()
            reconnectJob = null
            val s = socket
            socket = null
            activeAttempt++
            connectingAttempt = 0L
            activeListener = null
            isConnected = false
            s
        }
        toClose?.close(1000, "closed")
        scope.cancel()
    }

    init {
        connect()
    }

    private fun isPermanentSubscriptionFailure(reason: String): Boolean {
        val lower = reason.lowercase()
        return lower.contains("unauthorized") ||
            lower.contains("forbidden") ||
            lower.contains("permission") ||
            lower.contains("not authorized") ||
            lower.contains("authentication") ||
            lower.contains("auth")
    }

    private companion object {
        const val INITIAL_BACKOFF_MS = 2_000L
        const val MAX_BACKOFF_MS = 30_000L
    }
}
