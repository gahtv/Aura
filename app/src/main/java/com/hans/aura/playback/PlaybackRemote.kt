package com.hans.aura.playback

import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import com.hans.aura.data.APP_NAME
import com.hans.aura.data.APP_VERSION
import com.hans.aura.data.AuthStore
import com.hans.aura.data.JellyfinClient
import com.hans.aura.data.MusicSources
import com.hans.aura.data.Session
import com.hans.aura.data.ha.HaVolumeState
import com.hans.aura.data.ha.HomeAssistantVolumeController
import com.hans.aura.data.jellyfinJson
import com.hans.aura.data.toDomainItem
import com.hans.aura.model.Track
import com.hans.aura.player.controller.QUEUE_ITEM_PARALLELISM
import com.hans.aura.player.controller.fetchQueueItems
import com.hans.aura.util.AuraLog
import com.hans.aura.util.AuraTag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlin.coroutines.resume
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.MediaType.Companion.toMediaTypeOrNull

@Serializable
internal data class SessionCapabilitiesRequest(
    @SerialName("PlayableMediaTypes") val playableMediaTypes: List<String> = listOf("Audio"),
    @SerialName("SupportedCommands") val supportedCommands: List<String> = listOf(
        "Play",
        "Playstate",
        "DisplayMessage",
        "SetRepeatMode",
        "SetShuffleQueue"
    ),
    @SerialName("SupportsMediaControl") val supportsMediaControl: Boolean = true,
    @SerialName("SupportsPersistentIdentifier") val supportsPersistentIdentifier: Boolean = true
)

/**
 * Makes Aura a controllable Jellyfin session:
 *  - announces remote-control capabilities (shows up under "Play On"/remote)
 *  - holds the server websocket and executes Play/Playstate commands
 *    (play now/next from Jellyfin web, pause, stop, seek, next/prev).
 *
 * All player mutations are dispatched to the player's application thread —
 * ExoPlayer throws "accessed on the wrong thread" otherwise, which killed
 * every remote command except the ones routed through onMainThread.
 */
class PlaybackRemote(
    private val jellyfin: JellyfinClient,
    private val player: Player,
    private val haVolume: HomeAssistantVolumeController? = null,
    private val onPlayItems:
        (items: List<Track>, mode: Int, startMs: Long, startIndex: Int) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queueItemPermits = Semaphore(QUEUE_ITEM_PARALLELISM)
    private val main = Handler(Looper.getMainLooper())
    private var ws: WebSocket? = null
    @Volatile private var client: OkHttpClient? = null
    private val capabilitiesPublishRequests = Channel<Unit>(Channel.CONFLATED)

    fun start() {
        if (MusicSources.current?.reportsPlayState == false) return
        val session = jellyfin.auth.session ?: return
        // One coroutine owns both the retry loop and the keepalive, so stop()
        // (scope cancellation) takes the reconnect loop AND the liveness ping
        // with it. A remote that is never started, or is stopped, cannot leave a
        // zombie socket, a keepalive pinging into the void, or a retry waking up
        // later to reconnect.
        scope.launch {
            launch {
                // Server drops idle sockets after ~60s; announce liveness like
                // official clients.
                while (true) {
                    delay(30_000)
                    ws?.send(buildJsonObject { put("MessageType", "KeepAlive") }.toString())
                }
            }
            launch {
                // Single serialized capabilities publisher shared by WebSocket
                // onOpen and HA volume state updates. Coalesces bursts while a
                // POST is in flight so an earlier reset can never overtake a
                // later hydrated capability list on the server.
                for (trigger in capabilitiesPublishRequests) {
                    postCapabilities(session)
                }
            }
            launch {
                // If the HA volume bridge is toggled or entity capabilities
                // hydrate/change (e.g. target switch), re-advertise capabilities
                // so Jellyfin clients see the exact volume commands we support.
                val volume = haVolume ?: return@launch
                var advertised: Set<String> = advertisedVolumeCommands(
                    volume.isJellyfinBridgeActive(),
                    volume.state.value
                ).toSet()
                volume.state.collect { state ->
                    val next = advertisedVolumeCommands(
                        volume.isJellyfinBridgeActive() && state.bridgeJellyfinVolume,
                        state
                    ).toSet()
                    if (next != advertised) {
                        advertised = next
                        AuraLog.i(AuraTag.REMOTE, "ha volume commands=$next; refreshing capabilities")
                        requestCapabilitiesPublish()
                    }
                }
            }
            connectWithRetry(session)
        }
    }

    private fun requestCapabilitiesPublish() {
        capabilitiesPublishRequests.trySend(Unit)
    }

    /** Raw POST — the Retrofit path didn't bind capabilities reliably on Jellyfin 12. */
    private suspend fun postCapabilities(session: Session) {
        val http = client ?: return
        val volume = haVolume
        val bridgeActive = volume?.isJellyfinBridgeActive() == true
        val body = capabilitiesJson(bridgeActive, volume?.state?.value)
        val req = Request.Builder()
            .url("${session.serverUrl.trimEnd('/')}/Sessions/Capabilities/Full")
            .header(
                "Authorization",
                jellyfin.auth.authHeader(session, session.deviceId, APP_NAME, APP_VERSION)
            )
            .post(body.toRequestBody("application/json".toMediaTypeOrNull()))
            .build()
        val call = http.newCall(req)
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            try {
                call.enqueue(object : okhttp3.Callback {
                    override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                        AuraLog.w(AuraTag.REMOTE, "capabilities failed: ${e.message}")
                        if (cont.isActive) cont.resume(Unit)
                    }

                    override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                        AuraLog.i(AuraTag.REMOTE, "capabilities posted: ${response.code}")
                        response.close()
                        if (cont.isActive) cont.resume(Unit)
                    }
                })
            } catch (e: Exception) {
                AuraLog.w(AuraTag.REMOTE, "capabilities enqueue failed: ${e.message}")
                if (cont.isActive) cont.resume(Unit)
            }
        }
    }

    private suspend fun connectWithRetry(session: Session) {
        var attempt = 0
        while (true) {
            connect(session)
            // Block until this socket dies, then back off before reconnecting.
            while (!isSocketClosed) delay(2_000)
            attempt++
            delay(minOf(attempt * 5_000L, 30_000L))
        }
    }

    private var isSocketClosed = true

    private fun connect(session: Session) {
        val wsUrl = session.serverUrl
            .replace("https://", "wss://")
            .replace("http://", "ws://")
            .trimEnd('/') + "/socket?api_key=${session.accessToken}&deviceId=${session.deviceId}"
        val auth = jellyfin.auth.authHeader(session, session.deviceId, APP_NAME, APP_VERSION)
        // Reuse one client so reconnects don't pile up connection pools/threads.
        val http = client ?: OkHttpClient.Builder()
            .pingInterval(java.time.Duration.ofSeconds(30))
            .build()
            .also { client = it }
        val request = Request.Builder()
            .url(wsUrl)
            .header("Authorization", auth)
            .build()

        isSocketClosed = false
        ws = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                AuraLog.i(AuraTag.REMOTE, "websocket connected")
                isSocketClosed = false
                // Subscribe to session messages like the official clients; the
                // server attaches the remote-control controller to the session.
                webSocket.send(buildJsonObject {
                    put("MessageType", "SessionsStart")
                    put("Data", "0,1500,3000")
                }.toString())
                requestCapabilitiesPublish()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handle(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                AuraLog.w(AuraTag.REMOTE, "socket failure: ${t.message}", t)
                isSocketClosed = true
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                AuraLog.i(AuraTag.REMOTE, "socket closed: code=$code reason=$reason")
                isSocketClosed = true
            }
        })
    }

    internal fun handle(text: String) {
        val obj = runCatching { jellyfinJson.decodeFromString<JsonObject>(text) }
            .onFailure { e ->
                // Best-effort WS frame decode: ignore malformed frames without tearing down the socket.
                AuraLog.w(AuraTag.REMOTE, "ignoring malformed ws message: ${e.message}")
            }
            .getOrNull() ?: return
        val type = obj["MessageType"]?.jsonPrimitive?.content ?: return
        if (type != "KeepAlive") AuraLog.i(AuraTag.REMOTE, "ws message: ${text.take(300)}")
        val data = obj["Data"] as? JsonObject

        when (type) {
            // The server's answer to our own KeepAlive. It answers every one, so
            // replying here would bounce the message back and forth forever.
            "KeepAlive" -> Unit

            "Play" -> {
                // Server sends {ItemIds: [...], PlayCommand: "PlayNow"|"PlayNext"|"PlayLast"}
                val ids = data?.get("ItemIds")?.jsonArray
                    // Best-effort id list: non-string entries are skipped instead of failing the command.
                    ?.mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() }
                    ?: data?.get("Items")?.jsonArray
                        // Best-effort legacy id list: non-string entries are skipped too.
                        ?.mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() }
                    ?: return
                val command = data?.get("PlayCommand")?.jsonPrimitive?.content
                    ?: data?.get("Command")?.jsonPrimitive?.content ?: "PlayNow"
                val startTicks = data?.get("StartPositionTicks")?.jsonPrimitive?.content
                    ?.toLongOrNull() ?: 0L
                val startMs = startTicks / 10_000
                // When the sender plays an ALBUM (Jellyfin web: click a track in
                // an album, then "Play"), the server expands it into the album's
                // full track list and puts the chosen track's POSITION in
                // StartIndex. Ignoring that made Aura always start at track 1
                // and the user had to skip manually.
                val startIndex = data?.get("StartIndex")?.jsonPrimitive?.content
                    ?.toIntOrNull() ?: 0
                AuraLog.i(AuraTag.REMOTE, "remote play: $command startIndex=$startIndex $ids")
                scope.launch {
                    try {
                        // The session can be dropped while the socket lingers
                        // (sign-out) — never assert it into a crash.
                        val source = MusicSources.current ?: return@launch
                        if (source.sessionSnapshot() == null && jellyfin.auth.session == null) return@launch
                        val items = fetchQueueItems(ids, queueItemPermits) { id ->
                            source.item(id)?.toDomainItem() as? Track
                                ?: error("Remote item is not playable audio: $id")
                        }
                        when (command) {
                            "PlayNext" ->
                                // Enqueue after the current track without interrupting.
                                onPlayItems(items, MODE_INSERT_NEXT, startMs, 0)
                            "PlayLast" ->
                                // Append at the end of the queue without interrupting.
                                onPlayItems(items, MODE_APPEND_END, startMs, 0)
                            else -> onPlayItems(items, MODE_REPLACE, startMs, startIndex)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AuraLog.w(AuraTag.REMOTE, "remote play failed", e)
                    }
                }
            }

            "Playstate" -> {
                val cmd = data?.get("Command")?.jsonPrimitive?.content
                AuraLog.i(AuraTag.REMOTE, "remote playstate: $cmd")
                when (cmd) {
                    "Play", "Unpause" -> onMainThread { player.playPrepared() }
                    "Pause" -> onMainThread { player.pause() }
                    "PlayPause" -> onMainThread { togglePlayPause() }
                    "Stop" -> onMainThread { stopPlayback() }
                    "NextTrack" -> onMainThread { player.seekToNextMediaItem() }
                    "PreviousTrack" -> onMainThread { player.seekToPreviousMediaItem() }
                    "Rewind" -> onMainThread { player.seekBack() }
                    "FastForward" -> onMainThread { player.seekForward() }
                    "Seek" -> {
                        val ticks = data?.get("SeekPositionTicks")?.jsonPrimitive?.content
                            ?.toLongOrNull()
                        if (ticks != null) onMainThread { player.seekTo(ticks / 10_000) }
                    }
                }
            }

            "GeneralCommand" -> {
                // Wire shape: {Name, ControllingUserId, Arguments:{arg:"value"}}.
                // Some senders/older servers put the args in "Data" instead, either
                // as a dictionary or as a JSON-encoded string of one — accept all.
                val name = data?.get("Name")?.jsonPrimitive?.content
                val args: JsonObject? = data?.get("Arguments") as? JsonObject
                    ?: data?.get("Data") as? JsonObject
                    ?: data?.get("Data")?.jsonPrimitive?.content?.let { raw ->
                        // Best-effort JSON string decode: malformed command args count as absent.
                        runCatching { jellyfinJson.decodeFromString<JsonObject>(raw) }.getOrNull()
                    }
                AuraLog.i(AuraTag.REMOTE, "remote general command: $name args=$args")
                fun arg(key: String): String? =
                    args?.get(key)?.jsonPrimitive?.content
                when (name) {
                    "Play" -> onMainThread { player.playPrepared() }
                    "Unpause" -> onMainThread { player.playPrepared() }
                    "PlayState", "PlayPause" -> onMainThread { togglePlayPause() }
                    "Pause" -> onMainThread { player.pause() }
                    "Stop" -> onMainThread { stopPlayback() }
                    "NextTrack" -> onMainThread { player.seekToNextMediaItem() }
                    "PreviousTrack" -> onMainThread { player.seekToPreviousMediaItem() }
                    "SetRepeatMode" -> {
                        // Arguments: {RepeatMode: "RepeatNone"|"RepeatAll"|"RepeatOne"}
                        val mode = when (arg("RepeatMode") ?: (args?.keys?.firstOrNull())) {
                            "RepeatOne" -> Player.REPEAT_MODE_ONE
                            "RepeatAll" -> Player.REPEAT_MODE_ALL
                            else -> Player.REPEAT_MODE_OFF
                        }
                        AuraLog.i(AuraTag.REMOTE, "remote set repeat: $mode")
                        onMainThread { player.repeatMode = mode }
                    }
                    "SetShuffleQueue" -> {
                        // Arguments: {Shuffle: "true"|"false"}
                        val enabled = (arg("Shuffle") ?: arg("Enabled") ?: "false")
                            .equals("true", true)
                        AuraLog.i(AuraTag.REMOTE, "remote set shuffle: $enabled")
                        onMainThread { player.shuffleModeEnabled = enabled }
                    }
                    // Volume is never applied to Media3 player.volume (unity gain is
                    // preserved); it is bridged to Home Assistant only while the
                    // opt-in Jellyfin bridge is active. Otherwise log-and-drop.
                    "SetVolume", "VolumeUp", "VolumeDown", "ToggleMute", "Mute", "Unmute" -> {
                        val volume = haVolume
                        if (volume?.isJellyfinBridgeActive() == true) {
                            when (name) {
                                "SetVolume" -> {
                                    val raw = arg("Volume")?.trim()?.toFloatOrNull()
                                    if (raw != null && raw.isFinite()) {
                                        val level = (raw / 100f).coerceIn(0f, 1f)
                                        AuraLog.i(AuraTag.REMOTE, "remote set volume: $level")
                                        volume.setVolume(level)
                                    } else {
                                        AuraLog.w(AuraTag.REMOTE, "remote SetVolume ignored: bad args=$args")
                                    }
                                }
                                "VolumeUp" -> volume.volumeUp()
                                "VolumeDown" -> volume.volumeDown()
                                "ToggleMute" -> volume.toggleMute()
                                "Mute" -> volume.setMute(true)
                                "Unmute" -> volume.setMute(false)
                            }
                        } else {
                            AuraLog.i(AuraTag.REMOTE, "remote $name ignored (volume is AVR-controlled)")
                        }
                    }
                }
            }
        }
    }

    private fun togglePlayPause() {
        if (player.isPlaying) player.pause() else player.playPrepared()
    }

    private fun stopPlayback() {
        player.stop()
        player.clearMediaItems()
    }

    /** ExoPlayer requires all calls on its application thread; dispatch there. */
    private fun onMainThread(block: () -> Unit) {
        main.post(block)
    }

    /**
     * Full shutdown, called from PlaybackService.onDestroy().
     *
     * Cancelling the scope FIRST is what stops `connectWithRetry` from waking
     * 5s later and reconnecting a zombie WebSocket after the service is gone;
     * the socket close is only the polite half. The client's dispatcher pool and
     * connection pool are shut down too, otherwise their threads outlive the
     * service and keep the process's network stack alive.
     */
    fun stop() {
        capabilitiesPublishRequests.close()
        scope.cancel()
        // Best-effort teardown: socket may already be closed or failed during service destroy.
        runCatching { ws?.close(1001, "app closing") }
        ws = null
        isSocketClosed = true
        client?.let { c ->
            // Best-effort teardown: dispatcher pool may already be shut down.
            runCatching { c.dispatcher.executorService.shutdown() }
            // Best-effort teardown: pool eviction failure on shutdown is safe to drop.
            runCatching { c.connectionPool.evictAll() }
        }
        client = null
    }

    companion object {
        /** Where remote "Play" items go in the queue. */
        const val MODE_REPLACE = 0        // Replace queue, start at first item
        const val MODE_INSERT_NEXT = 1    // Insert after the current track ("Play Next")
        const val MODE_APPEND_END = 2     // Append at the end of the queue ("Play Last")
        private val BASE_COMMANDS = listOf(
            "Play", "Playstate", "DisplayMessage", "SetRepeatMode", "SetShuffleQueue"
        )

        /** Volume commands the bridged HA entity can actually handle. */
        internal fun advertisedVolumeCommands(
            bridgeActive: Boolean,
            state: HaVolumeState?
        ): List<String> {
            if (!bridgeActive || state == null || !state.bridgeJellyfinVolume) return emptyList()
            return buildList {
                if (state.supportsSet) {
                    add("SetVolume")
                    add("VolumeUp")
                    add("VolumeDown")
                } else if (state.supportsStep) {
                    add("VolumeUp")
                    add("VolumeDown")
                }
                if (state.supportsMute) {
                    add("ToggleMute")
                    add("Mute")
                    add("Unmute")
                }
            }
        }

        /** Jellyfin `Sessions/Capabilities/Full` body; volume commands only when the HA bridge is active. */
        internal fun capabilitiesJson(
            bridgeActive: Boolean,
            state: HaVolumeState? = null
        ): String = jellyfinJson.encodeToString(
            SessionCapabilitiesRequest(
                supportedCommands = BASE_COMMANDS + advertisedVolumeCommands(bridgeActive, state)
            )
        )
    }
}
