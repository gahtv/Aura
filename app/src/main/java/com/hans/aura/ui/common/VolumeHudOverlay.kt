@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.hans.aura.ui.common

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.hans.aura.R
import com.hans.aura.data.ha.HaVolumeState
import com.hans.aura.data.ha.HomeAssistantVolumeController
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.Border
import com.hans.aura.ui.theme.Surface
import com.hans.aura.ui.theme.SurfaceHigh
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** How long the volume HUD pill stays up after the last interaction. */
private const val HUD_VISIBLE_MS = 2_500L

/**
 * Floating volume HUD pill for the Home Assistant volume bridge, drawn at the
 * TOP END of the app root next to the other overlay hosts.
 *
 * Deliberately NON-FOCUSABLE: it carries no focusable content at all, so it
 * can never steal D-pad focus from whatever is underneath — it is a passive
 * readout, not a control. Appears on every controller interaction (optimistic
 * level change, step, mute) and fades out [HUD_VISIBLE_MS] later.
 */
@Composable
fun VolumeHudOverlay(
    controller: HomeAssistantVolumeController,
    modifier: Modifier = Modifier
) {
    val state by controller.state.collectAsState()
    var visible by remember { mutableStateOf(false) }
    // Keyed on lastInteractionMs: every new interaction restarts the window,
    // so holding Vol + keeps the pill up until 2.5 s after the last press.
    LaunchedEffect(state.enabled, state.lastInteractionMs) {
        if (state.enabled && state.lastInteractionMs > 0L) {
            visible = true
            delay(HUD_VISIBLE_MS)
            visible = false
        } else {
            visible = false
        }
    }
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(AuraMotion.scheme.defaultEffectsSpec()),
        exit = fadeOut(AuraMotion.scheme.defaultEffectsSpec())
    ) {
        VolumeHudPill(state)
    }
}

@Composable
private fun VolumeHudPill(state: HaVolumeState) {
    val colors = MaterialTheme.colorScheme
    val muted = state.muted == true
    val level = state.level
    val iconRes = if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_up
    val rightLabel = when {
        muted -> stringResource(R.string.volume_muted)
        level != null -> "${(level * 100).roundToInt()}%"
        state.lastStepDirection < 0 -> stringResource(R.string.volume_step_down)
        else -> stringResource(R.string.volume_step_up)
    }
    Row(
        Modifier
            .background(SurfaceHigh.copy(alpha = 0.96f), AuraShapes.pill)
            .border(AuraSizes.hairline, Border, AuraShapes.pill)
            .padding(start = AuraSpacing.md, end = AuraSpacing.lg, top = AuraSpacing.sm, bottom = AuraSpacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        androidx.compose.material3.Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = if (muted) TextSecondary else colors.primary,
            modifier = Modifier.size(24.dp)
        )
        Spacer(Modifier.width(AuraSpacing.sm))
        Column {
            Text(
                state.entityName.ifBlank { stringResource(R.string.volume_title) },
                fontSize = AuraTypography.label,
                color = TextPrimary,
                maxLines = 1
            )
            if (level != null) {
                val animatedLevel by animateFloatAsState(
                    targetValue = level.coerceIn(0f, 1f),
                    animationSpec = AuraMotion.scheme.fastSpatialSpec(),
                    label = "hudLevel"
                )
                Box(
                    Modifier
                        .padding(top = 5.dp)
                        .width(160.dp)
                        .height(4.dp)
                        .clip(AuraShapes.pill)
                        .background(SurfaceHigh)
                ) {
                    Box(
                        Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(animatedLevel)
                            .clip(AuraShapes.pill)
                            .background(if (muted) TextSecondary else colors.primary)
                    )
                }
            }
        }
        Spacer(Modifier.width(AuraSpacing.sm))
        Text(
            rightLabel,
            fontSize = AuraTypography.label,
            color = if (muted) TextSecondary else TextPrimary
        )
    }
}

/**
 * Screen-root, focus-trapped interactive volume modal for TV D-pad control:
 * LEFT/DOWN step down, RIGHT/UP step up (with key repeat for continuous
 * stepping), OK/ENTER toggles mute, BACK dismisses. The − / Mute / + buttons
 * mirror those actions; focus rests on Mute so the highlighted control
 * matches what OK does.
 *
 * Rendered by the CALLER at its screen root (NowPlayingScreen's root Box) —
 * a dialog nested in the screen flow is measured against that subtree and
 * renders as an invisible sliver.
 */
@Composable
internal fun VolumeControlDialog(
    controller: HomeAssistantVolumeController,
    onDismiss: () -> Unit,
    origin: FocusId? = null
) = OverlayFocusScope(Unit, origin = origin) {
    val state by controller.state.collectAsState()
    androidx.activity.compose.BackHandler { onDismiss() }
    val colors = MaterialTheme.colorScheme
    val focus = rememberOverlayFocus("volume")
    // Capability gate: only render and consume the controls this entity supports,
    // so the focus graph has no dead targets and OK always does what the focused
    // control promises.
    val canStep = state.supportsSet || state.supportsStep
    val canMute = state.supportsMute
    focus.Entry(
        when {
            canMute -> "mute"
            canStep -> "minus"
            else -> "close"
        }
    )
    val volumeDirections = setOf(Dpad.Left, Dpad.Right, Dpad.Up, Dpad.Down)

    val muted = state.muted == true
    val level = state.level
    val headline = when {
        muted -> stringResource(R.string.volume_muted)
        level != null -> "${(level * 100).roundToInt()}%"
        else -> stringResource(R.string.volume_title)
    }

    Box(
        Modifier
            .fillMaxSize()
            .focusTraceRegion("volume_control")
            .background(AuraColors.DialogScrim),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .widthIn(max = AuraSizes.dialogWidth)
                .clip(AuraShapes.dialog)
                .background(Surface)
                .border(AuraSizes.hairline, Border, AuraShapes.dialog)
                // Trap the cursor inside the panel; directions are consumed
                // below anyway, but BACK must never fall through either.
                .overlayInputTrap()
                .onPreviewKeyEvent { event ->
                    when {
                        // Remote OK/ENTER mutes; held key must not spam it. The
                        // matching KeyUp is consumed too: a KeyUp that falls
                        // through reaches the focused tv-material Button and
                        // fires its onClick a SECOND time (net no-op plus two
                        // volume_mute POSTs). Space and NumPadEnter need no
                        // treatment — NumPadEnter is not a confirm key for the
                        // tv Button, and Space is handled down+up inside the
                        // button itself.
                        canMute && (event.key == Key.DirectionCenter || event.key == Key.Enter) -> {
                            if (event.type == KeyEventType.KeyDown &&
                                event.nativeKeyEvent.repeatCount == 0
                            ) {
                                controller.toggleMute()
                            }
                            event.type == KeyEventType.KeyDown || event.type == KeyEventType.KeyUp
                        }
                        event.type != KeyEventType.KeyDown -> false
                        canStep && (event.key == Key.DirectionLeft || event.key == Key.DirectionDown) -> {
                            controller.volumeDown()
                            true
                        }
                        canStep && (event.key == Key.DirectionRight || event.key == Key.DirectionUp) -> {
                            controller.volumeUp()
                            true
                        }
                        else -> false
                    }
                }
                .padding(AuraSpacing.xl),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                state.entityName.ifBlank { stringResource(R.string.volume_title) },
                fontSize = AuraTypography.title,
                color = TextSecondary
            )
            Spacer(Modifier.height(AuraSpacing.md))
            Text(
                headline,
                fontSize = AuraTypography.display,
                color = if (muted) TextSecondary else TextPrimary
            )
            if (level != null) {
                Spacer(Modifier.height(AuraSpacing.md))
                val animatedLevel by animateFloatAsState(
                    targetValue = level.coerceIn(0f, 1f),
                    animationSpec = AuraMotion.scheme.fastSpatialSpec(),
                    label = "dialogLevel"
                )
                Box(
                    Modifier
                        .width(320.dp)
                        .height(6.dp)
                        .clip(AuraShapes.pill)
                        .background(SurfaceHigh)
                ) {
                    Box(
                        Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(animatedLevel)
                            .clip(AuraShapes.pill)
                            .background(if (muted) TextSecondary else colors.primary)
                    )
                }
            }
            Spacer(Modifier.height(AuraSpacing.xl))
            Row(
                horizontalArrangement = Arrangement.spacedBy(AuraSpacing.md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (canStep) {
                    androidx.tv.material3.Button(
                        onClick = controller::volumeDown,
                        modifier = focus.target("minus", delegate = volumeDirections)
                    ) {
                        Text("\u2212")
                    }
                }
                if (canMute) {
                    androidx.tv.material3.Button(
                        onClick = controller::toggleMute,
                        modifier = focus.target("mute", delegate = volumeDirections)
                    ) {
                        Text(
                            if (muted) stringResource(R.string.action_unmute)
                            else stringResource(R.string.action_mute)
                        )
                    }
                }
                if (canStep) {
                    androidx.tv.material3.Button(
                        onClick = controller::volumeUp,
                        modifier = focus.target("plus", delegate = volumeDirections)
                    ) {
                        Text("+")
                    }
                }
                if (!canStep && !canMute) {
                    androidx.tv.material3.Button(
                        onClick = onDismiss,
                        modifier = focus.target("close", delegate = volumeDirections)
                    ) {
                        Text(stringResource(R.string.action_close))
                    }
                }
            }
            Spacer(Modifier.height(AuraSpacing.md))
            val hint = when {
                canStep && canMute -> stringResource(R.string.volume_dialog_hint)
                canStep -> stringResource(R.string.volume_dialog_hint_no_mute)
                canMute -> stringResource(R.string.volume_dialog_hint_mute_only)
                else -> null
            }
            hint?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
        }
    }
}
