package com.hans.aura.player.controller

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.hans.aura.playback.PlaybackService
import com.hans.aura.util.AuraLog
import com.hans.aura.util.AuraTag
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal const val DRIFT_CHECK_INTERVAL_MS = 2_500L
internal const val DRIFT_REANCHOR_THRESHOLD_MS = 150L

/**
 * The Media3 [MediaController] half of PlayerConnection: connect and listen.
 *
 * Everything here touches Media3 on the main thread only (a MediaController call
 * from any other thread throws "Player is accessed on the wrong thread"). The
 * listener is forwarded to [Listener] so the facade owns the state flows and can
 * stay free of Media3 listener boilerplate.
 */
class PlaybackController(
    context: Context
) {

    /** Callbacks from the controller, always delivered on the main thread. */
    interface Listener {
        fun onAttached(c: MediaController)
        fun onMediaItemTransition(c: MediaController, mediaId: String?)
        fun onIsPlayingChanged(isPlaying: Boolean)
        fun onShuffleModeEnabledChanged(enabled: Boolean)
        fun onRepeatModeChanged(repeatMode: Int)
        fun onPlaybackStateChanged(c: MediaController, state: Int)
        fun onTimelineChanged(c: MediaController)
        fun onPlayerError(error: PlaybackException) {}
        fun onConnectFailed(error: Throwable) {}
    }

    private val appContext = context.applicationContext

    private val _controller = MutableStateFlow<MediaController?>(null)
    val controller: StateFlow<MediaController?> = _controller

    private val _clock = MutableStateFlow(PlaybackAnchor())
    val clock: StateFlow<PlaybackAnchor> = _clock

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs

    private var listener: Listener? = null

    /** Set once the owner releases this connection; never re-attach after that. */
    @Volatile
    private var released = false

    private val handler = Handler(Looper.getMainLooper())
    private var driftCheckScheduled = false
    private val driftCheckRunnable = Runnable {
        driftCheckScheduled = false
        if (released) return@Runnable
        val c = _controller.value ?: return@Runnable
        val current = _clock.value
        if (!current.playing) return@Runnable
        if (!c.isPlaying) {
            reanchor(c)
            return@Runnable
        }
        val actual = c.currentPosition.coerceAtLeast(0L)
        val predicted = current.positionAt(SystemClock.uptimeMillis())
        if (kotlin.math.abs(actual - predicted) > DRIFT_REANCHOR_THRESHOLD_MS) {
            reanchor(c, actual)
        }
        syncDriftCheck()
    }

    private val sessionListener = object : MediaController.Listener {
        @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
        override fun onCustomCommand(
            controller: MediaController,
            command: SessionCommand,
            args: Bundle
        ): ListenableFuture<SessionResult> {
            if (command != RepeatPlaybackAnchor.command || released) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            val anchor = RepeatPlaybackAnchor.read(args)
                ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
            _clock.value = anchor
            _durationMs.value = anchor.durationMs
            syncDriftCheck()
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    fun setListener(listener: Listener?) {
        this.listener = listener
    }

    /** Publishes a position the facade already computed (late resume). */
    fun publishPosition(ms: Long) {
        _controller.value?.let { reanchor(it, ms) }
    }

    private fun reanchor(c: MediaController, positionMs: Long = c.currentPosition) {
        val duration = c.duration.coerceAtLeast(0L)
        _clock.value = PlaybackAnchor(
            positionMs, SystemClock.uptimeMillis(), c.playbackParameters.speed, c.isPlaying, duration
        )
        _durationMs.value = duration
        syncDriftCheck()
    }

    private fun syncDriftCheck() {
        if (!released && _controller.value != null && _clock.value.playing) {
            if (!driftCheckScheduled) {
                driftCheckScheduled = true
                handler.postDelayed(driftCheckRunnable, DRIFT_CHECK_INTERVAL_MS)
            }
        } else {
            cancelDriftCheck()
        }
    }

    private fun cancelDriftCheck() {
        handler.removeCallbacks(driftCheckRunnable)
        driftCheckScheduled = false
    }

    fun connect() {
        val token = SessionToken(appContext, ComponentName(appContext, PlaybackService::class.java))
        val future = MediaController.Builder(appContext, token).setListener(sessionListener).buildAsync()
        future.addListener({
            val c = try {
                future.get()
            } catch (e: Exception) {
                AuraLog.e(AuraTag.PLAY, "MediaController connection failed: ${e.message}", e)
                if (!released) listener?.onConnectFailed(e)
                return@addListener
            }
            // A teardown/disconnect may land while the controller is still
            // connecting; never re-attach a controller after that.
            if (released) {
                // Best-effort teardown: controller was abandoned before connect completed.
                runCatching { c.release() }
                return@addListener
            }
            _controller.value = c
            attach(c)
        }, ContextCompat.getMainExecutor(appContext))
    }

    private fun attach(c: MediaController) {
        val l = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                listener?.onMediaItemTransition(c, mediaItem?.mediaId)
                reanchor(c, 0L)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                reanchor(c)
                listener?.onIsPlayingChanged(isPlaying)
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                reanchor(c)
            }

            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                reanchor(c)
            }

            override fun onShuffleModeEnabledChanged(enabled: Boolean) {
                listener?.onShuffleModeEnabledChanged(enabled)
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                listener?.onRepeatModeChanged(repeatMode)
            }

            override fun onPlaybackStateChanged(state: Int) {
                reanchor(c)
                listener?.onPlaybackStateChanged(c, state)
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                reanchor(c)
                listener?.onTimelineChanged(c)
            }

            override fun onPlayerError(error: PlaybackException) {
                listener?.onPlayerError(error)
            }
        }
        c.addListener(l)
        reanchor(c)
        syncDriftCheck()

        val sink = listener ?: return
        sink.onAttached(c)
        sink.onIsPlayingChanged(c.isPlaying)
        c.playerError?.let { sink.onPlayerError(it) }
    }

    /**
     * Releases the controller (that IS the disconnect) without touching the
     * player or the service: playback continues in PlaybackService for other
     * clients. Called from [com.hans.aura.ui.player.PlayerConnection.disconnect]
     * (Activity UI disposal) and from its teardown.
     */
    fun release() {
        released = true
        handler.removeCallbacksAndMessages(null)
        driftCheckScheduled = false
        // Best-effort teardown: controller may already be released or disconnected.
        _controller.value?.let { c -> runCatching { c.release() } }
        _controller.value = null
        _clock.value = PlaybackAnchor(anchorUptimeMs = SystemClock.uptimeMillis())
        _durationMs.value = 0L
    }
}
