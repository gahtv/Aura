package com.hans.aura.data.ha

import java.io.Closeable
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * OkHttp REST + WebSocket client for Home Assistant.
 *
 * All REST calls run on [Dispatchers.IO] through cancellable asynchronous
 * OkHttp calls and return [Result] so callers never have to catch network or
 * payload errors. [openStateStream] delegates to [HomeAssistantStateStream],
 * keeping a live `state_changed` subscription with reconnect backoff until
 * the returned [Closeable] is closed or Home Assistant rejects auth (`auth_invalid`).
 */
class HomeAssistantClient(
    private val httpClient: OkHttpClient = defaultHttpClient()
) {
    private val restClient: OkHttpClient = httpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val stateListSerializer = ListSerializer(HaStateDto.serializer())

    suspend fun testConnection(baseUrl: String, token: String): Result<String> =
        withContext(Dispatchers.IO) {
            try {
                val base = normalizeBaseUrl(baseUrl)
                require(base.isNotEmpty()) { "Home Assistant URL is blank" }
                val request = baseRequest("$base/api/", token).get().build()
                val body = execute(request, "GET /api/")
                val message = runCatching {
                    // Best-effort field lookup: a missing/non-JSON message is rejected below.
                    json.parseToJsonElement(body).jsonObject["message"]
                        ?.jsonPrimitive
                        ?.takeIf { it.isString }
                        ?.content
                        ?.takeIf { it.isNotBlank() }
                }.getOrNull()
                val status = message?.takeIf { it.isNotBlank() }
                    ?: error("GET /api/ did not return a Home Assistant API status")
                Result.success(status)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }

    suspend fun listVolumeMediaPlayers(
        baseUrl: String,
        token: String
    ): Result<List<HaMediaPlayerInfo>> = withContext(Dispatchers.IO) {
        try {
            val base = normalizeBaseUrl(baseUrl)
            require(base.isNotEmpty()) { "Home Assistant URL is blank" }
            val request = baseRequest("$base/api/states", token).get().build()
            val body = execute(request, "GET /api/states")
            val states = json.decodeFromString(stateListSerializer, body)
            val players = states.asSequence()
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
            Result.success(players)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun getEntityState(
        baseUrl: String,
        token: String,
        entityId: String
    ): Result<HaMediaPlayerInfo> = withContext(Dispatchers.IO) {
        try {
            val base = normalizeBaseUrl(baseUrl)
            require(base.isNotEmpty()) { "Home Assistant URL is blank" }
            val request = baseRequest("$base/api/states/$entityId", token).get().build()
            val body = execute(request, "GET /api/states/$entityId")
            Result.success(
                json.decodeFromString(HaStateDto.serializer(), body).toMediaPlayerInfo()
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure(t)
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
        try {
            val base = normalizeBaseUrl(baseUrl)
            require(base.isNotEmpty()) { "Home Assistant URL is blank" }
            val request = baseRequest("$base$path", token)
                .post(body.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            execute(request, "POST $path")
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Suspend on one OkHttp call while remaining cancellable; the in-flight
     * call is cancelled when the caller's coroutine is cancelled.
     */
    private suspend fun execute(request: Request, label: String): String =
        suspendCancellableCoroutine { cont ->
            val call = restClient.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val body = try {
                        response.use { it.requireSuccess(label) }
                    } catch (t: Throwable) {
                        // Surface HTTP/JSON validation failures to the awaiting coroutine.
                        if (cont.isActive) cont.resumeWithException(t)
                        return
                    }
                    if (cont.isActive) cont.resume(body)
                }
            })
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
        onError: (String) -> Unit,
        onEntityRemoved: () -> Unit = {}
    ): HaStateStreamHandle {
        val wsBase = toWebSocketUrl(baseUrl)
        if (wsBase.isEmpty()) {
            onError("Invalid Home Assistant URL")
            return object : HaStateStreamHandle {
                override val isAlive: Boolean = false
                override fun close() = Unit
            }
        }
        return HomeAssistantStateStream(
            // Reuse the no-redirect client: a 3xx on /api/websocket must never
            // be followed before the auth token is sent.
            httpClient = restClient,
            wsBase = wsBase,
            token = token,
            entityId = entityId,
            onConnected = onConnected,
            onUpdate = onUpdate,
            onError = onError,
            onEntityRemoved = onEntityRemoved
        )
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
        val contentType = header("Content-Type").orEmpty().lowercase()
        val declaredJson = contentType.isEmpty() ||
            contentType.contains("application/json") ||
            contentType.contains("+json")
        val validJson = runCatching {
            // Probe JSON parseability so HTML 200 pages are rejected.
            json.parseToJsonElement(body)
        }.isSuccess
        if (!declaredJson || !validJson) {
            error(
                "HA $label failed: expected JSON response, " +
                    "got ${contentType.ifEmpty { "unknown content type" }}"
            )
        }
        return body
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()

        /** Trim, add http:// when no scheme is given, validate, and drop trailing slashes. */
        internal fun normalizeBaseUrl(raw: String): String {
            var trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            val lower = trimmed.lowercase()
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
                trimmed = "http://$trimmed"
            }
            val url = trimmed.toHttpUrlOrNull() ?: return ""
            return url.toString().trimEnd('/')
        }

        /** Convert and validate the REST base URL as a WebSocket base URL. */
        internal fun toWebSocketUrl(raw: String): String {
            var trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            val lower = trimmed.lowercase()
            if (lower.startsWith("ws://") || lower.startsWith("wss://")) {
                val httpScheme = if (lower.startsWith("wss://")) "https://" else "http://"
                trimmed = httpScheme + trimmed.substringAfter("://")
            }
            val base = normalizeBaseUrl(trimmed)
            if (base.isEmpty()) return ""
            return when {
                base.startsWith("https://", ignoreCase = true) ->
                    "wss://" + base.substringAfter("://")
                base.startsWith("http://", ignoreCase = true) ->
                    "ws://" + base.substringAfter("://")
                else -> ""
            }
        }
    }
}
