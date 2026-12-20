package com.hans.aura.remote

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import com.hans.aura.data.DeviceNames
import com.hans.aura.util.AuraLog
import com.hans.aura.util.AuraTag
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.serverConfig
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.engine.*
import io.ktor.server.request.path
import java.lang.ref.WeakReference
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Mirror link server: lets a remote control see which screen Aura is on, read
 * and drive the queue, and ask Aura to navigate.
 *
 *   GET  /state, POST /navigate, POST /control, POST /input
 *   GET  /smart-playlists[?id=…] -> the playlists, or one's tracks
 *   POST /pair/request?name=<device> -> {"token":"…"} (after on-TV consent)
 *   GET  /health -> ok
 *
 * Pairing follows USB-debugging: a device asks, the TV shows a prompt naming
 * the request, and only an explicit Allow mints a token. Everything but
 * GET /health and POST /pair/request requires `X-Aura-Token`.
 *
 * Lifecycle: [init] from the app container, [start] from the Activity, [bind]
 * the Activity for synthetic input and [bindPlayer] once a player exists;
 * [unbind] / [unbindPlayer] clear those references on disposal.
 */
object MirrorServer {
    private const val PORT = 8099
    private const val PREFS = "aura_mirror"
    private const val PAIR_TIMEOUT_MS = 90_000L
    private const val READ_TIMEOUT_MS = 2_000
    private const val READ_TIMEOUT_SECONDS = READ_TIMEOUT_MS / 1000
    private const val MAX_INITIAL_LINE_LENGTH = 4096
    private const val MAX_HEADER_SIZE = 8192

    data class Snapshot(
        val screen: String, val itemId: String? = null, val title: String? = null, val lyrics: Boolean = false
    )

    data class Nav(val screen: String, val itemId: String? = null)
    /** [name] is null when the device did not introduce itself. */
    data class PairingRequest(val name: String?)

    private val _state = MutableStateFlow(Snapshot("home"))
    val state: StateFlow<Snapshot> = _state

    private val _nav = MutableSharedFlow<Nav>(extraBufferCapacity = 8)
    val nav: SharedFlow<Nav> = _nav

    /** Non-null while the TV is showing the allow/deny prompt. */
    private val _pairing = MutableStateFlow<PairingRequest?>(null)
    val pairing: StateFlow<PairingRequest?> = _pairing

    @Volatile private var pendingPair: CompletableDeferred<Boolean>? = null

    @Volatile private var started = false
    @Volatile private var lyricsVisible = false
    @Volatile private var deviceNames: DeviceNames = DeviceNames()
    @Volatile private var activityRef: WeakReference<android.app.Activity>? = null
    @Volatile private var token: String? = null
    private var appContext: Context? = null
    private var server: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>? = null
    private val main = Handler(Looper.getMainLooper())
    private val prefsLock = Any()
    private val pairingLock = Any()
    private val pairRequestLock = Mutex()

    internal data class QueueEntry(val id: String, val title: String, val artist: String)
    @Volatile private var queue: List<QueueEntry> = emptyList()
    @Volatile private var queueIndex: Int = 0

    @Volatile private var player: com.hans.aura.ui.player.PlayerConnection? = null

    /** Null until the app container has built the library behind it. */
    @Volatile var smartPlaylists: SmartPlaylistFeed? = null

    fun init(context: Context, deviceNames: DeviceNames = DeviceNames()) {
        appContext = context.applicationContext
        deviceNames.init(context.applicationContext)
        this.deviceNames = deviceNames
        synchronized(prefsLock) {
            token = context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("token", null)
        }
        AuraLog.i(AuraTag.MIRROR, "device=${deviceNames.get()} paired=${token != null}")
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

    fun deviceName(): String = deviceNames.get()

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
        try {
            val config = serverConfig {
                parentCoroutineContext = CoroutineExceptionHandler { _, error ->
                    AuraLog.w(AuraTag.MIRROR, "server error: ${error.message}")
                }
                module { mirrorRoutes { call, endpoint -> handleMirror(call, endpoint) } }
            }
            server = embeddedServer(
                Netty,
                rootConfig = config,
                configure = {
                    configureMirrorTransport(
                        readTimeoutSeconds = READ_TIMEOUT_SECONDS,
                        maxInitialLineLength = MAX_INITIAL_LINE_LENGTH,
                        maxHeaderSize = MAX_HEADER_SIZE
                    )
                    connector {
                        host = "0.0.0.0"
                        port = PORT
                    }
                }
            ).start(wait = false)
            AuraLog.i(AuraTag.MIRROR, "listening on 0.0.0.0:$PORT")
        } catch (t: Throwable) {
            runCatching { server?.stop(0, 0) } // best-effort cleanup of unbound socket on start failure
            server = null
            AuraLog.w(AuraTag.MIRROR, "server stopped: ${t.message}")
            started = false
        }
    }

    private suspend fun handleMirror(call: ApplicationCall, endpoint: MirrorEndpoint?) {
        val request = call.request
        val query = request.queryParameters.entries()
            .associate { it.key to it.value.firstOrNull().orEmpty() }
        val currentToken = token
        // An unpaired device must not be able to do anything: comparing a
        // missing header against a null token would otherwise let null == null
        // through.
        val authorised = currentToken != null && request.headers["X-Aura-Token"] == currentToken
        if (endpoint?.isOpen != true && !authorised) {
            AuraLog.w(AuraTag.MIRROR, "rejected ${endpoint?.canonicalPath ?: request.path()}: bad token")
            call.respondMirror(HttpStatusCode.Unauthorized, """{"error":"unauthorized"}""")
            return
        }
        when (endpoint) {
            MirrorEndpoint.HEALTH ->
                call.respondMirror(HttpStatusCode.OK, "ok", MIRROR_CONTENT_TYPE_TEXT)
            MirrorEndpoint.PAIR_REQUEST -> {
                val name = query["name"]?.takeIf { it.isNotBlank() }
                val issued = promptAndPair(name)
                if (issued == null) {
                    call.respondMirror(HttpStatusCode.Forbidden, """{"error":"denied"}""")
                } else {
                    call.respondMirror(HttpStatusCode.OK, pairJson(issued, deviceName()))
                }
            }
            MirrorEndpoint.STATE ->
                call.respondMirror(HttpStatusCode.OK, stateJson())
            MirrorEndpoint.NAVIGATE -> {
                request(query["screen"] ?: "home", query["itemId"])
                call.respondMirror(HttpStatusCode.NoContent)
            }
            MirrorEndpoint.CONTROL ->
                call.respondMirror(mirrorStatus(control(query["action"] ?: "", query)))
            MirrorEndpoint.INPUT -> {
                val key = query["key"] ?: ""
                val ok = handleInput(key)
                AuraLog.i(AuraTag.MIRROR, "input $key ok=$ok")
                call.respondMirror(mirrorStatus(ok))
            }
            MirrorEndpoint.SMART_PLAYLISTS -> {
                val feed = smartPlaylists
                val id = query["id"]
                when {
                    feed == null -> call.respondMirror(HttpStatusCode.ServiceUnavailable, """{"error":"not ready"}""")
                    id == null -> call.respondMirror(HttpStatusCode.OK, feed.list().toString())
                    else -> feed.tracks(id).let { (code, body) ->
                        call.respondMirror(HttpStatusCode.fromValue(code), body)
                    }
                }
            }
            null -> call.respondMirror(HttpStatusCode.NotFound)
        }
    }

    /**
     * Suspends the calling request coroutine while the TV shows the prompt.
     * Times out to a denial, so a remote that is ignored never ends up paired by
     * accident. A [Mutex] serializes prompts without blocking worker threads.
     */
    private suspend fun promptAndPair(name: String?): String? = pairRequestLock.withLock {
        val logName = name ?: "Unknown device"
        val pending = CompletableDeferred<Boolean>()
        synchronized(pairingLock) {
            pendingPair = pending
            _pairing.value = PairingRequest(name)
        }
        AuraLog.i(AuraTag.MIRROR, "pairing request from $logName")

        val allowed = try {
            withTimeoutOrNull(PAIR_TIMEOUT_MS) { pending.await() }
        } catch (e: CancellationException) {
            AuraLog.w(AuraTag.MIRROR, "pairing cancelled for $logName: ${e.message}")
            throw e
        } finally {
            synchronized(pairingLock) {
                if (pendingPair === pending) pendingPair = null
                _pairing.value = null
            }
        }
        if (allowed == null) {
            AuraLog.i(AuraTag.MIRROR, "pairing timed out for $logName")
            return@withLock null
        }
        if (!allowed) {
            AuraLog.i(AuraTag.MIRROR, "pairing denied for $logName")
            return@withLock null
        }

        val issued = UUID.randomUUID().toString().replace("-", "")
        synchronized(prefsLock) {
            token = issued
            appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                ?.edit()?.putString("token", issued)?.apply()
        }
        AuraLog.i(AuraTag.MIRROR, "paired $logName")
        issued
    }

    private fun stateJson(): String =
        stateJson(deviceName(), _state.value, queue, queueIndex, player)

    // ---------------- playback / input ----------------

    private fun control(action: String, query: Map<String, String>): Boolean {
        val p = player ?: return false
        if (action !in CONTROL_ACTIONS) return false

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
        return true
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
        if (key == "playpause") return control("playpause", emptyMap())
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
