package com.hans.aura.ui.common

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.style.TextOverflow
import com.hans.aura.ui.player.PlaybackError
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.TextPrimary

/**
 * Compact high-contrast playback failure banner for the root overlay.
 *
 * Retry is the primary action (focus lands there when an item is loaded);
 * Dismiss clears the error. Both use the house focus language: light ring plus
 * lifted fill, with `.onFocusChanged` ahead of `.clickable` so the ring draws.
 */
@Composable
fun PlaybackErrorBanner(
    error: PlaybackError,
    canRetry: Boolean,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    claimFocus: Boolean = true,
    returnFocus: FocusRequester? = null,
    returnTargets: List<FocusRequester> = listOfNotNull(returnFocus)
) {
    val primaryFocus = remember { FocusRequester() }
    var savedTarget by remember { mutableStateOf<FocusRequester?>(null) }

    fun restoreContentFocus() {
        val target = savedTarget ?: return
        savedTarget = null
        target.restoreFocusedChild()
    }

    BackHandler(enabled = claimFocus) {
        restoreContentFocus()
        onDismiss()
    }

    LaunchedEffect(canRetry, claimFocus) {
        if (!claimFocus) return@LaunchedEffect
        // Capture the deepest focus group holding focus before the banner claims
        // focus so dismissal (Back / Dismiss / Retry) restores the exact leaf control.
        if (savedTarget == null) {
            savedTarget = returnTargets.firstOrNull { it.saveFocusedChild() }
        }
        primaryFocus.requestFocusOnFrame()
    }

    Row(
        modifier
            .focusTraceRegion("playback_error")
            .widthIn(max = AuraSizes.errorBannerMaxWidth)
            .clip(AuraShapes.sheet)
            .background(AuraColors.PillBackgroundRaised)
            .border(AuraSizes.focusBorder, AuraColors.ErrorText, AuraShapes.sheet)
            .focusGroup()
            .padding(AuraSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AuraSpacing.md)
    ) {
        Column(Modifier.weight(1f)) {
            androidx.tv.material3.Text(
                error.message,
                fontSize = AuraTypography.body,
                color = TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            androidx.tv.material3.Text(
                error.detail,
                fontSize = AuraTypography.caption,
                color = AuraColors.ErrorText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(AuraSpacing.xs)) {
            if (canRetry) {
                BannerAction("Retry", {
                    restoreContentFocus()
                    onRetry()
                }, Modifier.focusRequester(primaryFocus))
            }
            BannerAction(
                "Dismiss",
                {
                    restoreContentFocus()
                    onDismiss()
                },
                if (canRetry) Modifier else Modifier.focusRequester(primaryFocus)
            )
        }
    }
}

@Composable
private fun BannerAction(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    val shape = AuraShapes.control
    Box(
        modifier
            .heightIn(min = AuraSizes.minTarget)
            .clip(shape)
            .background(if (focused) AuraColors.FocusedFill else AuraColors.PillBackground)
            .border(
                AuraSizes.focusBorderLoud,
                if (focused) AuraColors.CursorRing else Color.Transparent,
                shape
            )
            // onFocusChanged MUST precede clickable or the ring never renders.
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = AuraSpacing.md, vertical = AuraSpacing.xs),
        contentAlignment = Alignment.Center
    ) {
        androidx.tv.material3.Text(label, fontSize = AuraTypography.bodySmall, color = TextPrimary)
    }
}
