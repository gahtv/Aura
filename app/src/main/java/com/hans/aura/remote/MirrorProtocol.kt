package com.hans.aura.remote

import android.os.Handler
import android.view.KeyEvent
import com.hans.aura.data.ha.HaVolumeState
import com.hans.aura.data.ha.HomeAssistantVolumeController
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.util.AuraLog
import com.hans.aura.util.AuraTag
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal const val MIRROR_MIME_JSON = "application/json"
internal const val MIRROR_MIME_TEXT = "text/plain"
internal const val HA_VOLUME_DISABLED_JSON = """{"error":"ha_volume_disabled"}"""

internal val MIRROR_CONTENT_TYPE_JSON = ContentType.parse(MIRROR_MIME_JSON)
internal val MIRROR_CONTENT_TYPE_TEXT = ContentType.parse(MIRROR_MIME_TEXT)

internal val CONTROL_ACTIONS = setOf(
    "play", "pause", "playpause", "next", "prev", "seek", "skip", "shuffle", "repeat"
)

internal fun mirrorInputKeyCode(key: String): Int? = when (key) {
    "up" -> KeyEvent.KEYCODE_DPAD_UP
    "down" -> KeyEvent.KEYCODE_DPAD_DOWN
    "left" -> KeyEvent.KEYCODE_DPAD_LEFT
    "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
    "select" -> KeyEvent.KEYCODE_DPAD_CENTER
    "back" -> KeyEvent.KEYCODE_BACK
    else -> null
}

/** Canonical endpoints matched by Ktor routing (immune to percent-encoded path mismatches). */
internal enum class MirrorEndpoint(val canonicalPath: String, val isOpen: Boolean = false) {
    HEALTH("/health", isOpen = true),
    PAIR_REQUEST("/pair/request", isOpen = true),
    STATE("/state"),
    NAVIGATE("/navigate"),
    CONTROL("/control"),
    INPUT("/input"),
    SMART_PLAYLISTS("/smart-playlists")
}

/** Every API response is no-store; 204 responses carry no body. */
internal suspend fun ApplicationCall.respondMirror(
    status: HttpStatusCode,
    body: String = "",
    contentType: ContentType? = MIRROR_CONTENT_TYPE_JSON
) {
    response.headers.append(HttpHeaders.CacheControl, "no-store")
    if (status == HttpStatusCode.NoContent || contentType == null) {
        respond(status)
    } else {
        respondBytes(body.encodeToByteArray(), contentType, status)
    }
}

/** Maps a control/input result code (204, 409 or 400) to a Ktor status. */
internal fun mirrorStatus(code: Int): HttpStatusCode = when (code) {
    204 -> HttpStatusCode.NoContent
    409 -> HttpStatusCode.Conflict
    else -> HttpStatusCode.BadRequest
}

internal fun mirrorStatus(ok: Boolean): HttpStatusCode =
    mirrorStatus(if (ok) 204 else 400)

/**
 * Handles a `volume_*` control action. Returns null when [action] is not a
 * volume action, else the HTTP status: 204 success, 400 bad request, 409 HA
 * volume disabled or unbound.
 */
internal fun dispatchVolumeControl(
    action: String,
    query: Map<String, String>,
    ha: HomeAssistantVolumeController?
): Int? {
    if (!action.startsWith("volume_")) return null
    val normalizedLevel: Float? = when (action) {
        "volume_set" -> if (query.containsKey("percent")) {
            val raw = query["percent"]?.trim()?.toFloatOrNull()
            if (raw == null || !raw.isFinite()) return 400
            (raw / 100f).coerceIn(0f, 1f)
        } else {
            val raw = query["level"]?.trim()?.toFloatOrNull()
            if (raw == null || !raw.isFinite()) return 400
            raw.coerceIn(0f, 1f)
        }
        "volume_up", "volume_down", "volume_mute" -> null
        else -> return 400
    }
    if (ha == null || !ha.isActive()) return 409
    when (action) {
        "volume_up" -> ha.volumeUp()
        "volume_down" -> ha.volumeDown()
        "volume_mute" -> when (query["muted"]?.trim()?.lowercase()) {
            "true" -> ha.setMute(true)
            "false" -> ha.setMute(false)
            else -> ha.toggleMute()
        }
        "volume_set" -> ha.setVolume(normalizedLevel ?: return 400)
        else -> return 400
    }
    return 204
}

/**
 * Dispatches a `/control` action. Returns the HTTP status to send: 204 success,
 * 400 bad request, 409 HA volume disabled.
 */
internal fun mirrorControl(
    action: String,
    query: Map<String, String>,
    player: PlayerConnection?,
    ha: HomeAssistantVolumeController?,
    main: Handler
): Int {
    dispatchVolumeControl(action, query, ha)?.let { status ->
        if (status == 204) AuraLog.i(AuraTag.MIRROR, "control $action")
        return status
    }

    val p = player ?: return 400
    if (action !in CONTROL_ACTIONS) return 400
    // Every PlayerConnection call must happen on the main thread — Media3
    // throws "Player is accessed on the wrong thread" from an HTTP worker,
    // and the request would hang instead of answering.
    main.post {
        runCatching {
            when (action) {
                "play" -> if (!p.isPlaying.value) p.playPause()
                "pause" -> if (p.isPlaying.value) p.playPause()
                "playpause" -> p.playPause()
                "next" -> p.next()
                "prev" -> p.previous()
                "seek" -> query["position"]?.toLongOrNull()?.let { p.seekTo(it) }
                "skip" -> query["index"]?.toIntOrNull()?.let { p.skipToQueue(it) }
                "shuffle" -> query["on"]?.let { p.setShuffle(it == "true") }
                "repeat" -> query["mode"]?.toIntOrNull()?.let { p.setRepeat(it) }
            }
        }.onFailure { AuraLog.w(AuraTag.MIRROR, "control $action failed: ${it.message}") }
    }
    AuraLog.i(AuraTag.MIRROR, "control $action")
    return 204
}

/** Registers every mirror endpoint plus a catch-all so auth/404 stay uniform. */
internal fun Application.mirrorRoutes(handler: suspend (ApplicationCall, MirrorEndpoint?) -> Unit) {
    routing {
        get("/health") { handler(call, MirrorEndpoint.HEALTH) }
        post("/pair/request") { handler(call, MirrorEndpoint.PAIR_REQUEST) }
        get("/state") { handler(call, MirrorEndpoint.STATE) }
        post("/navigate") { handler(call, MirrorEndpoint.NAVIGATE) }
        post("/control") { handler(call, MirrorEndpoint.CONTROL) }
        post("/input") { handler(call, MirrorEndpoint.INPUT) }
        get("/smart-playlists") { handler(call, MirrorEndpoint.SMART_PLAYLISTS) }
        route("{...}") { handle { handler(call, null) } }
    }
}

internal fun pairJson(token: String, device: String): String =
    buildJsonObject {
        put("token", token)
        put("device", device)
    }.toString()

internal fun stateJson(
    deviceName: String,
    snap: MirrorServer.Snapshot,
    queue: List<MirrorServer.QueueEntry>,
    queueIndex: Int,
    player: PlayerConnection?,
    volumeState: HaVolumeState? = null
): String = buildJsonObject {
    put("deviceName", deviceName)
    put("screen", snap.screen)
    put("itemId", snap.itemId)
    put("title", snap.title)
    put("lyrics", snap.lyrics)
    put("queueIndex", queueIndex)
    put("queue", JsonArray(queue.map {
        buildJsonObject {
            put("id", it.id)
            put("title", it.title)
            put("artist", it.artist)
        }
    }))
    put("playing", player?.isPlaying?.value ?: false)
    put("positionMs", player?.currentPositionMs() ?: 0L)
    put("durationMs", player?.durationMs?.value ?: 0L)
    put("shuffle", player?.shuffleEnabled?.value ?: false)
    put("repeat", player?.repeatMode?.value ?: 0)
    put("trackId", player?.current?.value?.id)
    put("trackTitle", player?.current?.value?.name)
    put("trackArtist", player?.current?.value?.artistNames)
    if (volumeState != null) {
        put("volume", buildJsonObject {
            put("enabled", volumeState.enabled)
            put("available", volumeState.available)
            put("connected", volumeState.connected)
            put("entityId", volumeState.entityId)
            put("name", volumeState.entityName)
            put("level", volumeState.level?.let { JsonPrimitive(it) } ?: JsonNull)
            put("muted", volumeState.muted?.let { JsonPrimitive(it) } ?: JsonNull)
            put("supportsSet", volumeState.supportsSet)
            put("supportsStep", volumeState.supportsStep)
            put("supportsMute", volumeState.supportsMute)
        })
    }
}.toString()
