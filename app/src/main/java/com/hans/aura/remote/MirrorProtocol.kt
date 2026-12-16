package com.hans.aura.remote

import android.view.KeyEvent
import com.hans.aura.data.ha.HaVolumeState
import com.hans.aura.data.ha.HomeAssistantVolumeController
import com.hans.aura.ui.player.PlayerConnection
import fi.iki.elonen.NanoHTTPD
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal const val MIRROR_MIME_JSON = "application/json"
internal const val MIRROR_MIME_TEXT = "text/plain"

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

/** Only GET /health and POST /pair/request are reachable without a token. */
internal fun isOpenEndpoint(method: NanoHTTPD.Method, path: String): Boolean =
    (path == "/health" && method == NanoHTTPD.Method.GET) ||
        (path == "/pair/request" && method == NanoHTTPD.Method.POST)

/** Every API response is no-store; the body defaults to empty for 204/404. */
internal fun mirrorResponse(
    status: NanoHTTPD.Response.IStatus,
    body: String = "",
    mimeType: String = MIRROR_MIME_JSON
): NanoHTTPD.Response =
    NanoHTTPD.newFixedLengthResponse(status, mimeType, body).apply {
        addHeader("Cache-Control", "no-store")
    }

/** Maps a control/input result code to a NanoHTTPD status (204, 409 or 400). */
internal fun mirrorStatus(code: Int): NanoHTTPD.Response.IStatus = when (code) {
    204 -> NanoHTTPD.Response.Status.NO_CONTENT
    409 -> NanoHTTPD.Response.Status.CONFLICT
    else -> NanoHTTPD.Response.Status.BAD_REQUEST
}

internal fun mirrorStatus(ok: Boolean): NanoHTTPD.Response.IStatus =
    mirrorStatus(if (ok) 204 else 400)

/** Bounded worker pool for NanoHTTPD: excess connections are closed, not queued forever. */
internal class BoundedAsyncRunner(
    workers: Int,
    queueCapacity: Int
) : NanoHTTPD.AsyncRunner {
    private val executor = ThreadPoolExecutor(
        workers, workers, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(queueCapacity)
    ) { task -> Thread(task, "aura-mirror-client").apply { isDaemon = true } }

    override fun exec(clientHandler: NanoHTTPD.ClientHandler) {
        try {
            executor.execute(clientHandler)
        } catch (_: RejectedExecutionException) {
            // At capacity: close the connection immediately instead of blocking accept.
            clientHandler.close()
        }
    }

    override fun closeAll() { executor.shutdownNow() }
    override fun closed(clientHandler: NanoHTTPD.ClientHandler) { /* pool manages workers */ }
}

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
    if (ha == null || !ha.isActive()) return 409
    when (action) {
        "volume_up" -> ha.volumeUp()
        "volume_down" -> ha.volumeDown()
        "volume_mute" -> when (query["muted"]?.trim()?.lowercase()) {
            "true" -> ha.setMute(true)
            "false" -> ha.setMute(false)
            else -> ha.toggleMute()
        }
        "volume_set" -> {
            val normalized = if (query.containsKey("percent")) {
                val raw = query["percent"]?.trim()?.toFloatOrNull()
                if (raw == null || !raw.isFinite()) return 400
                raw / 100f
            } else {
                val raw = query["level"]?.trim()?.toFloatOrNull()
                if (raw == null || !raw.isFinite()) return 400
                raw
            }
            ha.setVolume(normalized.coerceIn(0f, 1f))
        }
        else -> return 400
    }
    return 204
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
