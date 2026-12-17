package com.hans.aura.ui.nowplaying

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.tv.material3.MaterialTheme
import com.hans.aura.R
import com.hans.aura.playback.TrackWaveform
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.Border
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Seek bar of Now Playing. With a [waveform] it draws the shape of the track
 * instead of the wavy line; when [waveformMode] is true the node reserves the
 * full waveform height up front so a waveform that arrives late neither drops
 * focus nor moves the transport.
 */
@Composable
internal fun WavySeekBar(
    progress: () -> Float,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    waveform: TrackWaveform? = null,
    waveformMode: Boolean = false,
    onSeek: (Long) -> Unit = {}
) {
    val colors = MaterialTheme.colorScheme
    fun fraction() = progress().let { if (it.isNaN()) 0f else it.coerceIn(0f, 1f) }
    var focused by remember { mutableStateOf(false) }
    var phase by remember { mutableFloatStateOf(0f) }
    val wavePath = remember { Path() }
    val amplitude by animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0f,
        animationSpec = AuraMotion.scheme.defaultSpatialSpec(),
        label = "seekAmplitude"
    )
    // Bars grow out of the line when the waveform arrives.
    val growth = remember(waveform) { Animatable(0f) }
    LaunchedEffect(waveform) {
        if (waveform != null) growth.animateTo(1f, AuraMotion.scheme.slowSpatialSpec())
    }
    val bars = remember(waveform) { waveform?.let(::WaveformBars) }
    LaunchedEffect(isPlaying, waveform != null) {
        if (isPlaying && waveform == null) {
            var previous = withFrameNanos { it }
            while (true) {
                withFrameNanos { now ->
                    phase = (phase + (now - previous) / 1_000_000_000f) % 1f
                    previous = now
                }
            }
        }
    }
    val description = stringResource(R.string.np_position)
    val seekBarHeight = if (waveformMode) AuraSizes.waveformSeekBarHeight else AuraSizes.wavySeekBarHeight
    Canvas(
        modifier
            .fillMaxWidth()
            .height(seekBarHeight)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { event ->
                val delta = when (event.key) {
                    Key.DirectionLeft -> -10_000L
                    Key.DirectionRight -> 10_000L
                    else -> return@onPreviewKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown) onSeek(delta)
                true
            }
            .semantics {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(fraction(), 0f..1f)
            }
            .focusable()
    ) {
        val fraction = fraction()
        if (bars != null) {
            drawWaveform(bars, fraction, growth.value.coerceAtLeast(0f), focused, colors.primary, colors.onSurfaceVariant)
            return@Canvas
        }
        val stroke = AuraSizes.seekStroke.toPx()
        val radius = stroke / 2
        val start = radius
        val end = size.width - radius
        if (end <= start) return@Canvas
        val centerY = size.height / 2
        val point = start + (end - start) * fraction
        val gap = AuraSizes.seekGap.toPx()
        val wavelength = AuraSizes.seekWavelength.toPx()
        val waveHeight = AuraSizes.seekAmplitude.toPx() * amplitude.coerceAtLeast(0f)
        val activeEnd = if (focused) point - gap - stroke else point
        if (activeEnd > start) {
            wavePath.rewind()
            var x = start
            while (true) {
                val taper = ((x - start) / (wavelength / 2)).coerceIn(0f, 1f)
                val y = centerY + sin(((x - start) / wavelength - phase) * 2 * PI).toFloat() * waveHeight * taper
                if (x == start) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
                if (x >= activeEnd) break
                x = min(x + 4f, activeEnd)
            }
            drawPath(wavePath, colors.primary, style = Stroke(stroke, cap = StrokeCap.Round))
        }
        val inactiveStart = point + gap + stroke
        if (inactiveStart < end) {
            drawLine(Border, Offset(inactiveStart, centerY), Offset(end, centerY), stroke, StrokeCap.Round)
        }
        drawCircle(colors.primary, radius, Offset(end, centerY))
        if (focused) {
            val halfHandle = (AuraSizes.seekHandleHeight.toPx() - stroke) / 2
            drawLine(colors.primary, Offset(point, centerY - halfHandle), Offset(point, centerY + halfHandle), stroke, StrokeCap.Round)
        }
    }
}

/** The waveform resampled to as many bars as fit, kept between frames. */
private class WaveformBars(private val waveform: TrackWaveform) {
    private var levels = FloatArray(0)

    fun levels(count: Int): FloatArray {
        if (levels.size != count) levels = waveform.resample(count)
        return levels
    }
}

internal data class WaveformGeometry(
    val baseline: Float,
    val above: Float,
    val below: Float,
    val cursorTop: Float,
    val cursorBottom: Float,
    val cursorHalfStroke: Float
) {
    val minBarTop: Float get() = baseline - above
    val maxBarBottom: Float get() = baseline + below
    val paintedCursorTop: Float get() = cursorTop - cursorHalfStroke
    val paintedCursorBottom: Float get() = cursorBottom + cursorHalfStroke
}

internal fun waveformGeometry(
    canvasHeight: Float,
    desiredBaseline: Float,
    desiredAbove: Float,
    desiredBelow: Float,
    cursorStroke: Float
): WaveformGeometry {
    val height = canvasHeight.coerceAtLeast(0f)
    val halfStroke = (cursorStroke / 2f).coerceIn(0f, height / 2f)
    val usableTop = halfStroke
    val usableBottom = (height - halfStroke).coerceAtLeast(usableTop)
    val usableHeight = usableBottom - usableTop
    val desiredTotal = (desiredAbove + desiredBelow).coerceAtLeast(1f)
    val scale = if (desiredTotal > usableHeight) usableHeight / desiredTotal else 1f
    val scaledAbove = desiredAbove * scale
    val scaledBelow = desiredBelow * scale
    val minBaseline = usableTop + scaledAbove
    val maxBaseline = usableBottom - scaledBelow
    val baseline = if (minBaseline >= maxBaseline) {
        (usableTop + usableHeight * (desiredAbove / desiredTotal)).coerceIn(usableTop, usableBottom)
    } else {
        desiredBaseline.coerceIn(minBaseline, maxBaseline)
    }
    val above = scaledAbove.coerceAtMost(baseline - usableTop).coerceAtLeast(0f)
    val below = scaledBelow.coerceAtMost(usableBottom - baseline).coerceAtLeast(0f)
    return WaveformGeometry(
        baseline = baseline,
        above = above,
        below = below,
        cursorTop = baseline - above,
        cursorBottom = baseline + below,
        cursorHalfStroke = halfStroke
    )
}

private fun DrawScope.drawWaveform(
    bars: WaveformBars,
    fraction: Float,
    growth: Float,
    focused: Boolean,
    played: Color,
    rest: Color
) {
    val width = AuraSizes.waveformBar.toPx()
    val pitch = width + AuraSizes.waveformBarGap.toPx()
    val count = ((size.width + pitch - width) / pitch).toInt()
    if (count < 1 || size.height <= 0f) return
    val levels = bars.levels(count)
    val stroke = AuraSizes.seekStroke.toPx()
    val geometry = waveformGeometry(
        canvasHeight = size.height,
        desiredBaseline = AuraSizes.waveformBaseline.toPx(),
        desiredAbove = AuraSizes.waveformAbove.toPx(),
        desiredBelow = AuraSizes.waveformBelow.toPx(),
        cursorStroke = stroke
    )
    val minHalf = min(width / 2f, min(geometry.above, geometry.below))
    val radius = CornerRadius(width / 2)
    val unplayed = rest.copy(alpha = 0.38f)
    val point = size.width * fraction
    for (i in 0 until count) {
        val x = i * pitch
        // The bar under the playhead fills gradually, so progress is seen to move.
        val color = lerp(unplayed, played, ((point - x) / pitch).coerceIn(0f, 1f))
        val level = (levels[i] * growth).coerceIn(0f, 1f)
        val up = (geometry.above * level).coerceAtLeast(minHalf)
        val down = (geometry.below * level).coerceAtLeast(minHalf)
        drawRoundRect(color, Offset(x, geometry.baseline - up), Size(width, up + down), radius)
    }
    if (focused) {
        val x = point.coerceIn(geometry.cursorHalfStroke, size.width - geometry.cursorHalfStroke)
        drawLine(
            AuraColors.CursorRing,
            Offset(x, geometry.cursorTop),
            Offset(x, geometry.cursorBottom),
            stroke,
            StrokeCap.Round
        )
    }
}
