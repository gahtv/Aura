package com.hans.aura.playback

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.hans.aura.data.JellyfinClient
import com.hans.aura.data.LibraryCache
import com.hans.aura.data.MusicSources
import com.hans.aura.data.PlaybackProgressInfo
import com.hans.aura.data.PlaybackStartInfo
import com.hans.aura.data.PlaybackStopInfo
import com.hans.aura.data.QueueItem
import com.hans.aura.data.ResumePointStore
import com.hans.aura.data.Session
import com.hans.aura.data.invalidateHistoryOnSuccess
import com.hans.aura.util.AuraLog
import com.hans.aura.util.AuraTag
import com.hans.aura.util.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Reports playback start/progress/stop to Jellyfin so server-side
 * play counts, "Recently Played" and resume positions stay accurate.
 */
internal class PlaybackReporter(
    private val jellyfin: JellyfinClient,
    private val player: Player,
    private val scope: CoroutineScope = CoroutineScope(
        Dispatchers.IO + SupervisorJob()
    ),
    private val onPlayReported: suspend (itemId: String) -> Unit = {},
    private val libraryCache: LibraryCache? = null,
    private val resumePoints: ResumePointStore = ResumePointStore(),
    private val isOutputReleased: () -> Boolean = { false }
) {
    private var playSessionId: String = UUID.randomUUID().toString()
    private var currentItemId: String? = null
    private var handler: Handler? = null
    private var session: Session? = null
    private var lastProgressAt = 0L
    private var lastPausedReported: Boolean? = null
    private var lastProgressTicks = 0L
    /** Last position seen for [currentItemId] — the stop report needs it. */
    private var lastTicksForCurrent = 0L

    fun start() {
        if (MusicSources.current?.reportsPlayState == false) return
        // The service belongs to the session that started it, including ticks during teardown.
        val session = jellyfin.auth.session
        this.session = session
        val h = Handler(Looper.getMainLooper())
        handler = h
        h.post(object : Runnable {
            override fun run() {
                val p = player
                val item = p.currentMediaItem
                val idle = (p.playbackState == Player.STATE_IDLE && !isOutputReleased()) ||
                    p.playbackState == Player.STATE_ENDED
                if (item != null && (p.isPlaying || (!idle && !p.playWhenReady))) {
                    // Playing, or parked on a prepared-but-paused track.
                    val id = item.mediaId
                    val paused = !p.isPlaying
                    val ticks = p.currentPosition.coerceAtLeast(0) * 10_000L
                    if (id != currentItemId) {
                        AuraLog.i(AuraTag.REPORT, "start $id")
                        currentItemId?.let { oldId ->
                            val oldTicks = lastTicksForCurrent.coerceAtLeast(0)
                            val oldSessionId = playSessionId
                            session?.let { resumePoints.save(it, oldId, oldTicks / 10_000L) }
                            AuraLog.i(AuraTag.REPORT, "switch stop old=$oldId at=$oldTicks")
                            scope.launch {
                                runCatchingCancellable {
                                    jellyfin.api.reportPlaybackStopped(
                                        PlaybackStopInfo(
                                            itemId = oldId,
                                            playSessionId = oldSessionId,
                                            positionTicks = oldTicks,
                                            mediaSourceId = oldId
                                        )
                                    ).invalidateHistoryOnSuccess(oldId, libraryCache)
                                }.onFailure {
                                    AuraLog.w(AuraTag.REPORT, "stop failed: ${it.message}")
                                }
                            }
                        }
                        currentItemId = id
                        lastTicksForCurrent = ticks
                        lastProgressTicks = ticks
                        playSessionId = UUID.randomUUID().toString()
                        lastProgressAt = SystemClock.elapsedRealtime()
                        val report = PlaybackStartInfo(
                            itemId = id,
                            playSessionId = playSessionId,
                            canSeek = true,
                            isPaused = paused,
                            positionTicks = ticks,
                            mediaSourceId = id,
                            nowPlayingQueue = queueSnapshot(p),
                            repeatMode = repeatModeString(p),
                            playbackOrder = playbackOrderString(p)
                        )
                        scope.launch {
                            runCatchingCancellable {
                                val response = jellyfin.api.reportPlaybackStart(report).invalidateHistoryOnSuccess(id, libraryCache)
                                if (response.isSuccessful && jellyfin.auth.session?.userId == session?.userId) {
                                    onPlayReported(id)
                                }
                            }.onFailure {
                                AuraLog.w(AuraTag.REPORT, "playbackStart failed: ${it.message}")
                            }
                        }
                    } else {
                        val now = SystemClock.elapsedRealtime()
                        lastTicksForCurrent = ticks
                        val pausedChanged = lastPausedReported != paused
                        if (pausedChanged) lastProgressAt = 0L
                        if (now - lastProgressAt >= 10_000L) {
                            if (!paused || pausedChanged || ticks != lastProgressTicks) {
                                session?.let { resumePoints.save(it, id, ticks / 10_000L) }
                            }
                            lastProgressTicks = ticks
                            lastPausedReported = paused
                            lastProgressAt = now
                            val report = PlaybackProgressInfo(
                                itemId = id,
                                playSessionId = playSessionId,
                                isPaused = paused,
                                positionTicks = ticks,
                                mediaSourceId = id,
                                nowPlayingQueue = queueSnapshot(p),
                                repeatMode = repeatModeString(p),
                                playbackOrder = playbackOrderString(p)
                            )
                            scope.launch {
                                runCatchingCancellable {
                                    jellyfin.api.reportPlaybackProgress(report)
                                }.onFailure {
                                    AuraLog.w(AuraTag.REPORT, "progress failed: ${it.message}")
                                }
                            }
                        }
                    }
                } else if (currentItemId != null && idle) {
                    currentItemId?.let { oldId ->
                        val ticks = p.currentPosition.coerceAtLeast(0) * 10_000L
                        saveFinalPosition(oldId)
                        val sessionId = playSessionId
                        AuraLog.i(AuraTag.REPORT, "session stopped $oldId")
                        currentItemId = null
                        scope.launch {
                            runCatchingCancellable {
                                jellyfin.api.reportPlaybackStopped(
                                    PlaybackStopInfo(
                                        itemId = oldId,
                                        playSessionId = sessionId,
                                        positionTicks = ticks,
                                        mediaSourceId = oldId
                                    )
                                ).invalidateHistoryOnSuccess(oldId, libraryCache)
                            }.onFailure {
                                AuraLog.w(AuraTag.REPORT, "stop failed: ${it.message}")
                            }
                        }
                    }
                }
                h.postDelayed(this, 1_000L)
            }
        })
    }

    private fun repeatModeString(p: Player): String = when (p.repeatMode) {
        Player.REPEAT_MODE_ONE -> "RepeatOne"
        Player.REPEAT_MODE_ALL -> "RepeatAll"
        else -> "RepeatNone"
    }

    private fun playbackOrderString(p: Player): String = if (p.shuffleModeEnabled) "Shuffle" else "Default"

    /** The player's queue as server QueueItems (Id only) for the web remote. */
    private fun queueSnapshot(p: Player): List<QueueItem> =
        (0 until p.mediaItemCount).map { QueueItem(id = p.getMediaItemAt(it).mediaId) }

    fun onError(error: PlaybackException) {
        AuraLog.e(
            AuraTag.PLAY,
            "playback error code=${error.errorCodeName} message=${error.message}"
        )
    }

    private fun saveFinalPosition(itemId: String) {
        val session = session ?: return
        val position = if (player.currentMediaItem?.mediaId == itemId) player.currentPosition
        else lastTicksForCurrent / 10_000L
        resumePoints.save(session, itemId, position)
    }

    fun stop() {
        handler?.removeCallbacksAndMessages(null)
        handler = null
        currentItemId?.let(::saveFinalPosition)
        currentItemId = null
        scope.cancel()
    }
}
