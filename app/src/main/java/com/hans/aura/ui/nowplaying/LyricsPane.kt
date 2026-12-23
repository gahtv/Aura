package com.hans.aura.ui.nowplaying

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import com.hans.aura.AuraApp
import com.hans.aura.BuildConfig
import com.hans.aura.R
import com.hans.aura.data.LyricVoice
import com.hans.aura.data.Prefs
import com.hans.aura.data.lyricBreaks
import com.hans.aura.model.Track
import com.hans.aura.ui.common.AuraLoadingIndicator
import com.hans.aura.ui.common.Dpad
import com.hans.aura.ui.common.Edge
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.FocusMaterializer
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.LocalFocusScope
import com.hans.aura.ui.common.RegionId
import com.hans.aura.ui.common.TargetKey
import com.hans.aura.ui.common.coordinatedFocusTarget
import com.hans.aura.ui.common.focusTraceItem
import com.hans.aura.ui.common.focusTraceRegion
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.player.rememberPlaybackPosition
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.TextPrimary
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.roundToInt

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

/** The point a line grows from, so its aligned edge stays put. */
internal fun lyricScaleOrigin(alignment: TextAlign, direction: LayoutDirection): TransformOrigin {
    val start = if (direction == LayoutDirection.Rtl) 1f else 0f
    return TransformOrigin(
        when (alignment) {
            TextAlign.Start -> start
            TextAlign.End -> 1f - start
            else -> 0.5f
        },
        0.5f
    )
}

/**
 * Eases a row in view to the start of the content; one out of view takes the list's own long jump.
 * Each step starts from where the row is now: a seek out of a break closes the dots above it on the way.
 */
private suspend fun LazyListState.glideToItem(index: Int) {
    fun offset() = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.offset
    val from = offset() ?: return animateScrollToItem(index)
    if (from == 0) return
    scroll {
        animate(1f, 0f, animationSpec = AuraMotion.lyricScroll()) { left, _ ->
            offset()?.let { scrollBy((it - (from * left).roundToInt()).toFloat()) }
        }
    }
}

/**
 * Where a focused synced line goes. The TV default pulls it to a pivot of its own, away from the anchor:
 * here browsing brings it to the anchor, and while the list follows playback focus moves nothing.
 */
@OptIn(ExperimentalFoundationApi::class)
private class LyricAnchorSpec(private val anchorPx: Int, private val browsing: () -> Boolean) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        if (browsing()) offset - anchorPx else 0f
}

/** Fades a lyric text. One drawn in [layers] (karaoke fill over its base) needs a buffer to fade as a whole. */
internal fun Modifier.lyricAlpha(alpha: State<Float>, layers: Boolean): Modifier = graphicsLayer {
    this.alpha = alpha.value
    compositingStrategy = if (layers) CompositingStrategy.Auto else CompositingStrategy.ModulateAlpha
}

/** Lines dissolve at the top and bottom edges, on a side only while there is more to scroll to. */
@Composable
private fun Modifier.lyricEdgeFade(state: LazyListState): Modifier {
    val top = animateFloatAsState(if (state.canScrollBackward) 0f else 1f, label = "lyricTopEdge")
    val bottom = animateFloatAsState(if (state.canScrollForward) 0f else 1f, label = "lyricBottomEdge")
    return graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            drawRect(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = top.value),
                    AuraMotion.lyricEdgeFade to Color.Black,
                    1f - AuraMotion.lyricEdgeFade to Color.Black,
                    1f to Color.Black.copy(alpha = bottom.value)
                ),
                blendMode = BlendMode.DstIn
            )
        }
}

/**
 * Line-synced lyrics, top-anchored: the current line sits near the top with
 * the three previous lines above it, and auto-follows playback. The album
 * art/title chip is drawn by the parent OVER this pane. Browse focus pauses
 * auto-follow. OK seeks to a synced line; the timing buttons adjust the offset.
 *
 * When the server has no lyrics the pane shows the track's metadata plus a
 * real message instead of blank space; with Settings > "Look up lyrics online"
 * on, LRCLIB is asked first and the result fed through the same LRC parser.
 *
 * In [ambient] mode (the Now Playing HUD hidden) all of those states collapse
 * to nothing: the pane only ever draws actual lyric lines.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LyricsPane(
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
    onAvailability: ((Boolean) -> Unit)? = null,
    headerReturn: FocusId? = null,
    enterOnCurrentLine: Boolean = false,
    onEntryDispatched: () -> Unit = {},
    onTargets: ((FocusId?, FocusId?) -> Unit)? = null,
    // Whether those lyrics are timed; reported together with onAvailability.
    onSynced: ((Boolean) -> Unit)? = null,
    // Plain-text lyrics count as unavailable for a host that only follows along.
    syncedOnly: Boolean = false,
    // Off for a host that already fades the edges of what it shows.
    softEdges: Boolean = true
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
        onAvailability?.invoke(loaded.isNotEmpty() && (!syncedOnly || loaded.first().isSynced))
        onSynced?.invoke(loaded.isNotEmpty() && loaded.first().isSynced)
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
    val anchorHeight = (3 * AuraSizes.lyricLinePitch.value).dp
    val anchorOffsetPx = with(LocalDensity.current) { anchorHeight.roundToPx() }
    // Plain-text lyrics have no clock to follow or offset to nudge: they read as a static page.
    val synced = lines?.firstOrNull()?.isSynced == true
    // Synced lists carry the anchor as top content padding. The followed row is then the row the
    // list itself holds on to, so a row resizing above it (the break dots) cannot push it away.
    val anchorScrollOffset = if (synced) 0 else -anchorOffsetPx
    // Showing the credits lifts the last line as far as it can go without entering the top fade.
    fun creditsScrollOffset(): Int {
        if (!synced) return 0
        val fade = if (softEdges) listState.layoutInfo.viewportSize.height * AuraMotion.lyricEdgeFade else 0f
        return (anchorOffsetPx - ceil(fade).toInt()).coerceAtLeast(0)
    }
    val runtime = if (!ambient) LocalFocusRuntime.current else null
    val focusScope = if (runtime != null) LocalFocusScope.current else null
    val coordinated = runtime != null && focusScope != null && !lines.isNullOrEmpty()
    val region = RegionId("lyrics")
    val timingRegion = RegionId("lyric_timing")
    var browseInput by remember(trackId) { mutableStateOf(0) }
    val defaultBringIntoView = LocalBringIntoViewSpec.current
    val bringIntoView = remember(trackId, synced, anchorOffsetPx, defaultBringIntoView) {
        if (synced) LyricAnchorSpec(anchorOffsetPx) { browseInput != 0 } else defaultBringIntoView
    }
    var focusedLine by remember(trackId) { mutableStateOf<Int?>(null) }
    fun lineId(index: Int) = FocusId(checkNotNull(focusScope), region, TargetKey("$trackId:$index"))
    fun timingId(increase: Boolean) =
        FocusId(checkNotNull(focusScope), timingRegion, TargetKey(if (increase) "increase" else "decrease"))
    fun browseEntry() = Edge.Move(lineId(currentLineIndex.coerceIn(0, lines.orEmpty().lastIndex.coerceAtLeast(0))))
    fun listIndex(line: Int) = rows.indexOfFirst { it is LyricRow.Line && it.index == line } + 1
    fun toHeader() = headerReturn?.let { Edge.Move(it) } ?: Edge.Stay
    SideEffect {
        onTargets?.invoke(
            if (coordinated) browseEntry().to else null,
            if (coordinated && synced) timingId(false) else null
        )
    }

    LaunchedEffect(trackId, browseInput) {
        if (browseInput != 0) {
            delay(4000)
            browseInput = 0
        }
    }

    if (coordinated) {
        FocusMaterializer(checkNotNull(runtime), checkNotNull(focusScope), region) { key ->
            val line = key.value.takeIf { it.substringBeforeLast(':') == trackId }
                ?.substringAfterLast(':')?.toIntOrNull() ?: return@FocusMaterializer
            val index = if (browseInput == 0 && line == activeBreak?.afterLine) {
                followRow + 1
            } else listIndex(line)
            if (index > 0) listState.scrollToItem(index = index, scrollOffset = anchorScrollOffset)
        }
    }

    LaunchedEffect(lines, enterOnCurrentLine, coordinated) {
        val loaded = lines ?: return@LaunchedEffect
        if (!enterOnCurrentLine) return@LaunchedEffect
        if (coordinated && runtime.actualTarget() == headerReturn) {
            val position = playback.value
            val line = currentLineIndex.coerceIn(0, loaded.lastIndex)
            listState.scrollToItem(listIndex(line), anchorScrollOffset)
            if (runtime.actualTarget() == headerReturn) {
                if (BuildConfig.DEBUG) android.util.Log.d(
                    "AuraFocus", "lyrics_entry position_ms=$position line=${line + 1} start_ms=${loaded[line].startMs}"
                )
                runtime.enter(lineId(line))
            }
        }
        onEntryDispatched()
    }

    val browsing = browseInput != 0
    LaunchedEffect(lines, followRow, currentLineIndex, lyrics.followPaused, browsing, enterOnCurrentLine) {
        if (!synced || lyrics.followPaused || browsing || enterOnCurrentLine) return@LaunchedEffect
        val focused = runtime?.actualTarget()
        if (coordinated && focused != null && focused.scope == focusScope && focused.region == region) {
            val activeLine = (activeBreak?.afterLine ?: currentLineIndex).coerceAtLeast(0)
            val target = lineId(activeLine)
            if (focused != target) {
                val visible = listState.layoutInfo.visibleItemsInfo.any { it.index == listIndex(activeLine) }
                runtime.enter(target)
                if (!visible) return@LaunchedEffect // The handoff materializer positions the line.
            }
        }
        // Before the first synced line's timestamp (currentLineIndex == -1)
        // anchor the FIRST line, or the intro dots, instead.
        listState.glideToItem(index = followRow + 1) // +1: head spacer item
        // Second snap: the first pass positions with ESTIMATED offsets for
        // unmeasured items, so the current line can land a line or two low.
        // A second call re-anchors with the now-measured sizes.
        listState.scrollToItem(index = followRow + 1)
    }

    Box(
        Modifier
            .fillMaxSize()
            .focusTraceRegion(if (ambient) "ambient_lyrics" else "lyrics")
            .onPreviewKeyEvent { event ->
                onUserInteraction()
                // Standalone hosts without a coordinator keep the legacy controls.
                if (!coordinated && event.type == KeyEventType.KeyDown) {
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
        val credits = loadedLines?.firstOrNull()?.credits?.takeIf {
            it.writers.isNotEmpty() || it.transcribers.isNotEmpty()
        }
        val multipleVoices = loadedLines.orEmpty().mapNotNull { it.voice?.id }.distinct().size >= 2
        when {
            item == null -> if (!ambient) {
                NoTrackLyricsState()
            }
            loadedLines == null -> if (!ambient) {
                Box(Modifier.fillMaxSize(), Alignment.Center) {
                    AuraLoadingIndicator(stringResource(R.string.lyrics_loading))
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
            else -> CompositionLocalProvider(LocalBringIntoViewSpec provides bringIntoView) { LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (coordinated && synced) Modifier.padding(top = AuraSizes.minTarget + AuraSpacing.sm) else Modifier)
                    // Ambient is a view-only display: any key wakes the HUD at
                    // the screen root before it can reach this pane, and a
                    // non-focusable list keeps a fade-out window from trapping
                    // focus on a node that is about to disappear.
                    .focusable(enabled = !ambient && !coordinated)
                    .then(if (softEdges) Modifier.lyricEdgeFade(listState) else Modifier),
                contentPadding = PaddingValues(top = if (synced) anchorHeight else 0.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Small head spacer so the first line of a plain page never glues to the top
                // edge; synced lyrics start at the anchor already.
                item { Spacer(Modifier.height(if (synced) 0.dp else AuraSpacing.screenHorizontal)) }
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
                            modifier = Modifier.testTag("lyric_break").then(
                                if (multipleVoices) Modifier.padding(horizontal = AuraSpacing.screenHorizontal) else Modifier
                            )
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
                    // Every synced line is laid out at the lit size and only drawn smaller at
                    // rest, so lighting one up never moves the others.
                    val scale = animateFloatAsState(
                        if (isCurrent || !synced) 1f else AuraMotion.lyricRestScale,
                        AuraMotion.lyricHighlight(), label = "lyricScale"
                    )
                    val isLit = isActive || i == pendingLine || browsing || !synced
                    val lineAlpha = animateFloatAsState(
                        if (isLit) 1f else AuraMotion.lyricRestAlpha,
                        AuraMotion.lyricHighlight(), label = "lyricAlpha"
                    )
                    val lineColor by animateColorAsState(
                        if (isActive) lineHighlight else TextPrimary, AuraMotion.lyricHighlight(), label = "lyricColor"
                    )
                    val scaleOrigin = lyricScaleOrigin(alignment, LocalLayoutDirection.current)
                    val leadModifier = Modifier.lyricAlpha(lineAlpha, layers = timed != null).graphicsLayer {
                        scaleX = scale.value
                        scaleY = scale.value
                        transformOrigin = scaleOrigin
                    }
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
                            .then(if (coordinated) {
                                Modifier.coordinatedFocusTarget(
                                    checkNotNull(runtime), lineId(i), ownsMovement = true,
                                    runAction = { scope.launch { listState.animateScrollToItem(listIndex(i), creditsScrollOffset()) } }
                                ) {
                                    if (synced && (it == Dpad.Up || it == Dpad.Down)) ++browseInput
                                    when {
                                        it == Dpad.Down && i < loadedLines.lastIndex -> Edge.Move(lineId(i + 1))
                                        it == Dpad.Down && credits != null -> Edge.Run("show_credits")
                                        it == Dpad.Up && i > 0 -> Edge.Move(lineId(i - 1))
                                        it == Dpad.Up -> if (synced) Edge.Move(timingId(false)) else toHeader()
                                        else -> Edge.Stay
                                    }
                                }.onFocusChanged {
                                    if (it.isFocused) {
                                        focusedLine = i
                                        onUserInteraction()
                                    } else if (focusedLine == i) focusedLine = null
                                }
                            } else Modifier)
                            .then(if (focusedLine == i) Modifier.border(AuraSizes.focusBorder, AuraColors.CursorRing)
                                else Modifier)
                            .then(if (line.isSynced) Modifier.clickable(enabled = !ambient) {
                                    val target = (line.startMs - lyrics.offset.value - globalOffsetMs).coerceAtLeast(0L)
                                    if (BuildConfig.DEBUG) android.util.Log.d(
                                        "AuraFocus", "lyrics_seek before_ms=${playback.value} target_ms=$target line=${i + 1}"
                                    )
                                    player.seekTo(target)
                                    lyrics.followPaused = false
                                    onUserInteraction()
                                } else Modifier.focusable(enabled = coordinated))
                            .padding(vertical = AuraSpacing.lyricLineVertical)
                            .then(if (multipleVoices) Modifier.padding(horizontal = AuraSpacing.screenHorizontal) else Modifier)
                    ) {
                        if (timed != null) {
                            KaraokeLine(timed, effectivePosition,
                                loadedLines.getOrNull(i + 1)?.startMs, alignment, secondaryVoice = secondaryVoice,
                                lineHeight = AuraTypography.headlineLineHeight, modifier = leadModifier)
                        } else {
                            androidx.tv.material3.Text(
                                AnnotatedString(line.text.ifBlank { "\u00A0" }),
                                color = lineColor,
                                fontSize = if (synced) AuraTypography.headline else AuraTypography.title,
                                fontWeight = if (synced) FontWeight.SemiBold else FontWeight.Normal,
                                lineHeight = if (synced) AuraTypography.headlineLineHeight else TextUnit.Unspecified,
                                textAlign = alignment,
                                modifier = leadModifier.fillMaxWidth()
                            )
                        }
                        val adlib = line.adlib
                        if (adlib != null && adlib.text.isNotBlank()) {
                            AdlibText(adlib, effectivePosition, subLeadIsCurrent, isOverlapping, isLit, alignment, secondaryVoice)
                        }
                        val romanization = line.romanization
                        if (romanization != null && romanization.text.isNotBlank()) {
                            AdlibText(romanization, effectivePosition, subLeadIsCurrent, isOverlapping, isLit, alignment, secondaryVoice)
                        }
                        val translation = line.translation
                        if (translation != null && translation.text.isNotBlank()) {
                            AdlibText(translation, effectivePosition, subLeadIsCurrent, isOverlapping, isLit, alignment, secondaryVoice)
                        }
                    }
                    // After the part's last line, so the current-line anchor stays on the text.
                    if (endsSongPart(loadedLines, i)) Spacer(Modifier.height(AuraSpacing.lyricPartGap))
                }
                if (credits != null) {
                    item { LyricCreditsFooter(credits) }
                }
                // Enough trailing scroll range for the final line to reach the anchor.
                item { Spacer(Modifier.height(AuraSizes.lyricsTailSpace)) }
            } }
        }

        if (coordinated && synced) {
            Row(
                Modifier.align(Alignment.TopEnd).padding(horizontal = AuraSpacing.npHorizontal),
                horizontalArrangement = Arrangement.spacedBy(AuraSpacing.sm)
            ) {
                listOf(false, true).forEach { increase ->
                    NpControlButton(
                        label = stringResource(if (increase) R.string.lyrics_timing_later else R.string.lyrics_timing_earlier),
                        onClick = { lyrics.nudge(trackId, if (increase) 500L else -500L) },
                        modifier = Modifier.coordinatedFocusTarget(
                            checkNotNull(runtime), timingId(increase), ownsMovement = true
                        ) {
                            when (it) {
                                Dpad.Left -> if (increase) Edge.Move(timingId(false)) else Edge.Stay
                                Dpad.Right -> if (increase) Edge.Stay else Edge.Move(timingId(true))
                                Dpad.Down -> {
                                    ++browseInput
                                    browseEntry()
                                }
                                Dpad.Up -> toHeader()
                                else -> Edge.Stay
                            }
                        }
                    )
                }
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
