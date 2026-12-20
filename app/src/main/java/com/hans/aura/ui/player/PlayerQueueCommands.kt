package com.hans.aura.ui.player

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import com.hans.aura.data.ResumePointStore
import com.hans.aura.data.Session
import com.hans.aura.data.SourceQueries
import com.hans.aura.model.Track
import com.hans.aura.player.controller.AutoplayPolicy
import com.hans.aura.player.controller.PlaybackController
import com.hans.aura.player.controller.QueueRegistry
import com.hans.aura.player.controller.ResumePolicy
import com.hans.aura.ui.common.NavRequests
import com.hans.aura.util.AuraLog
import com.hans.aura.util.AuraTag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Queue mutation and smart-shuffle commands for [PlayerConnection].
 * Every MediaController call runs on the main thread and keeps [QueueRegistry] in sync.
 */
internal class PlayerQueueCommands(
    private val scope: CoroutineScope,
    private val registry: QueueRegistry,
    private val resumePolicy: ResumePolicy,
    private val resumePoints: ResumePointStore,
    private val autoplay: AutoplayPolicy,
    private val playback: PlaybackController,
    private val sessionProvider: () -> Session?,
    private val controller: () -> MediaController?,
    private val controllerOrSurfaceError: () -> MediaController?,
    private val toMediaItem: (Track, String) -> MediaItem,
    private val onMainThread: (() -> Unit) -> Unit,
    private val playbackError: MutableStateFlow<PlaybackError?>,
    private val hasLoadedMedia: MutableStateFlow<Boolean>,
    private val smartShuffle: MutableStateFlow<Boolean>,
    private val onStartPlayTrace: (Boolean) -> Unit,
    private val navRequests: NavRequests
) {

    fun playQueue(
        items: List<Track>,
        startIndex: Int,
        playWhenReady: Boolean = true,
        resume: Boolean? = null
    ) {
        // An empty list (a smart playlist nothing matches yet) must not stop what is playing.
        if (items.isEmpty()) return
        val c = controllerOrSurfaceError() ?: return
        val session = sessionProvider() ?: return
        playbackError.value = null

        // Pressing the track that is ALREADY playing from this same list must not
        // restart it from zero — treat it as "show me what's playing". Requires
        // the same queue (same context), so re-tapping a track in a different
        // album still starts playback, and a finished/idle track still replays.
        val tapped = items.getOrNull(startIndex)
        val activeTrack = tapped?.takeIf {
            c.playbackState != Player.STATE_IDLE && c.playbackState != Player.STATE_ENDED &&
                c.currentMediaItem?.mediaId == it.id
        }
        if (activeTrack != null && registry.sameQueue(c, items)) {
            AuraLog.d(AuraTag.QUEUE, "playQueue: already playing ${activeTrack.id} -> now playing")
            navRequests.requestNowPlaying()
            return
        }

        onStartPlayTrace(playWhenReady)

        // A new queue means a new autoplay chain and no smart order to undo.
        autoplay.reset()
        smartShuffle.value = false
        registry.normalOrderIds = null

        val resumeAllowed = resumePolicy.allowsResume(startIndex, items.size, playWhenReady, resume)
        if (activeTrack != null) {
            resumePoints.save(session, activeTrack.id, c.currentPosition)
        }
        val resumeMs = if (resumeAllowed) resumePolicy.positionMs(session, tapped) else null
        if (tapped != null && resumeAllowed) {
            if (resumeMs != null) {
                AuraLog.d(
                    AuraTag.RESUME,
                    "item=${tapped.id} at=$resumeMs dur=${tapped.durationMs}"
                )
            } else {
                // No usable position on the item we were handed: either the
                // browse query didn't carry server playback state, or LibraryCache served a
                // copy fetched BEFORE this track was last played (a cached
                // position of 0 is stale, not "never played"). One item fetch
                // settles it, and it only happens on an explicit tap.
                resumeAfterFetch(c, session, tapped)
            }
        }

        registry.putAll(items)
        registry.setQueue(items.map { it.id })
        c.setMediaItems(
            items.map { toMediaItem(it, session.serverUrl) },
            startIndex,
            resumeMs ?: 0L
        )
        hasLoadedMedia.value = items.isNotEmpty()
        c.playWhenReady = playWhenReady
        c.prepare()
    }

    /** Late resume for items whose server playback state the browse query didn't return. */
    private fun resumeAfterFetch(c: MediaController, session: Session, item: Track) {
        scope.launch {
            val full = try {
                SourceQueries.item(item.id) as? Track
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AuraLog.w(AuraTag.PLAY, "late resume fetch failed for item=${item.id}: ${e.message}", e)
                return@launch
            } ?: return@launch
            registry.put(full)
            AuraLog.d(
                AuraTag.RESUME,
                "fetched item=${item.id} resume=${full.resumePositionMs ?: -1} " +
                    "dur=${full.durationMs}"
            )
            val ms = resumePolicy.positionMs(session, full) ?: return@launch
            onMainThread {
                // Only when the track actually started from the top; a user who
                // already scrubbed or skipped must not be moved back.
                if (c.currentMediaItem?.mediaId == item.id && c.currentPosition < 5_000) {
                    c.seekTo(ms)
                    playback.publishPosition(ms)
                    AuraLog.d(
                        AuraTag.RESUME,
                        "item=${item.id} at=$ms dur=${full.durationMs} (late)"
                    )
                }
            }
        }
    }

    fun playNext(items: List<Track>) {
        val c = controllerOrSurfaceError() ?: return
        val serverUrl = sessionProvider()?.serverUrl ?: return
        registry.putAll(items)
        val wasEmpty = c.mediaItemCount == 0
        val at = if (wasEmpty) 0 else c.currentMediaItemIndex + 1
        AuraLog.d(
            AuraTag.QUEUE,
            "playNext ${items.map { it.name }} at=$at size=${c.mediaItemCount}"
        )
        registry.insertIntoQueue(at, items.map { it.id })
        c.addMediaItems(at, items.map { toMediaItem(it, serverUrl) })
        if (wasEmpty) { c.prepare(); c.playWhenReady = true }
    }

    fun addToQueue(items: List<Track>) {
        val c = controllerOrSurfaceError() ?: return
        val serverUrl = sessionProvider()?.serverUrl ?: return
        registry.putAll(items)
        val wasEmpty = c.mediaItemCount == 0
        AuraLog.d(
            AuraTag.QUEUE,
            "addToQueue ${items.map { it.name }} size=${c.mediaItemCount}"
        )
        registry.appendToQueue(items.map { it.id })
        c.addMediaItems(items.map { toMediaItem(it, serverUrl) })
        if (wasEmpty) { c.prepare(); c.playWhenReady = true }
    }

    fun removeFromQueue(index: Int) = onMainThread {
        val c = controller() ?: return@onMainThread
        if (index !in 0 until c.mediaItemCount) return@onMainThread
        registry.removeFromQueue(index)
        c.removeMediaItem(index)
        AuraLog.d(AuraTag.QUEUE, "remove index $index, ${c.mediaItemCount} left")
    }

    fun moveInQueue(from: Int, to: Int) = onMainThread {
        val c = controller() ?: return@onMainThread
        val count = c.mediaItemCount
        if (from !in 0 until count || to !in 0 until count || from == to) return@onMainThread
        registry.moveInQueue(from, to)
        c.moveMediaItem(from, to)
        AuraLog.d(AuraTag.QUEUE, "move from=$from to=$to of $count")
    }

    fun clearUpcoming() = onMainThread {
        val c = controller() ?: return@onMainThread
        val current = c.currentMediaItemIndex
        val count = c.mediaItemCount
        if (current < 0 || current + 1 >= count) {
            AuraLog.d(AuraTag.QUEUE, "clearUpcoming: nothing after index $current")
            return@onMainThread
        }
        registry.keepUpTo(current + 1)
        c.removeMediaItems(current + 1, count)
        AuraLog.d(
            AuraTag.QUEUE,
            "clearUpcoming: removed ${count - (current + 1)}, kept ${current + 1}"
        )
    }

    fun applySmartOrder() = onMainThread {
        val c = controller() ?: return@onMainThread
        val serverUrl = sessionProvider()?.serverUrl ?: return@onMainThread
        val cur = c.currentMediaItemIndex
        val count = c.mediaItemCount
        if (cur < 0 || cur + 1 >= count) {
            AuraLog.d(AuraTag.SMART, "reordered=0 kept=none (nothing upcoming)")
            return@onMainThread
        }
        val liveIds = (0 until count).map { c.getMediaItemAt(it).mediaId }
        registry.syncEntryIds(liveIds)
        val upcoming = (cur + 1 until count).mapNotNull { i -> registry.get(liveIds[i]) }
        if (upcoming.size < 2) {
            AuraLog.d(AuraTag.SMART, "reordered=0 kept=${c.currentMediaItem?.mediaId}")
            return@onMainThread
        }
        if (registry.normalOrderIds == null) registry.normalOrderIds = upcoming.map { it.id }
        val reordered = QueueRegistry.smartOrder(upcoming)
        val planned = registry.planTailReorder(cur + 1, reordered.map { it.id })
        c.removeMediaItems(cur + 1, count)
        registry.applyPlannedSlots(planned)
        c.addMediaItems(reordered.map { toMediaItem(it, serverUrl) })
        smartShuffle.value = true
        AuraLog.d(
            AuraTag.SMART,
            "reordered=${reordered.size} kept=${c.currentMediaItem?.mediaId}"
        )
    }

    fun restoreNormalOrder() = onMainThread {
        val c = controller() ?: return@onMainThread
        val serverUrl = sessionProvider()?.serverUrl ?: return@onMainThread
        val saved = registry.normalOrderIds ?: return@onMainThread
        val cur = c.currentMediaItemIndex
        if (cur < 0 || cur + 1 >= c.mediaItemCount) {
            smartShuffle.value = false
            registry.normalOrderIds = null
            return@onMainThread
        }
        val count = c.mediaItemCount
        val liveIds = (0 until count).map { c.getMediaItemAt(it).mediaId }
        registry.syncEntryIds(liveIds)
        val live = liveIds.subList(cur + 1, count)
        // Keep the saved order, but only for entries still queued; anything
        // appended since (autoplay) keeps its place at the end.
        val target = restoredUpcomingOrder(saved, live)
        val items = target.mapNotNull { registry.get(it) }
        val planned = registry.planTailReorder(cur + 1, items.map { it.id })
        c.removeMediaItems(cur + 1, count)
        registry.applyPlannedSlots(planned)
        c.addMediaItems(items.map { toMediaItem(it, serverUrl) })
        registry.normalOrderIds = null
        smartShuffle.value = false
        AuraLog.d(AuraTag.SMART, "restored=${items.size} kept=${c.currentMediaItem?.mediaId}")
    }
}
