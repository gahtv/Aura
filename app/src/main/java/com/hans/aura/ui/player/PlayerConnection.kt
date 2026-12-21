package com.hans.aura.ui.player

import android.content.Context
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import com.hans.aura.AuraApp
import com.hans.aura.R
import com.hans.aura.data.ResumePointStore
import com.hans.aura.data.Session
import com.hans.aura.model.Track
import com.hans.aura.playback.PlaybackService
import com.hans.aura.player.controller.AutoplayPolicy
import com.hans.aura.player.controller.PlaybackAnchor
import com.hans.aura.player.controller.PlaybackController
import com.hans.aura.player.controller.QueueItemLoader
import com.hans.aura.player.controller.QueueRegistry
import com.hans.aura.player.controller.ResumePolicy
import com.hans.aura.player.controller.SleepTimer
import com.hans.aura.ui.common.NavRequests
import com.hans.aura.ui.common.UiText
import com.hans.aura.util.PerfTrace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Single shared connection to the playback session, exposed as state flows.
 *
 * This class is the stable, Compose-facing API (the `ui` package depends on
 * StateFlows and command methods keep their signatures), while the work is split
 * into focused helpers under `com.hans.aura.player.controller` and sibling files:
 *
 *  - [QueueRegistry]      mediaId -> item registry, queue-id snapshot, smart order
 *  - [ResumePolicy]       "resume where you left off" thresholds
 *  - [AutoplayPolicy]     Instant Mix continuation when the queue ends
 *  - [SleepTimer]         pause-after-N-minutes countdown
 *  - [PlaybackController] the MediaController connection, listener and ticker
 *  - [PlayerQueueSync]    timeline/metadata mirroring into queue StateFlows
 *  - [PlayerQueueCommands] queue mutations and smart-shuffle reordering
 *
 * MediaItems carry only mediaId + URI (media3 1.6 exposes no extras payload);
 * the full Track is kept in the registry. The stream URI never embeds the
 * token — the playback service's DataSource factory adds the Authorization
 * header to every request.
 */
class PlayerConnection(
    context: Context,
    private val sessionProvider: () -> Session?
) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** The app graph's one-shot nav requests; the session effects observe these. */
    private val navRequests: NavRequests =
        (appContext as? AuraApp)?.container?.navRequests ?: NavRequests()

    /** mediaId -> full item (UI metadata, Atmos badge, lyrics, reporting). */
    private val registry = QueueRegistry()
    private val queueItemLoader = QueueItemLoader(scope, registry)

    private val resumePoints: ResumePointStore =
        (appContext as? AuraApp)?.container?.resumePoints ?: ResumePointStore()

    private val resumePolicy = ResumePolicy(resumePoints)

    private val playback = PlaybackController(context)

    private val autoplay = AutoplayPolicy(
        registry = registry,
        scope = scope,
        toMediaItem = ::toMediaItem
    ) { block -> onMainThread(block) }

    private val sleep = SleepTimer(scope) {
        // Pause only: never stop, never unqueue — the user picks up where the
        // timer cut in. Media3 must be touched on the main thread.
        onMainThread { playback.controller.value?.pause() }
    }

    /** Set by [teardown]/[disconnect]: never re-attach after the connection closes. */
    @Volatile
    private var closed = false

    @Volatile
    private var connectFailure: Throwable? = null

    private var playStartTrace: PerfTrace.Section? = null

    private val _currentItem = MutableStateFlow<Track?>(null)
    private val _hasLoadedMedia = MutableStateFlow(false)
    private val _isPlaying = MutableStateFlow(false)
    private val _queue = MutableStateFlow<List<Track>>(emptyList())
    private val _queueReady = MutableStateFlow(false)
    private val _queueIndex = MutableStateFlow(0)
    private val _upcoming = MutableStateFlow<List<IndexedValue<Track>>>(emptyList())
    private val _playOrder = MutableStateFlow<List<QueueEntry>>(emptyList())
    private val _shuffleEnabled = MutableStateFlow(false)
    private val _repeatMode = MutableStateFlow(Player.REPEAT_MODE_OFF)
    private val _smartShuffle = MutableStateFlow(false)
    private val _playbackError = MutableStateFlow<PlaybackError?>(null)

    private val queueSync = PlayerQueueSync(
        scope = scope,
        registry = registry,
        queueItemLoader = queueItemLoader,
        currentItem = _currentItem,
        queue = _queue,
        queueReady = _queueReady,
        queueIndex = _queueIndex,
        upcoming = _upcoming,
        playOrder = _playOrder,
        shuffleEnabled = _shuffleEnabled,
        repeatMode = _repeatMode
    )

    private val queueCommands = PlayerQueueCommands(
        scope = scope,
        registry = registry,
        resumePolicy = resumePolicy,
        resumePoints = resumePoints,
        autoplay = autoplay,
        playback = playback,
        sessionProvider = sessionProvider,
        controller = ::controller,
        controllerOrSurfaceError = ::controllerOrSurfaceError,
        toMediaItem = ::toMediaItem,
        onMainThread = ::onMainThread,
        playbackError = _playbackError,
        hasLoadedMedia = _hasLoadedMedia,
        smartShuffle = _smartShuffle,
        onStartPlayTrace = { playWhenReady ->
            playStartTrace?.end()
            playStartTrace = if (playWhenReady) PerfTrace.begin(PerfTrace.PLAY_START) else null
        },
        navRequests = navRequests
    )

    /** True while the queue's upcoming items are in smart (least-played) order. */
    val smartShuffle: StateFlow<Boolean> = _smartShuffle

    val current: StateFlow<Track?> = _currentItem
    /** True while the player holds a media item, independent of metadata resolution. */
    val hasLoadedMedia: StateFlow<Boolean> = _hasLoadedMedia.asStateFlow()
    val isPlaying: StateFlow<Boolean> = _isPlaying
    val playbackError: StateFlow<PlaybackError?> = _playbackError
    val clock: StateFlow<PlaybackAnchor> = playback.clock
    val durationMs: StateFlow<Long> = playback.durationMs
    val queue: StateFlow<List<Track>> = _queue
    val queueReady: StateFlow<Boolean> = _queueReady
    val queueIndex: StateFlow<Int> = _queueIndex
    val upcoming: StateFlow<List<IndexedValue<Track>>> = _upcoming
    val playOrder: StateFlow<List<QueueEntry>> = _playOrder
    val shuffleEnabled: StateFlow<Boolean> = _shuffleEnabled
    val repeatMode: StateFlow<Int> = _repeatMode

    internal fun currentPositionMs(): Long =
        clock.value.positionAt(SystemClock.uptimeMillis())

    /** Milliseconds left on the sleep timer, null when no timer is running. */
    val sleepRemaining: StateFlow<Long?> = sleep.remaining

    init {
        playback.setListener(
            queueSync.createListener(
                controller = ::controller,
                autoplay = autoplay,
                hasLoadedMedia = _hasLoadedMedia,
                isPlayingState = _isPlaying,
                playbackError = _playbackError,
                onClearConnectFailure = { connectFailure = null },
                onPlayingStarted = {
                    playStartTrace?.end()
                    playStartTrace = null
                },
                handleConnectFailed = { error ->
                    // Record the failure and surface it when the user initiates playback,
                    // rather than popping a focus-stealing error banner while browsing.
                    connectFailure = error
                }
            )
        )
        playback.connect()
    }

    private fun controller(): MediaController? = playback.controller.value

    private fun controllerOrSurfaceError(): MediaController? {
        controller()?.let { return it }
        connectFailure?.let { err ->
            _playbackError.value = PlaybackError(
                message = UiText.Res(R.string.playback_error_service),
                detail = err::class.java.simpleName
            )
        }
        return null
    }

    // ---- Commands ----

    /**
     * Start playback of [items] at [startIndex].
     *
     * Resume-where-you-left-off is decided by [ResumePolicy]: a DELIBERATE
     * single-track tap starts at the user's saved position when that is past the
     * first 15s and not within the last 10s. Play-all / shuffle / Play Next /
     * Add to queue never resume (they pass resume = false).
     */
    fun playQueue(
        items: List<Track>,
        startIndex: Int,
        playWhenReady: Boolean = true,
        resume: Boolean? = null
    ) = queueCommands.playQueue(items, startIndex, playWhenReady, resume)

    /** Insert after the current track ("Play Next"); starts playback if idle. */
    fun playNext(items: List<Track>) = queueCommands.playNext(items)

    /** Append at the end of the queue; starts playback if idle. */
    fun addToQueue(items: List<Track>) = queueCommands.addToQueue(items)

    fun playPause() { controller()?.let { if (it.isPlaying) it.pause() else it.play() } }

    fun play() { controller()?.play() }
    fun pause() { controller()?.pause() }

    /**
     * Play/Pause as a media button means it: on the playback intent, not on whether
     * sound comes out right now. While a track buffers with playback pending,
     * `isPlaying` is false but the press must still cancel the pending start.
     */
    fun togglePlayWhenReady() { controller()?.let { if (it.playWhenReady) it.pause() else it.play() } }

    fun clearPlaybackError() {
        _playbackError.value = null
    }

    /** Clear the error and retry the loaded item from where the player stopped. */
    fun retryPlayback() = onMainThread {
        _playbackError.value = null
        val c = controller() ?: return@onMainThread
        if (c.currentMediaItem == null) return@onMainThread
        c.prepare()
        c.play()
    }
    fun next() { controller()?.seekToNextMediaItem() }
    fun previous() { controller()?.seekToPreviousMediaItem() }

    /**
     * Previous as a media button means it, as the media session does: past the restart
     * threshold, or on the first track, it restarts the current track; otherwise it goes
     * to the one before. [previous] stays an explicit skip between queue items.
     */
    fun previousOrRestart() { controller()?.seekToPrevious() }
    fun seekTo(ms: Long) { controller()?.seekTo(ms) }
    fun seekBy(deltaMs: Long) = onMainThread {
        val c = controller() ?: return@onMainThread
        val duration = c.duration
        if (duration <= 0) return@onMainThread
        val position = currentPositionMs().coerceIn(0, duration)
        c.seekTo(position + deltaMs.coerceIn(-position, duration - position))
    }
    fun skipToQueue(index: Int) { controller()?.seekTo(index, 0) }

    fun removeFromQueue(index: Int) = queueCommands.removeFromQueue(index)

    /** Moves the queue entry at [from] to position [to] on the main thread. */
    fun moveInQueue(from: Int, to: Int) = queueCommands.moveInQueue(from, to)

    /** Drops every entry after the current one while keeping the current track playing. */
    fun clearUpcoming() = queueCommands.clearUpcoming()

    fun setShuffle(enabled: Boolean) { controller()?.shuffleModeEnabled = enabled }
    fun setRepeat(mode: Int) { controller()?.repeatMode = mode }

    // ---- Sleep timer -------------------------------------------------------

    /** Pause playback after [seconds] (UI passes minutes * 60; tests pass 5). */
    fun startSleepTimer(seconds: Int) = sleep.start(seconds)

    fun cancelSleepTimer() = sleep.cancel()

    // ---- Smart shuffle -----------------------------------------------------

    /** Reorders the upcoming items least-played / longest-unplayed first ([QueueRegistry.smartOrder]). */
    fun applySmartOrder() = queueCommands.applySmartOrder()

    /** Puts the upcoming items back in the order they had before [applySmartOrder]. */
    fun restoreNormalOrder() = queueCommands.restoreNormalOrder()

    /** Media3 player access is main-thread-only; run now when already there. */
    private fun onMainThread(block: () -> Unit) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            block()
        } else {
            android.os.Handler(android.os.Looper.getMainLooper()).post(block)
        }
    }

    private fun clearUiState() {
        _currentItem.value = null
        _hasLoadedMedia.value = false
        _isPlaying.value = false
        _queue.value = emptyList()
        _queueIndex.value = 0
        _upcoming.value = emptyList()
        _playOrder.value = emptyList()
        _playbackError.value = null
        sleep.clear()
    }

    /**
     * Releases this connection's MediaController and cancels its scope WITHOUT
     * stopping playback or the playback service.
     */
    fun disconnect() {
        if (closed) return
        closed = true
        // Stop listening before releasing so no callback lands mid-cancel.
        playback.setListener(null)
        playback.release()
        clearUiState()
        scope.cancel()
    }

    /**
     * Drop everything this connection holds for the CURRENT server, on the way
     * to a login screen. Main thread only (MediaController/ExoPlayer rule).
     *
     * @return number of registry entries dropped (for the AURA_AUTH breadcrumb).
     */
    fun teardown(): Int {
        if (closed) return 0
        closed = true
        val items = registry.clear()
        playback.setListener(null)
        playback.controller.value?.let { c ->
            // Best-effort teardown: controller may already be dead when leaving the session.
            runCatching { c.stop() }
            // Best-effort teardown: clearing items on an already-disconnected controller is safe to drop.
            runCatching { c.clearMediaItems() }
        }
        playback.release()
        clearUiState()
        _shuffleEnabled.value = false
        _repeatMode.value = Player.REPEAT_MODE_OFF
        _smartShuffle.value = false
        registry.resetOrderState()
        autoplay.reset()
        // The ticker and any in-flight metadata fetch belong to the dead session.
        scope.cancel()
        // Best-effort teardown: service may already be stopped or unbound on sign-out.
        runCatching {
            appContext.stopService(
                android.content.Intent(appContext, PlaybackService::class.java)
            )
        }
        return items
    }

    companion object {
        /**
         * Smart shuffle (pure, deterministic). Delegates to [QueueRegistry] so
         * the ordering rule has exactly one implementation.
         */
        fun smartOrder(items: List<Track>): List<Track> =
            QueueRegistry.smartOrder(items)

        /** Atmos = DD+ with JOC object coding; only E-AC3 JOC survives as Atmos. */
        fun isAtmos(item: Track?): Boolean = item?.isAtmos == true
    }

    internal fun toMediaItem(item: Track, serverUrl: String): MediaItem =
        com.hans.aura.player.controller.toMediaItem(
            item, serverUrl, unknownArtist = appContext.getString(R.string.unknown_artist)
        )
}
