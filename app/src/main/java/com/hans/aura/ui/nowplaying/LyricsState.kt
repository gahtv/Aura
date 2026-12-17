package com.hans.aura.ui.nowplaying

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.tv.material3.MaterialTheme
import com.hans.aura.AuraApp
import com.hans.aura.data.LyricLine
import com.hans.aura.data.LyricsResult
import com.hans.aura.data.MusicSources
import com.hans.aura.data.Prefs
import com.hans.aura.data.TimedLyricLine
import com.hans.aura.data.toLyricLine
import com.hans.aura.data.toTimedLyricLine
import com.hans.aura.model.Track
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalResources
import com.hans.aura.R
import com.hans.aura.ui.common.textLocale

/**
 * Per-track lyrics state: what was loaded (line-synced and word-timed copies,
 * the web-fallback outcome), the fresh scroll state, and the offset/nudge/chip
 * bookkeeping. Created keyed on the track id, so every field resets together on
 * a track change — the same keying each field had when it lived inline in
 * [LyricsPane].
 */
internal class LyricsState(initialOffsetMs: Long) {
    var lines by mutableStateOf<List<LyricLine>?>(null)
    // Word-timed copy of the same lines, when the source can time words. Null
    // means "no karaoke" and the pane behaves exactly as it always has.
    var timedLines by mutableStateOf<List<TimedLyricLine>?>(null)
    // Whether the online fallback was consulted for THIS track, and whether it
    // produced anything — drives the hint under the empty state.
    var webChecked by mutableStateOf(false)
    var webFound by mutableStateOf(false)
    var instrumental by mutableStateOf(false)
    // Fresh scroll state per track: without keying on the item id, a track
    // change keeps the previous song's scroll offset until the new song's
    // first line fires a scroll, so the pane lingers at the old end position.
    val listState = LazyListState()
    var followPaused by mutableStateOf(false)
    val offset = mutableStateOf(initialOffsetMs)
    // The chip's offset is kept after it hides so the fade-out does not empty the pill.
    var offsetChip by mutableStateOf<Long?>(null)
    var chipVisible by mutableStateOf(false)
    var chipTick by mutableIntStateOf(0)

    /** D-pad LEFT/RIGHT nudge the per-track lyric offset by ±0.5 s (persisted in Prefs). */
    fun nudge(trackId: String, deltaMs: Long) {
        if (trackId.isBlank()) return
        val next = (Prefs.lyricsOffsetMs(trackId) + deltaMs)
            .coerceIn(-Prefs.LYRICS_OFFSET_MAX_MS, Prefs.LYRICS_OFFSET_MAX_MS)
        offset.value = next
        Prefs.setLyricsOffsetMs(trackId, next)
        offsetChip = next
        chipVisible = true
        chipTick++
        android.util.Log.i("AURA_LYRICS", "offset item=$trackId ms=$next")
    }

    /** Manual scrolling pauses the auto-follow; it resumes after 4s of inactivity. */
    fun pauseFollow(scope: CoroutineScope) {
        followPaused = true
        scope.launch {
            delay(4000)
            followPaused = false
        }
    }
}

@Composable
internal fun rememberLyricsState(app: AuraApp, item: Track?): LyricsState {
    // Each field was remembered with key item?.id; one holder remember with the
    // same key keeps that exact per-track reset.
    val state = remember(item?.id) { LyricsState(Prefs.lyricsOffsetMs(item?.id.orEmpty())) }

    // Keyed on the Atmos flag too: a stub track hydrates with isAtmos = true
    // after the initial load, and the spatial lyric offset must be re-fetched.
    LaunchedEffect(item?.id, item?.isAtmos) {
        val cur = item ?: return@LaunchedEffect
        state.lines = null
        state.timedLines = null
        state.webChecked = false
        state.webFound = false
        state.instrumental = false
        // Word-timed lyrics first: they carry the same lines plus per-word
        // timestamps, so the pane can highlight as the line is sung. A source
        // that has none (or fails to) answers null and nothing changes.
        val timed = try {
            MusicSources.current?.lyricsTimed(cur.id, cur.isAtmos)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            // Best-effort timed-lyrics fetch: fall back to LRC / server lyrics below.
            android.util.Log.w("AURA_LYRICS", "timed lyrics fetch failed for item=${cur.id}: ${e.message}")
            null
        }
        val sourceWeb = MusicSources.current?.cachedWebLyricsFound(cur.id)
        state.webChecked = sourceWeb != null
        state.webFound = sourceWeb == true
        if (!timed.isNullOrEmpty()) {
            state.timedLines = timed
            state.lines = timed.map { it.toLyricLine() }
            android.util.Log.i("AURA_LYRICS", "timed item=${cur.id} lines=${timed.size}")
            return@LaunchedEffect
        }
        val local = app.container.media.preferredLyrics(cur.id, cur.isAtmos)
        if (local.isNotEmpty()) {
            state.lines = local
            if (local.any { it.words.isNotEmpty() }) {
                state.timedLines = local.map { it.toTimedLyricLine() }
            }
            return@LaunchedEffect
        }
        if (!Prefs.lyricsWebFallback) {
            state.lines = emptyList()
            return@LaunchedEffect
        }
        // In-process cache inside Lrclib: re-entering the pane does not re-query.
        val result = app.container.session.lrclib.lookupResult(cur)
        val remote = result.lines
        state.instrumental = result == LyricsResult.Instrumental
        state.webChecked = true
        state.webFound = remote.isNotEmpty()
        state.lines = remote
        if (remote.any { it.words.isNotEmpty() }) {
            state.timedLines = remote.map { it.toTimedLyricLine() }
        }
    }

    // The feedback chip fades after a couple of seconds of no further presses.
    LaunchedEffect(state.chipTick) {
        if (!state.chipVisible) return@LaunchedEffect
        delay(2200)
        state.chipVisible = false
    }
    return state
}

/**
 * Offset feedback: bottom-right, over the empty space beside the bottom-left
 * now-playing chip. Never focusable — pure indicator.
 */
@Composable
private fun offsetLabel(offsetMs: Long): String {
    if (offsetMs == 0L) return stringResource(R.string.lyrics_offset_reset)
    val seconds = String.format(LocalResources.current.textLocale(), "%+.1f", offsetMs / 1000.0)
    return stringResource(R.string.lyrics_offset, seconds)
}

@Composable
internal fun LyricsOffsetChip(
    state: LyricsState,
    colors: androidx.tv.material3.ColorScheme,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = state.chipVisible,
        modifier = modifier,
        enter = fadeIn(),
        exit = fadeOut()
    ) {
        val shape = AuraShapes.control
        androidx.tv.material3.Text(
            text = state.offsetChip?.let { offsetLabel(it) }.orEmpty(),
            color = colors.onPrimary,
            fontSize = AuraTypography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .clip(shape)
                .background(colors.primary)
                .padding(horizontal = AuraSpacing.md, vertical = AuraSpacing.xs)
        )
    }
}
