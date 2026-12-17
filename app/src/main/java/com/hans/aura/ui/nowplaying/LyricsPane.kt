package com.hans.aura.ui.nowplaying

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import com.hans.aura.ui.common.focusTraceItem
import com.hans.aura.ui.common.focusTraceRegion
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import com.hans.aura.AuraApp
import com.hans.aura.data.LyricVoice
import com.hans.aura.data.Prefs
import com.hans.aura.data.lyricBreaks
import com.hans.aura.model.Track
import com.hans.aura.ui.common.AuraLoadingIndicator
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.player.rememberPlaybackPosition
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.TextPrimary
import kotlinx.coroutines.launch

internal fun lyricVoiceStyle(
    voice: LyricVoice?,
    multipleVoices: Boolean,
    colors: androidx.tv.material3.ColorScheme
): Pair<TextAlign, Color> {
    if (!multipleVoices) return TextAlign.Center to colors.primary
    return when (voice?.kind) {
        LyricVoice.Kind.PRIMARY -> TextAlign.Start to colors.primary
        LyricVoice.Kind.SECONDARY -> TextAlign.End to colors.tertiary
        else -> TextAlign.Center to colors.primary
    }
}

/**
 * Line-synced lyrics, top-anchored: the current line sits near the top with
 * the three previous lines above it, and auto-follows playback. The album
 * art/title chip is drawn by the parent OVER this pane. Manual D-pad scrolling
 * pauses the auto-follow; it resumes after 4s of inactivity, on a seek, or on
 * a track change. Any key press is surfaced to the parent so it can re-show
 * the hidden transport controls.
 *
 * D-pad LEFT/RIGHT nudge the per-track lyric offset by ±0.5 s while the pane
 * holds focus (persisted in Prefs under `lyrics_offset_<trackId>`), with a
 * short-lived "offset +0.5s" chip as feedback.
 *
 * When the server has no lyrics the pane shows the track's metadata plus a
 * real message instead of blank space; with Settings > "Look up lyrics online"
 * on, LRCLIB is asked first and the result fed through the same LRC parser.
 *
 * In [ambient] mode (the Now Playing HUD hidden) all of those states collapse
 * to nothing: the pane only ever draws actual lyric lines.
 */
@Composable
fun LyricsPane(
    app: AuraApp,
    player: PlayerConnection,
    onUserInteraction: () -> Unit = {},
    // Ambient variant (right-hand pane while the Now Playing HUD is hidden):
    // renders nothing at all until real lyrics exist — no loading spinner, no
    // empty-state card — so lyric-less tracks keep that side of the screen
    // clear instead of duplicating the info under the cover.
    ambient: Boolean = false,
    // Companion signal for the ambient pane: whether the current track's lyrics
    // resolved to anything. Never called while loading — the host keeps its
    // previous layout until it knows for sure.
    onAvailability: ((Boolean) -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    val item by player.current.collectAsState()
    val playback = rememberPlaybackPosition(player)
    val trackId = item?.id.orEmpty()

    val lyrics = rememberLyricsState(app, item)
    val lines = lyrics.lines
    val timedLines = lyrics.timedLines
    val listState = lyrics.listState
    val scope = rememberCoroutineScope()

    // Tell the ambient host whether this track really has lyrics. Loading
    // (lines == null) stays silent so the layout does not flip back and forth
    // while a fetch is in flight.
    LaunchedEffect(lines) {
        val loaded = lines ?: return@LaunchedEffect
        onAvailability?.invoke(loaded.isNotEmpty())
    }

    // +offset = the highlighted line is one step EARLIER than the audio clock.
    val globalOffsetMs = remember { Prefs.lyricsGlobalOffsetMs }
    val effectivePosition: () -> Long = remember(playback, lyrics.offset, globalOffsetMs) {
        { LyricsTiming.highlightPosition(playback.value, lyrics.offset.value + globalOffsetMs) }
    }
    val breaks = remember(lines) { lyricBreaks(lines.orEmpty()) }
    val cursor by rememberLyricCursor(lines, breaks, effectivePosition)
    val (currentLineIndex, activeBreak, overlappingLines, pendingLine) = cursor
    val rows = remember(lines, breaks) { lyricRows(lines.orEmpty().size, breaks) }
    // The list starts moving before the line is due, so it is in place when it lights up.
    // Paused, nothing is coming: a seek to a line must leave that line at the anchor.
    val playing = rememberUpdatedState(player.isPlaying.collectAsState().value)
    val scrollPosition: () -> Long = remember(effectivePosition) {
        { LyricsTiming.scrollPosition(effectivePosition(), playing.value) }
    }
    val scrollCursor by rememberLyricCursor(lines, breaks, scrollPosition)
    val followRow = followRow(rows, scrollCursor)
    // Anchor about three standard line heights from the top; wrapped lyrics
    // and adlibs can take up more of the space above the current line.
    val anchorOffsetPx = with(LocalDensity.current) { (3 * AuraSizes.lyricLinePitch.value).dp.roundToPx() }
    // Plain-text lyrics have no clock to follow or offset to nudge: they read as a static page.
    val synced = lines?.firstOrNull()?.isSynced == true

    LaunchedEffect(lines, followRow, lyrics.followPaused) {
        if (!synced || lyrics.followPaused) return@LaunchedEffect
        // Before the first synced line's timestamp (currentLineIndex == -1)
        // anchor the FIRST line, or the intro dots, instead.
        listState.animateScrollToItem(
            index = followRow + 1, // +1: head spacer item
            scrollOffset = -anchorOffsetPx
        )
        // Second snap: the first pass positions with ESTIMATED offsets for
        // unmeasured items, so the current line can land a line or two low.
        // A second call re-anchors with the now-measured sizes.
        listState.scrollToItem(index = followRow + 1, scrollOffset = -anchorOffsetPx)
    }

    Box(
        Modifier
            .fillMaxSize()
            .focusTraceRegion(if (ambient) "ambient_lyrics" else "lyrics")
            .onPreviewKeyEvent { event ->
                onUserInteraction()
                // DOWN/UP scroll (and pause auto-follow) and LEFT/RIGHT nudge
                // the offset, no matter which child inside the pane holds
                // focus. KeyDown only — the matching KeyUp must not step twice.
                if (event.type == KeyEventType.KeyDown) {
                    when (event.key) {
                        Key.DirectionDown -> {
                            lyrics.pauseFollow(scope)
                            scope.launch { listState.scrollBy(160f) }
                            true
                        }
                        Key.DirectionUp -> {
                            lyrics.pauseFollow(scope)
                            scope.launch { listState.scrollBy(-160f) }
                            true
                        }
                        // Only when there is something to sync: with no synced
                        // lyrics LEFT/RIGHT must stay ordinary focus movement.
                        Key.DirectionLeft -> if (!synced) false else {
                            lyrics.nudge(trackId, -500L)
                            true
                        }
                        Key.DirectionRight -> if (!synced) false else {
                            lyrics.nudge(trackId, 500L)
                            true
                        }
                        else -> false
                    }
                } else false
            }
    ) {
        val loadedLines = lines
        val multipleVoices = loadedLines.orEmpty().mapNotNull { it.voice?.id }.distinct().size >= 2
        when {
            item == null -> if (!ambient) {
                NoTrackLyricsState()
            }
            loadedLines == null -> if (!ambient) {
                Box(Modifier.fillMaxSize(), Alignment.Center) {
                    AuraLoadingIndicator("Loading lyrics")
                }
            }
            loadedLines.isEmpty() -> if (!ambient) {
                NoLyricsState(
                    item = item,
                    webChecked = lyrics.webChecked,
                    webFound = lyrics.webFound,
                    webEnabled = Prefs.lyricsWebFallback,
                    instrumental = lyrics.instrumental
                )
            }
            else -> LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    // Ambient is a view-only display: any key wakes the HUD at
                    // the screen root before it can reach this pane, and a
                    // non-focusable list keeps a fade-out window from trapping
                    // focus on a node that is about to disappear.
                    .focusable(enabled = !ambient),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Small head spacer so the first line never glues to the top
                // edge; the anchor then shows the previous lines above current.
                item { Spacer(Modifier.height(AuraSpacing.screenHorizontal)) }
                items(
                    count = rows.size,
                    key = { r ->
                        when (val row = rows[r]) {
                            is LyricRow.Line -> "line_${row.index}"
                            is LyricRow.Break -> "break_${row.gap.afterLine}"
                        }
                    }
                ) { r ->
                    val row = rows[r]
                    if (row is LyricRow.Break) {
                        val next = loadedLines.getOrNull(row.gap.afterLine + 1)
                        val (alignment, _) = lyricVoiceStyle(next?.voice, multipleVoices, colors)
                        LyricBreakDots(
                            visible = row.gap == activeBreak,
                            progress = { row.gap.progress(effectivePosition()) },
                            alignment = when (alignment) {
                                TextAlign.Start -> Alignment.Start
                                TextAlign.End -> Alignment.End
                                else -> Alignment.CenterHorizontally
                            },
                            modifier = if (multipleVoices) Modifier.padding(horizontal = AuraSpacing.screenHorizontal) else Modifier
                        )
                        return@items
                    }
                    val i = (row as LyricRow.Line).index
                    val line = loadedLines[i]
                    val (alignment, lineHighlight) = lyricVoiceStyle(line.voice, multipleVoices, colors)
                    val secondaryVoice = multipleVoices && line.voice?.kind == LyricVoice.Kind.SECONDARY
                    // The line that just ended rests with the others through a break.
                    val isCurrent = i == currentLineIndex && activeBreak == null && pendingLine == null
                    // A sub-line cued before its lead (after a break or the intro) runs on as if its lead were current.
                    val subLeadIsCurrent = isCurrent || i == pendingLine
                    // An earlier line that is still being sung (its own end time
                    // has not passed) keeps its highlight at the resting size,
                    // while the current line alone stays the followed anchor.
                    val isOverlapping = !isCurrent && i in overlappingLines && activeBreak == null
                    val isActive = isCurrent || isOverlapping
                    // Line-only timestamps do not carry karaoke word timing.
                    val timed = timedLines?.getOrNull(i)?.takeIf { isActive && it.words.isNotEmpty() }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            // Only the followed line gets the voice band, so the
                            // anchor stays visually dominant over overlaps.
                            .then(if (multipleVoices && isCurrent) {
                                Modifier.background(colors.secondaryContainer)
                            } else Modifier)
                            // Ambient is view-only: a line must not be a
                            // focus/click target there, or a wake fade leaves a
                            // trap on a node that is about to decompose.
                            .focusTraceItem("lyric_line")
                            .clickable(enabled = line.isSynced && !ambient) {
                                player.seekTo(line.startMs)
                                lyrics.followPaused = false
                                onUserInteraction()
                            }
                            .padding(vertical = AuraSpacing.lyricLineVertical)
                            .then(if (multipleVoices) Modifier.padding(horizontal = AuraSpacing.screenHorizontal) else Modifier)
                    ) {
                        if (timed != null) {
                            KaraokeLine(timed, effectivePosition,
                                loadedLines.getOrNull(i + 1)?.startMs, alignment, secondaryVoice = secondaryVoice,
                                fontSize = if (isCurrent) AuraTypography.headline else AuraTypography.title,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal)
                        } else {
                            androidx.tv.material3.Text(
                                AnnotatedString(line.text.ifBlank { "\u00A0" }),
                                color = if (isActive) lineHighlight else TextPrimary,
                                fontSize = if (isCurrent) AuraTypography.headline else AuraTypography.title,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                textAlign = alignment,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        val adlib = line.adlib
                        if (adlib != null && adlib.text.isNotBlank()) {
                            AdlibText(adlib, effectivePosition, subLeadIsCurrent, isOverlapping, alignment, secondaryVoice)
                        }
                        val romanization = line.romanization
                        if (romanization != null && romanization.text.isNotBlank()) {
                            AdlibText(romanization, effectivePosition, subLeadIsCurrent, isOverlapping, alignment, secondaryVoice)
                        }
                        val translation = line.translation
                        if (translation != null && translation.text.isNotBlank()) {
                            AdlibText(translation, effectivePosition, subLeadIsCurrent, isOverlapping, alignment, secondaryVoice)
                        }
                    }
                    // After the part's last line, so the current-line anchor stays on the text.
                    if (endsSongPart(loadedLines, i)) Spacer(Modifier.height(AuraSpacing.lyricPartGap))
                }
                val credits = loadedLines.first().credits
                if (credits.writers.isNotEmpty() || credits.transcribers.isNotEmpty()) {
                    item { LyricCreditsFooter(credits) }
                }
                // Enough trailing scroll range for the final line to reach the anchor.
                item { Spacer(Modifier.height(AuraSizes.lyricsTailSpace)) }
            }
        }

        // Offset feedback: bottom-right, over the empty space beside the
        // bottom-left now-playing chip. Never focusable — pure indicator.
        LyricsOffsetChip(
            state = lyrics,
            colors = colors,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = AuraSpacing.npHorizontal, bottom = AuraSpacing.xxl)
        )
    }
}
