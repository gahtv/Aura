package com.hans.aura.remote

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import com.hans.aura.data.DeviceNames
import com.hans.aura.data.ha.HomeAssistantVolumeController
import com.hans.aura.util.AuraLog
import com.hans.aura.util.AuraTag
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Mirror link server: lets a remote control see which screen Aura is on, read
 * and drive the queue, and ask Aura to navigate.
 *
 *   GET  /state, POST /navigate, POST /control, POST /input
 *   POST /pair/request?name=<device> -> {"token":"…"} (after on-TV consent)
 *   GET  /health -> ok
 *
 * Pairing follows USB-debugging: a device asks, the TV shows a prompt naming
 * the request, and only an explicit Allow mints a token. Everything but
 * GET /health and POST /pair/request requires `X-Aura-Token`.
 *
 * Lifecycle: [init] from the app container, [start] from the Activity, [bind]
 * the Activity for synthetic input and [bindPlayer] once a player exists;
 * [unbind] / [unbindPlayer] clear those references on disposal. The Home
 * Assistant volume controller is bridged through [bindVolume]/[unbindVolume].
 */
object MirrorServer {
    private const val PORT = 8099
    private const val PREFS = "aura_mirror"
    private const val PAIR_TIMEOUT_MS = 90_000L
    private const val READ_TIMEOUT_MS = 2_000
    private const val WORKERS = 8
    private const val QUEUE_CAPACITY = 16

    data class Snapshot(
        val screen: String,
        val itemId: String? = null,
        val title: String? = null,
        val lyrics: Boolean = false
    )

    data class Nav(val screen: String, val itemId: String? = null)
    data class PairingRequest(val name: String)

    private val _state = MutableStateFlow(Snapshot("home"))
    val state: StateFlow<Snapshot> = _state

    private val _nav = MutableSharedFlow<Nav>(extraBufferCapacity = 8)
    val nav: SharedFlow<Nav> = _nav

    /** Non-null while the TV is showing the allow/deny prompt. */
    private val _pairing = MutableStateFlow<PairingRequest?>(null)
    val pairing: StateFlow<PairingRequest?> = _pairing

    @Volatile private var pendingPair: CompletableFuture<Boolean>? = null

    @Volatile private var started = false
    @Volatile private var lyricsVisible = false
    @Volatile private var activityRef: WeakReference<android.app.Activity>? = null
    @Volatile private var token: String? = null
    private var appContext: Context? = null
    private val main = Handler(Looper.getMainLooper())
    private val prefsLock = Any()
    private val pairingLock = Any()
    private val pairRequestLock = Any()

    internal data class QueueEntry(val id: String, val title: String, val artist: String)
    @Volatile private var queue: List<QueueEntry> = emptyList()
    @Volatile private var queueIndex: Int = 0

    @Volatile private var player: com.hans.aura.ui.player.PlayerConnection? = null

    /** Home Assistant volume controller bridged into `/state` and `/control`. */
    @Volatile private var haVolume: HomeAssistantVolumeController? = null

    fun init(context: Context) {
        appContext = context.applicationContext
        DeviceNames.init(context.applicationContext)
        synchronized(prefsLock) {
            token = context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("token", null)
        }
        AuraLog.i(AuraTag.MIRROR, "device=${DeviceNames.get()} paired=${token != null}")
    }

    /** Bind the activity that synthetic input is dispatched into. */
    fun bind(activity: android.app.Activity) {
        activityRef = WeakReference(activity)
    }

    /** Release [activity] on finish; a different (newer) Activity keeps binding. */
    fun unbind(activity: android.app.Activity) {
        if (activityRef?.get() === activity) activityRef = null
    }

    /** The endpoint that owns playback — the Connect half of this link. */
    fun bindPlayer(p: com.hans.aura.ui.player.PlayerConnection) {
        player = p
    }

    /** Release [p] when its owner disposes it (Activity UI disposal). */
    fun unbindPlayer(p: com.hans.aura.ui.player.PlayerConnection) {
        if (player === p) player = null
    }

    /** Bind the HA volume controller exposed to the mirror link. */
    fun bindVolume(controller: HomeAssistantVolumeController) {
        haVolume = controller
    }

    /** Release [controller] when its owner disposes it; a newer binding is kept. */
    fun unbindVolume(controller: HomeAssistantVolumeController) {
        if (haVolume === controller) haVolume = null
    }

    fun deviceName(): String = DeviceNames.get()

    fun isPaired(): Boolean = token != null

    fun unpair() {
        synchronized(prefsLock) {
            token = null
            appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.remove("token")?.apply()
        }
        AuraLog.i(AuraTag.MIRROR, "unpaired")
    }

    /** Called by the on-TV prompt. */
    fun answerPairing(allowed: Boolean) {
        synchronized(pairingLock) {
            pendingPair?.complete(allowed)
            pendingPair = null
            _pairing.value = null
        }
    }

    fun publish(screen: String, itemId: String? = null, title: String? = null) {
        val next = Snapshot(screen, itemId, title, lyricsVisible)
        if (_state.value != next) {
            _state.value = next
            AuraLog.i(
                AuraTag.MIRROR,
                "state ${next.screen} item=${next.itemId ?: "-"} lyrics=${next.lyrics}"
            )
        }
    }

    /** The Now Playing screen has two faces; the remote mirrors whichever is up. */
    fun publishLyrics(visible: Boolean) {
        lyricsVisible = visible
        val current = _state.value
        if (current.lyrics != visible) {
            _state.value = current.copy(lyrics = visible)
            AuraLog.i(AuraTag.MIRROR, "lyrics=$visible")
        }
    }

    fun publishQueue(items: List<Triple<String, String, String>>, index: Int) {
        val next = items.take(300).map { QueueEntry(it.first, it.second, it.third) }
        if (next == queue && index == queueIndex) return
        queue = next
        queueIndex = index
        AuraLog.i(AuraTag.MIRROR, "queue ${next.size} index=$index")
    }

    fun request(screen: String, itemId: String?) {
        val accepted = _nav.tryEmit(Nav(screen, itemId))
        AuraLog.i(
            AuraTag.MIRROR,
            "nav request $screen item=${itemId ?: "-"} accepted=$accepted"
        )
    }

    @Synchronized
    fun start() {
        if (started) return
        started = true
        var server: MirrorHttpServer? = null
        try {
            server = MirrorHttpServer(PORT).apply {
                setAsyncRunner(BoundedAsyncRunner(WORKERS, QUEUE_CAPACITY))
                start(READ_TIMEOUT_MS, true)
            }
            AuraLog.i(AuraTag.MIRROR, "listening on 0.0.0.0:$PORT")
        } catch (t: Throwable) {
            runCatching { server?.stop() } // best-effort cleanup of unbound socket/pool on start failure
            AuraLog.w(AuraTag.MIRROR, "server stopped: ${t.message}")
            started = false
        }
    }

    private class MirrorHttpServer(port: Int) : NanoHTTPD(port) {
        // LAN control API uses small fixed-length responses; disabling gzip also prevents
        // NanoHTTPD from emitting a chunked gzip body on 204 No Content when Accept-Encoding: gzip is sent.
        override fun useGzipWhenAccepted(r: Response): Boolean = false

        override fun serve(session: IHTTPSession): Response {
            val path = session.uri
            val method = session.method
            val query = session.parameters.mapValues { it.value.firstOrNull().orEmpty() }
            val currentToken = MirrorServer.token
            // An unpaired device must not be able to do anything: comparing
            // a missing header against a null token would otherwise let
            // null == null through.
            val authorised = currentToken != null && session.headers["x-aura-token"] == currentToken
            if (!isOpenEndpoint(method, path) && !authorised) {
                AuraLog.w(AuraTag.MIRROR, "rejected $path: bad token")
                return mirrorResponse(Response.Status.UNAUTHORIZED, """{"error":"unauthorized"}""")
            }
            return when {
                path == "/health" && method == Method.GET ->
                    mirrorResponse(Response.Status.OK, "ok", MIRROR_MIME_TEXT)
                path == "/pair/request" && method == Method.POST -> {
                    val name = query["name"]?.takeIf { it.isNotBlank() } ?: "Unknown device"
                    val issued = MirrorServer.promptAndPair(name)
                    if (issued == null) mirrorResponse(Response.Status.FORBIDDEN, """{"error":"denied"}""")
                    else mirrorResponse(Response.Status.OK, pairJson(issued, MirrorServer.deviceName()))
                }
                path == "/state" && method == Method.GET ->
                    mirrorResponse(Response.Status.OK, MirrorServer.stateJson())
                path == "/navigate" && method == Method.POST -> {
                    MirrorServer.request(query["screen"] ?: "home", query["itemId"])
                    mirrorResponse(Response.Status.NO_CONTENT)
                }
                path == "/control" && method == Method.POST -> {
                    val status = MirrorServer.control(query["action"] ?: "", query)
                    val body = if (status == 409) """{"error":"ha_volume_disabled"}""" else ""
                    mirrorResponse(mirrorStatus(status), body)
                }
                path == "/input" && method == Method.POST -> {
                    val key = query["key"] ?: ""
                    val ok = MirrorServer.handleInput(key)
                    AuraLog.i(AuraTag.MIRROR, "input $key ok=$ok")
                    mirrorResponse(mirrorStatus(if (ok) 204 else 400))
                }
                else -> mirrorResponse(Response.Status.NOT_FOUND)
            }
        }
    }

    /**
     * Blocks the calling HTTP thread while the TV shows the prompt. Times out to
     * a denial, so a remote that is ignored never ends up paired by accident.
     */
    private fun promptAndPair(name: String): String? = synchronized(pairRequestLock) {
        val future = CompletableFuture<Boolean>()
        synchronized(pairingLock) {
            pendingPair = future
            _pairing.value = PairingRequest(name)
        }
        AuraLog.i(AuraTag.MIRROR, "pairing request from $name")

        val allowed = try {
            future.get(PAIR_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            AuraLog.i(AuraTag.MIRROR, "pairing timed out for $name")
            false
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            AuraLog.w(AuraTag.MIRROR, "pairing interrupted for $name")
            false
        } catch (e: ExecutionException) {
            // CompletableFuture is only completed by answerPairing; any failure is a denial.
            AuraLog.w(AuraTag.MIRROR, "pairing failed for $name: ${e.message}")
            false
        }
        synchronized(pairingLock) {
            if (pendingPair === future) pendingPair = null
            _pairing.value = null
        }
        if (!allowed) {
            AuraLog.i(AuraTag.MIRROR, "pairing denied for $name")
            return@synchronized null
        }

        val issued = UUID.randomUUID().toString().replace("-", "")
        synchronized(prefsLock) {
            token = issued
            appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                ?.edit()?.putString("token", issued)?.apply()
        }
        AuraLog.i(AuraTag.MIRROR, "paired $name")
        issued
    }

    private fun stateJson(): String =
        stateJson(deviceName(), _state.value, queue, queueIndex, player, haVolume?.state?.value)

    // ---------------- playback / input ----------------

    /** Returns the HTTP status to send: 204 success, 400 bad request, 409 HA volume disabled. */
    private fun control(action: String, query: Map<String, String>): Int {
        dispatchVolumeControl(action, query, haVolume)?.let { status ->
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

    private fun dispatchKey(code: Int): Boolean {
        val activity = activityRef?.get() ?: return false
        main.post {
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
        return true
    }

    private fun handleInput(key: String): Boolean {
        if (key == "playpause") return control("playpause", emptyMap()) == 204
        // "home" is app-level: Android's HOME needs a system permission, and
        // leaving Aura is never what a music remote means by home.
        if (key == "home") {
            request("home", null)
            return true
        }
        val code = mirrorInputKeyCode(key) ?: return false
        return dispatchKey(code)
    }
}
