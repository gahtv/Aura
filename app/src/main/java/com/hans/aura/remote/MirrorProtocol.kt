package com.hans.aura.remote

import android.view.KeyEvent
import com.hans.aura.ui.player.PlayerConnection
import fi.iki.elonen.NanoHTTPD
import kotlinx.serialization.json.JsonArray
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

internal fun mirrorStatus(ok: Boolean): NanoHTTPD.Response.IStatus =
    if (ok) NanoHTTPD.Response.Status.NO_CONTENT else NanoHTTPD.Response.Status.BAD_REQUEST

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
    player: PlayerConnection?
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
}.toString()
