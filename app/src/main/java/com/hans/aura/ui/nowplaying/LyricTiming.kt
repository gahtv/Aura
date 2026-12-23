package com.hans.aura.ui.nowplaying

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.tv.material3.MaterialTheme
import com.hans.aura.data.KaraokeFill
import com.hans.aura.data.LyricAdlib
import com.hans.aura.data.LyricBreak
import com.hans.aura.data.LyricLine
import com.hans.aura.data.TimedLyricLine
import com.hans.aura.data.effectiveEndMs
import com.hans.aura.data.firstCueMs
import com.hans.aura.data.karaokeFills
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary

internal sealed interface LyricRow {
    data class Line(val index: Int) : LyricRow
    data class Break(val gap: LyricBreak) : LyricRow
}

internal data class LyricCursor(
    val lineIndex: Int,
    val activeBreak: LyricBreak?,
    // Earlier lines (any of them, not just the previous one) whose sung window
    // still covers the playback position; they stay word-by-word highlighted.
    val overlappingLines: Set<Int> = emptySet(),
    // The next line, once a sub-line cued before its lead ends the intro or a break: it is
    // followed without highlighting either the ended lead or the not-yet-started one.
    val pendingLine: Int? = null
)

@Composable
internal fun rememberLyricCursor(
    lines: List<LyricLine>?,
    breaks: List<LyricBreak>,
    effectivePosition: () -> Long
): State<LyricCursor> = remember(lines, breaks, effectivePosition) {
    val overlapEnds = lineOverlapEnds(lines)
    derivedStateOf(structuralEqualityPolicy()) {
        val position = effectivePosition()
        val activeBreak = breaks.firstOrNull { position in it }
        val lineIndex = computeCurrentLine(lines, position)
        // A break owns the clock: nothing else highlights while the dots run.
        val overlapping = if (activeBreak == null) computeOverlappingLines(lines, position, lineIndex, overlapEnds) else emptySet()
        val next = lineIndex + 1
        val pending = next.takeIf {
            activeBreak == null && lines != null && next <= lines.lastIndex && lines[0].isSynced &&
                position >= lines[next].firstCueMs() &&
                (lineIndex == -1 || breaks.any { it.afterLine == lineIndex })
        }
        LyricCursor(lineIndex, activeBreak, overlapping, pending)
    }
}

/** When the lyrics react to the audio clock. */
internal object LyricsTiming {
    /**
     * A line lights up this much before its stamp. Drawing the next frame and fading
     * the colour in take about this long, so the change lands on the sung word.
     */
    const val HIGHLIGHT_LEAD_MS = 150L

    /** The list starts scrolling this much before a line lights up, so it arrives as the line does. */
    const val SCROLL_LEAD_MS = AuraMotion.lyricScrollMs.toLong()

    /** The clock the highlight follows: playback, the timing corrections and the lead. */
    fun highlightPosition(playbackMs: Long, offsetMs: Long): Long =
        (playbackMs + offsetMs + HIGHLIGHT_LEAD_MS).coerceAtLeast(0L)

    /** The clock the scroll follows: ahead of the highlight only while the music moves. */
    fun scrollPosition(highlightMs: Long, playing: Boolean): Long =
        if (playing) highlightMs + SCROLL_LEAD_MS else highlightMs
}

/** The row the list keeps at its anchor. During a break the dots take the current line's slot. */
internal fun followRow(rows: List<LyricRow>, cursor: LyricCursor): Int =
    cursor.activeBreak?.let { rows.indexOf(LyricRow.Break(it)) }
        ?: cursor.pendingLine?.let { rows.indexOf(LyricRow.Line(it)) }
        ?: rows.indexOf(LyricRow.Line(cursor.lineIndex.coerceAtLeast(0)))

/** Lines in order, each break slotted in right after the line it follows. */
internal fun lyricRows(lineCount: Int, breaks: List<LyricBreak>): List<LyricRow> {
    val after = breaks.associateBy { it.afterLine }
    return buildList {
        after[-1]?.let { add(LyricRow.Break(it)) }
        for (i in 0 until lineCount) {
            add(LyricRow.Line(i))
            after[i]?.let { add(LyricRow.Break(it)) }
        }
    }
}

internal fun endsSongPart(lines: List<LyricLine>, index: Int): Boolean =
    index < lines.lastIndex && lines[index].part != lines[index + 1].part

fun computeCurrentLine(lines: List<LyricLine>?, positionMs: Long): Int {
    if (lines.isNullOrEmpty()) return -1
    if (!lines[0].isSynced) return -1
    var idx = -1
    for (i in lines.indices) {
        if (positionMs >= lines[i].startMs) idx = i else break
    }
    return idx
}

/** Per-line [effectiveEndMs], or [Long.MIN_VALUE] when open-ended; computed once per lyrics load. */
internal fun lineOverlapEnds(lines: List<LyricLine>?): LongArray =
    LongArray(lines?.size ?: 0) { lines!![it].effectiveEndMs() ?: Long.MIN_VALUE }

/**
 * Earlier lines that are STILL being sung at [positionMs]: anything before the
 * current line whose explicit end (line end or latest word end) has not passed.
 * Scans every earlier index, so two, three or more previous lines can overlap
 * at once, on or off screen; open-ended lines are treated as finished when the
 * next line starts. Returns the shared empty set when nothing overlaps, so the
 * common no-overlap playback path allocates nothing.
 */
internal fun computeOverlappingLines(
    lines: List<LyricLine>?,
    positionMs: Long,
    currentLineIndex: Int = computeCurrentLine(lines, positionMs),
    ends: LongArray = lineOverlapEnds(lines)
): Set<Int> {
    if (lines.isNullOrEmpty() || !lines[0].isSynced || currentLineIndex <= 0) return emptySet()
    var overlapping: MutableSet<Int>? = null
    for (i in 0 until minOf(currentLineIndex, ends.size)) {
        if (positionMs >= lines[i].startMs && positionMs < ends[i]) {
            if (overlapping == null) overlapping = mutableSetOf()
            overlapping.add(i)
        }
    }
    return overlapping ?: emptySet()
}

/**
 * Three dots holding the current-line slot through an instrumental break.
 * They light up one by one as the break runs out and breathe while they wait;
 * the row collapses to nothing when no break is active.
 */
@Composable
internal fun LyricBreakDots(
    visible: Boolean,
    progress: () -> Float,
    alignment: Alignment.Horizontal,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier.fillMaxWidth(),
        enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
        exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut()
    ) {
        val breath by rememberInfiniteTransition(label = "breakBreath").animateFloat(
            initialValue = 1f,
            targetValue = AuraMotion.lyricBreakBreathScale,
            animationSpec = infiniteRepeatable(
                tween(AuraMotion.lyricBreakBreathMs, easing = FastOutSlowInEasing),
                RepeatMode.Reverse
            ),
            label = "breakScale"
        )
        Row(
            Modifier
                .fillMaxWidth()
                .height(AuraSizes.lyricLinePitch),
            horizontalArrangement = Arrangement.spacedBy(AuraSpacing.sm, alignment),
            verticalAlignment = Alignment.CenterVertically
        ) {
            repeat(BREAK_DOTS) { dot ->
                Box(
                    Modifier
                        .size(AuraSizes.lyricBreakDot)
                        .graphicsLayer {
                            scaleX = breath
                            scaleY = breath
                            val lit = (progress() * BREAK_DOTS - dot).coerceIn(0f, 1f)
                            alpha = AuraMotion.lyricBreakDimAlpha + (1f - AuraMotion.lyricBreakDimAlpha) * lit
                        }
                        .background(TextPrimary, CircleShape)
                )
            }
        }
    }
}

private const val BREAK_DOTS = 3

@Composable
internal fun KaraokeLine(
    line: TimedLyricLine,
    position: () -> Long,
    nextLineStartMs: Long?,
    alignment: TextAlign,
    secondaryVoice: Boolean = false,
    fontSize: TextUnit = AuraTypography.headline,
    fontWeight: FontWeight? = FontWeight.SemiBold,
    lineHeight: TextUnit = TextUnit.Unspecified,
    modifier: Modifier = Modifier,
    fills: (Long) -> List<KaraokeFill> = { karaokeFills(line, it, nextLineStartMs) }
) {
    val colors = MaterialTheme.colorScheme
    var layout by remember(line) { mutableStateOf<TextLayoutResult?>(null) }
    val clipPath = remember { Path() }
    // Glyph boxes come from the exact layout being drawn, so a line stepping
    // between the headline and resting sizes never clips with stale boxes.
    val glyphBoxes = remember(line) { GlyphBoxes() }
    androidx.tv.material3.Text(
        line.text,
        color = TextSecondary,
        fontSize = fontSize,
        fontWeight = fontWeight,
        lineHeight = lineHeight,
        textAlign = alignment,
        onTextLayout = { layout = it },
        modifier = modifier.fillMaxWidth().drawWithContent {
            drawContent()
            val result = layout ?: return@drawWithContent
            val offsetBoxes = glyphBoxes.of(result)
            clipPath.rewind()
            fills(position()).forEach { fill ->
                val start = fill.start.coerceIn(0, offsetBoxes.size)
                val end = fill.end.coerceIn(start, offsetBoxes.size)
                val glyphs = offsetBoxes.subList(start, end).distinct()
                var remaining = glyphs.sumOf { it.first.width.toDouble() }.toFloat() * fill.fraction
                glyphs.forEach { (box, direction) ->
                    val width = remaining.coerceIn(0f, box.width.coerceAtLeast(0f))
                    if (width > 0f) {
                        clipPath.addRect(if (direction == ResolvedTextDirection.Rtl) box.copy(left = box.right - width)
                            else box.copy(right = box.left + width))
                    }
                    remaining -= box.width
                }
            }
            clipPath(clipPath) { drawText(result, color = if (secondaryVoice) colors.tertiary else colors.primary) }
        }
    )
}

/** Per-offset glyph boxes of the last [TextLayoutResult] drawn, recomputed only when the layout changes. */
private class GlyphBoxes {
    private var source: TextLayoutResult? = null
    private var boxes: List<Pair<androidx.compose.ui.geometry.Rect, ResolvedTextDirection>> = emptyList()

    fun of(layout: TextLayoutResult): List<Pair<androidx.compose.ui.geometry.Rect, ResolvedTextDirection>> {
        if (layout !== source) {
            source = layout
            boxes = List(layout.layoutInput.text.length) { offset ->
                layout.getBoundingBox(offset) to layout.getBidiRunDirection(offset)
            }
        }
        return boxes
    }
}

@Composable
internal fun AdlibText(
    adlib: LyricAdlib,
    position: () -> Long,
    leadIsCurrent: Boolean,
    leadIsOverlapping: Boolean,
    leadIsLit: Boolean,
    alignment: TextAlign,
    secondaryVoice: Boolean
) {
    // A timed sub-line can outlast its lead: it stays lit until its own end.
    val isSung by remember(adlib, position) { derivedStateOf { adlib.isSungAt(position()) } }
    val alpha = animateFloatAsState(
        if (leadIsLit || isSung) 1f else AuraMotion.lyricRestAlpha,
        AuraMotion.lyricHighlight(), label = "lyricSubAlpha"
    )
    val modifier = Modifier.fillMaxWidth().padding(top = AuraSpacing.xxs).lyricAlpha(alpha, layers = adlib.isTimed)
    if (adlib.isTimed) {
        KaraokeLine(TimedLyricLine(0L, adlib.text), position, null, alignment, secondaryVoice,
            fontSize = AuraTypography.body, fontWeight = null, modifier = modifier,
            fills = { adlib.karaokeFills(it, leadIsCurrent, leadIsOverlapping) })
    } else {
        androidx.tv.material3.Text(
            adlib.text,
            color = TextSecondary,
            fontSize = AuraTypography.body,
            textAlign = alignment,
            modifier = modifier
        )
    }
}
