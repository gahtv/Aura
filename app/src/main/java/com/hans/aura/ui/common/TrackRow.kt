package com.hans.aura.ui.common

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import com.hans.aura.R
import com.hans.aura.model.Track
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.SurfaceHigh
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary

/**
 * One track row: index/title left, artist, then the duration and the trailing
 * action pills (like, overflow "•••", remove) right.
 *
 * The row splits focus into two SIBLING slots instead of one clickable whole:
 * the main area up to the duration plays the track, and each trailing pill is
 * a real D-pad target.
 */
@Composable
fun TrackRow(
    index: Int,
    track: Track,
    isCurrent: Boolean,
    onClick: () -> Unit,
    atmos: Boolean = false,
    onFocused: ((String) -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    favorite: Boolean? = null,
    onToggleFavorite: (() -> Unit)? = null,
    focusId: String = track.id,
    contentModifier: Modifier = Modifier,
    favoriteModifier: Modifier = Modifier,
    overflowModifier: Modifier? = null,
    onOverflowClick: (() -> Unit)? = null,
    removeModifier: Modifier = Modifier,
    menuInvoker: FocusRequester? = null
) {
    val colors = MaterialTheme.colorScheme
    var contentFocused by remember { mutableStateOf(false) }
    var actionsFocused by remember { mutableStateOf(false) }
    val focused = contentFocused || actionsFocused
    val bg by animateColorAsState(
        when {
            isCurrent -> colors.secondaryContainer
            focused -> SurfaceHigh
            else -> Color.Transparent
        },
        label = "trackRow"
    )
    Row(
        modifier = Modifier
            .focusTraceRegion("track")
            .fillMaxWidth()
            .height(AuraSizes.trackRowHeight)
            .background(bg)
            .padding(horizontal = AuraSpacing.lg),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = contentModifier
                .focusTraceItem("track_row", focusId)
                .weight(1f)
                .contextMenuKeys(onLongPress, menuInvoker, openOnMenuKey = true)
                .onFocusChanged {
                    contentFocused = it.isFocused
                    if (it.isFocused) onFocused?.invoke(focusId)
                }
                .clickable { onClick() },
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (focused) {
                Box(
                    Modifier
                        .width(AuraSizes.rowAccentBarWidth)
                        .height(AuraSizes.rowAccentBarHeight)
                        .background(colors.primary)
                )
                Spacer(Modifier.width(AuraSpacing.md))
            }
            androidx.tv.material3.Text(
                text = if (isCurrent) "\u25B6" else index.toString(),
                color = if (isCurrent) colors.onSecondaryContainer else TextSecondary,
                fontSize = AuraTypography.bodySmall,
                modifier = Modifier.width(AuraSizes.trackIndexWidth)
            )
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.tv.material3.Text(
                        track.name,
                        color = if (isCurrent) colors.onSecondaryContainer else TextPrimary,
                        fontSize = AuraTypography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (atmos) {
                        Spacer(Modifier.width(AuraSpacing.xs))
                        AtmosChip()
                    }
                }
                if (track.artistNames.isNotBlank()) {
                    androidx.tv.material3.Text(
                        track.artistNames,
                        color = TextSecondary,
                        fontSize = AuraTypography.caption,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            androidx.tv.material3.Text(
                formatDuration(track.durationMs),
                color = TextSecondary,
                fontSize = AuraTypography.label,
                modifier = Modifier.padding(start = AuraSpacing.lg)
            )
        }
        Row(
            modifier = Modifier
                .onFocusChanged {
                    actionsFocused = it.hasFocus
                    if (it.hasFocus) onFocused?.invoke(focusId)
                }
                .padding(start = AuraSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AuraSpacing.xs)
        ) {
            if (favorite != null || onToggleFavorite != null) {
                HeartToggle(
                    favorite = favorite == true,
                    onClick = onToggleFavorite,
                    modifier = favoriteModifier,
                    interactive = onToggleFavorite != null
                )
            }
            if (onLongPress != null) {
                TrackRowOverflowButton(onClick = onOverflowClick ?: onLongPress, focusModifier = overflowModifier)
            }
            if (onRemove != null) {
                TrackRowRemoveButton(onClick = onRemove, modifier = removeModifier)
            }
        }
    }
}

/**
 * Trailing "more actions" pill for a track row: opens the same context menu
 * as the row's long-press. A real focus target in the app's cursor language.
 */
@Composable
private fun TrackRowOverflowButton(onClick: () -> Unit, focusModifier: Modifier?) {
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val self = remember { FocusRequester() }
    val compatibility = focusModifier == null || LocalFocusRuntime.current == null
    // Recorded for menu dismissal when the shell's focus runtime is absent.
    val contextMenu = rememberAppContainer().contextMenu
    Box(
        (focusModifier ?: Modifier).then(if (compatibility) Modifier.focusRequester(self) else Modifier)
            .clip(AuraShapes.badge)
            .background(if (focused) colors.secondaryContainer else AuraColors.FocusedFillSubtle)
            .border(
                width = if (focused) AuraSizes.focusBorder else 0.dp,
                color = if (focused) AuraColors.CursorRing else Color.Transparent,
                shape = AuraShapes.badge
            )
            // House rule: the focus flag BEFORE the click target.
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClickLabel = stringResource(R.string.action_more_actions)) {
                if (compatibility) contextMenu.lastInvoker = self
                onClick()
            }
            .padding(horizontal = AuraSpacing.sm, vertical = AuraSpacing.xxs)
    ) {
        androidx.tv.material3.Text(
            "\u2022\u2022\u2022",
            color = if (focused) colors.onSecondaryContainer else TextSecondary,
            fontSize = AuraTypography.label
        )
    }
}

/** Trailing remove pill for playlist/queue rows, matching the overflow pill. */
@Composable
private fun TrackRowRemoveButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier
            .clip(AuraShapes.badge)
            .background(if (focused) colors.secondaryContainer else Color.Transparent)
            .border(
                width = if (focused) AuraSizes.focusBorder else 0.dp,
                color = if (focused) AuraColors.CursorRing else Color.Transparent,
                shape = AuraShapes.badge
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClickLabel = stringResource(R.string.action_remove)) { onClick() }
            .padding(AuraSpacing.xs)
    ) {
        androidx.compose.material3.Icon(
            painter = androidx.compose.ui.res.painterResource(R.drawable.ic_close),
            contentDescription = null,
            tint = if (focused) colors.onSecondaryContainer else TextSecondary,
            modifier = Modifier.size(AuraSizes.iconBadge)
        )
    }
}
