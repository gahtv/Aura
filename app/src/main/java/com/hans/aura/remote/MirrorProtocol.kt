package com.hans.aura.remote

import android.view.KeyEvent
import com.hans.aura.ui.player.PlayerConnection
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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal const val MIRROR_MIME_JSON = "application/json"
internal const val MIRROR_MIME_TEXT = "text/plain"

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

internal fun mirrorStatus(ok: Boolean): HttpStatusCode =
    if (ok) HttpStatusCode.NoContent else HttpStatusCode.BadRequest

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
