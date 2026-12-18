package com.hans.aura.data.ha

import java.io.Closeable
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * OkHttp REST + WebSocket client for Home Assistant.
 *
 * All REST calls run on [Dispatchers.IO] and return [Result] so callers never
 * have to catch network or payload errors. [openStateStream] keeps a live
 * `state_changed` subscription for one entity, reconnecting with exponential
 * backoff until the returned [Closeable] is closed.
 */
class HomeAssistantClient(
    private val httpClient: OkHttpClient = defaultHttpClient()
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val stateListSerializer = ListSerializer(HaStateDto.serializer())

    suspend fun testConnection(baseUrl: String, token: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = normalizeBaseUrl(baseUrl)
                require(base.isNotEmpty()) { "Home Assistant URL is blank" }
                val request = baseRequest("$base/api/", token).get().build()
                httpClient.newCall(request).execute().use { response ->
                    val body = response.requireSuccess("GET /api/")
                    val message = runCatching {
                        json.parseToJsonElement(body).jsonObject["message"]
                            ?.jsonPrimitive
                            ?.takeIf { it.isString }
                            ?.content
                            ?.takeIf { it.isNotBlank() }
                    }.getOrNull()
                    require(!message.isNullOrBlank()) {
                        "GET /api/ did not return a Home Assistant API status"
                    }
                    message
                }
            }
        }

    suspend fun listVolumeMediaPlayers(
        baseUrl: String,
        token: String
    ): Result<List<HaMediaPlayerInfo>> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizeBaseUrl(baseUrl)
            require(base.isNotEmpty()) { "Home Assistant URL is blank" }
            val request = baseRequest("$base/api/states", token).get().build()
            httpClient.newCall(request).execute().use { response ->
                val body = response.requireSuccess("GET /api/states")
                val states = json.decodeFromString(stateListSerializer, body)
                states.asSequence()
                    .filter { it.entityId.startsWith("media_player.") }
                    .map { it.toMediaPlayerInfo() }
                    .filter { it.supportsAnyVolume }
                    .sortedWith(
                        compareBy<HaMediaPlayerInfo> { info ->
                            when {
                                info.isAvailable && info.state == "on" -> 0
                                info.isAvailable -> 1
                                else -> 2
                            }
                        }.thenBy { it.friendlyName.lowercase() }
                    )
                    .toList()
            }
        }
    }

    suspend fun getEntityState(
        baseUrl: String,
        token: String,
        entityId: String
    ): Result<HaMediaPlayerInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizeBaseUrl(baseUrl)
            require(base.isNotEmpty()) { "Home Assistant URL is blank" }
            val request = baseRequest("$base/api/states/$entityId", token).get().build()
            httpClient.newCall(request).execute().use { response ->
                val body = response.requireSuccess("GET /api/states/$entityId")
                json.decodeFromString(HaStateDto.serializer(), body).toMediaPlayerInfo()
            }
        }
    }

    suspend fun setVolume(
        baseUrl: String,
        token: String,
        entityId: String,
        level: Float
    ): Result<Unit> = postService(
        baseUrl = baseUrl,
        token = token,
        path = "/api/services/media_player/volume_set",
        body = json.encodeToString(
            HaVolumeSetRequest.serializer(),
            HaVolumeSetRequest(entityId, level.coerceIn(0f, 1f))
        )
    )

    suspend fun volumeStep(
        baseUrl: String,
        token: String,
        entityId: String,
        up: Boolean
    ): Result<Unit> = postService(
        baseUrl = baseUrl,
        token = token,
        path = "/api/services/media_player/${if (up) "volume_up" else "volume_down"}",
        body = json.encodeToString(HaEntityRequest.serializer(), HaEntityRequest(entityId))
    )

    suspend fun setMute(
        baseUrl: String,
        token: String,
        entityId: String,
        muted: Boolean
    ): Result<Unit> = postService(
        baseUrl = baseUrl,
        token = token,
        path = "/api/services/media_player/volume_mute",
        body = json.encodeToString(
            HaMuteRequest.serializer(),
            HaMuteRequest(entityId, muted)
        )
    )

    private suspend fun postService(
        baseUrl: String,
        token: String,
        path: String,
        body: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizeBaseUrl(baseUrl)
            require(base.isNotEmpty()) { "Home Assistant URL is blank" }
            val request = baseRequest("$base$path", token)
                .post(body.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            httpClient.newCall(request).execute().use { response ->
                response.requireSuccess("POST $path")
                Unit
            }
        }
    }

    /**
     * Open a live WebSocket state stream for [entityId]. [onConnected] receives
     * true after auth/subscribe succeed and false when the stream drops.
     * Reconnect attempts run until the returned handle is closed.
     */
    fun openStateStream(
        baseUrl: String,
        token: String,
        entityId: String,
        onConnected: (Boolean) -> Unit,
        onUpdate: (HaMediaPlayerInfo) -> Unit,
        onError: (String) -> Unit
    ): Closeable {
        val wsBase = toWebSocketUrl(baseUrl)
        if (wsBase.isEmpty()) {
            onError("Invalid Home Assistant URL")
            return Closeable { }
        }
        return StateStream(wsBase, token, entityId, onConnected, onUpdate, onError)
    }

    private inner class StateStream(
        private val wsBase: String,
        private val token: String,
        private val entityId: String,
        private val onConnected: (Boolean) -> Unit,
        private val onUpdate: (HaMediaPlayerInfo) -> Unit,
        private val onError: (String) -> Unit
    ) : Closeable {
        private val lock = Any()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        @Volatile
        private var closed = false
        private var socket: WebSocket? = null
        private var reconnectJob: Job? = null
        private var backoffMs = INITIAL_BACKOFF_MS
        private var isConnected = false

        private fun connect() {
            val shouldConnect = synchronized(lock) {
                if (closed) false else true
            }
            if (!shouldConnect) return
            val request = Request.Builder()
                .url("$wsBase/api/websocket")
                .build()
            val newSocket = httpClient.newWebSocket(request, listener)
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
                // Wait for HA's auth_required message.
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (closed) return
                val message = runCatching {
                    json.decodeFromString(HaWsMessageDto.serializer(), text)
                }.getOrNull()
                if (message == null) {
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
                        synchronized(lock) {
                            backoffMs = INITIAL_BACKOFF_MS
                            isConnected = true
                        }
                        onConnected(true)
                    }
                    "auth_invalid" -> {
                        val reason = message.message?.takeIf { it.isNotBlank() }
                            ?: "Authentication failed"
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
                if (closed) return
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
                if (closed) {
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
    }

    private fun baseRequest(url: String, token: String): Request.Builder =
        Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")

    private fun Response.requireSuccess(label: String): String {
        val body = body?.string().orEmpty()
        if (!isSuccessful) {
            val snippet = body.trim().take(200)
            error("HA $label failed: HTTP $code${if (snippet.isNotEmpty()) " $snippet" else ""}")
        }
        return body
    }

    companion object {
        private const val INITIAL_BACKOFF_MS = 2_000L
        private const val MAX_BACKOFF_MS = 30_000L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()

        /** Trim, add http:// when no scheme is given, and drop trailing slashes. */
        internal fun normalizeBaseUrl(raw: String): String {
            var trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            val lower = trimmed.lowercase()
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
                trimmed = "http://$trimmed"
            }
            return trimmed.trimEnd('/')
        }

        /** Convert the REST base URL to the WebSocket base URL (`ws://` / `wss://`). */
        internal fun toWebSocketUrl(raw: String): String {
            var trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            val lower = trimmed.lowercase()
            if (lower.startsWith("wss://") || lower.startsWith("ws://")) {
                return trimmed.trimEnd('/')
            }
            val base = normalizeBaseUrl(trimmed)
            if (base.isEmpty()) return ""
            val rest = base.substringAfter("://", "")
            if (rest.isEmpty()) return ""
            return when {
                base.startsWith("https://", ignoreCase = true) -> "wss://$rest"
                base.startsWith("http://", ignoreCase = true) -> "ws://$rest"
                else -> ""
            }
        }
    }
}
