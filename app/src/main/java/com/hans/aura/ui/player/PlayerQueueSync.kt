package com.hans.aura.ui.player

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import com.hans.aura.data.SourceQueries
import com.hans.aura.model.Track
import com.hans.aura.player.controller.AutoplayPolicy
import com.hans.aura.player.controller.PlaybackController
import com.hans.aura.player.controller.QueueItemLoader
import com.hans.aura.player.controller.QueueRegistry
import com.hans.aura.util.AuraLog
import com.hans.aura.util.AuraTag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * One entry in playback order with a stable per-entry [id] allocated
 * independently of [track.id] and display position so duplicate tracks keep
 * distinct lazy keys and focus IDs across removals, moves, and shuffle toggles.
 */
data class QueueEntry(
    val id: Long,
    val queueIndex: Int,
    val track: Track
)

/**
 * Mirrors MediaController timeline state into [PlayerConnection]'s queue flows
 * and lazily resolves unknown mediaIds (e.g. remote "Play On" casts).
 */
internal class PlayerQueueSync(
    private val scope: CoroutineScope,
    private val registry: QueueRegistry,
    private val queueItemLoader: QueueItemLoader,
    private val currentItem: MutableStateFlow<Track?>,
    private val queue: MutableStateFlow<List<Track>>,
    private val queueReady: MutableStateFlow<Boolean>,
    private val queueIndex: MutableStateFlow<Int>,
    private val upcoming: MutableStateFlow<List<IndexedValue<Track>>>,
    private val playOrder: MutableStateFlow<List<QueueEntry>>,
    private val shuffleEnabled: MutableStateFlow<Boolean>,
    private val repeatMode: MutableStateFlow<Int>
) {

    /** Resolve a mediaId to a Track, fetching from the server when the
     *  item wasn't queued by this UI (e.g. remote "Play On" casts). */
    fun syncItem(c: MediaController, mediaId: String?) {
        if (mediaId == null) {
            currentItem.value = null
            return
        }
        val known = registry.get(mediaId)
        if (known != null) {
            currentItem.value = known
        } else {
            currentItem.value = null
            scope.launch {
                val item = try {
                    queueItemLoader.load(mediaId) {
                        SourceQueries.item(mediaId) as? Track ?: error("Track not found: $mediaId")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AuraLog.w(AuraTag.PLAY, "current-track metadata fetch failed for mediaId=$mediaId: ${e.message}", e)
                    return@launch
                }
                // Only publish if this is still the current item.
                if (c.currentMediaItem?.mediaId == mediaId) {
                    currentItem.value = item
                }
                readQueue(c)
            }
        }
    }

    fun readQueue(c: MediaController) {
        val ids = (0 until c.mediaItemCount).map { c.getMediaItemAt(it).mediaId }
        val resolved = ArrayList<Track>(ids.size)
        val missing = ArrayList<String>()
        for (id in ids) {
            val item = registry.get(id)
            if (item != null) resolved.add(item) else missing.add(id)
        }
        queue.value = resolved
        queueIndex.value = c.currentMediaItemIndex
        shuffleEnabled.value = c.shuffleModeEnabled
        repeatMode.value = c.repeatMode
        readUpcoming(c)
        // Fetch any items the UI doesn't know yet (remote cast items).
        queueReady.value = missing.isEmpty()
        if (missing.isNotEmpty()) {
            scope.launch {
                try {
                    queueItemLoader.loadAll(missing) { id ->
                        SourceQueries.item(id) as? Track ?: error("Track not found: $id")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AuraLog.w(AuraTag.PLAY, "queue metadata fetch failed for ${missing.size} item(s): ${e.message}", e)
                    queueReady.value = true
                    return@launch
                }
                readQueue(c)
            }
        }
    }

    fun readUpcoming(c: MediaController) {
        val timeline = c.currentTimeline
        val count = timeline.windowCount
        val liveIds = (0 until count).map { c.getMediaItemAt(it).mediaId }
        val entryIds = registry.syncEntryIds(liveIds)
        // Next skips to another item even when the current item repeats.
        val repeat = if (c.repeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else c.repeatMode
        upcoming.value = upcomingIndices(count, c.currentMediaItemIndex) { index ->
            timeline.getNextWindowIndex(index, repeat, c.shuffleModeEnabled)
        }.mapNotNull { index ->
            registry.get(liveIds[index])?.let { IndexedValue(index, it) }
        }
        playOrder.value = queueIndices(
            count,
            c.currentMediaItemIndex,
            previous = { timeline.getPreviousWindowIndex(it, Player.REPEAT_MODE_OFF, c.shuffleModeEnabled) },
            next = { timeline.getNextWindowIndex(it, repeat, c.shuffleModeEnabled) }
        ).mapNotNull { index ->
            registry.get(liveIds[index])?.let { QueueEntry(entryIds[index], index, it) }
        }
    }

    fun createListener(
        controller: () -> MediaController?,
        autoplay: AutoplayPolicy,
        hasLoadedMedia: MutableStateFlow<Boolean>,
        isPlayingState: MutableStateFlow<Boolean>,
        playbackError: MutableStateFlow<PlaybackError?>,
        onClearConnectFailure: () -> Unit,
        onPlayingStarted: () -> Unit,
        handleConnectFailed: (Throwable) -> Unit
    ): PlaybackController.Listener = object : PlaybackController.Listener {
        override fun onAttached(c: MediaController) {
            onClearConnectFailure()
            hasLoadedMedia.value = c.currentMediaItem != null
            syncItem(c, c.currentMediaItem?.mediaId)
            readQueue(c)
        }

        override fun onMediaItemTransition(c: MediaController, mediaId: String?) {
            playbackError.value = null
            hasLoadedMedia.value = mediaId != null
            syncItem(c, mediaId)
            queueIndex.value = c.currentMediaItemIndex
            readUpcoming(c)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            isPlayingState.value = isPlaying
            if (isPlaying) {
                playbackError.value = null
                onPlayingStarted()
            }
        }

        override fun onShuffleModeEnabledChanged(enabled: Boolean) {
            shuffleEnabled.value = enabled
            controller()?.let { readUpcoming(it) }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            this@PlayerQueueSync.repeatMode.value = repeatMode
            controller()?.let { readUpcoming(it) }
        }

        override fun onPlaybackStateChanged(c: MediaController, state: Int) {
            readQueue(c)
            // Queue ran out at the last track: keep the music going.
            if (state == Player.STATE_ENDED) autoplay.maybeContinue(c)
        }

        override fun onTimelineChanged(c: MediaController) {
            // Remote Play Next/Last mutate the playlist without a playback
            // state change — keep the queue screen in sync.
            readQueue(c)
        }

        override fun onPlayerError(error: PlaybackException) {
            playbackError.value = error.toPlaybackError()
        }

        override fun onConnectFailed(error: Throwable) {
            handleConnectFailed(error)
        }
    }
}
