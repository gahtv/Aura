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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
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
import androidx.compose.ui.res.stringResource
import com.hans.aura.R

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
    val runtime = LocalFocusRuntime.current
    var claimed by remember { mutableStateOf(false) }
    val shouldClaim = claimFocus && runtime?.hasOtherOverlay(null) != true
    if (claimed || shouldClaim) {
        SideEffect { claimed = true }
        CompositionLocalProvider(LocalOverlayReturnGroups provides returnTargets.ifEmpty { LocalOverlayReturnGroups.current }) {
            OverlayFocusScope(Unit) {
                BannerContent(error, canRetry, onRetry, onDismiss, modifier, true, returnTargets)
            }
        }
    } else {
        BannerContent(error, canRetry, onRetry, onDismiss, modifier, false, emptyList())
    }
}

@Composable
private fun BannerContent(
    error: PlaybackError,
    canRetry: Boolean,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier,
    claimed: Boolean,
    returnTargets: List<FocusRequester>
) {
    val runtime = LocalFocusRuntime.current
    val scope = LocalFocusScope.current
    val focus = rememberOverlayFocus("playback_error")
    val ownsFocus = claimed && (runtime == null || runtime.overlayOwnsFocus(scope))
    val savedTarget = remember { if (runtime == null) returnTargets.firstOrNull { it.saveFocusedChild() } else null }

    fun finish(action: () -> Unit) {
        savedTarget?.restoreFocusedChild()
        action()
    }

    BackHandler(enabled = ownsFocus) { finish(onDismiss) }
    focus.Entry(if (claimed) if (canRetry) "retry" else "dismiss" else null)

    Row(
        modifier
            .focusTraceRegion("playback_error")
            .widthIn(max = AuraSizes.errorBannerMaxWidth)
            .clip(AuraShapes.sheet)
            .background(AuraColors.PillBackgroundRaised)
            .border(AuraSizes.focusBorder, AuraColors.ErrorText, AuraShapes.sheet)
            .then(if (claimed && runtime != null) Modifier.overlayInputTrap() else Modifier.focusGroup())
            .padding(AuraSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AuraSpacing.md)
    ) {
        Column(Modifier.weight(1f)) {
            androidx.tv.material3.Text(
                error.message.resolve(),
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
                BannerAction(stringResource(R.string.action_retry), { finish(onRetry) },
                    if (claimed) focus.target("retry", right = "dismiss") else Modifier.focusProperties { canFocus = false })
            }
            BannerAction(
                stringResource(R.string.action_dismiss),
                { finish(onDismiss) },
                if (claimed) focus.target("dismiss", left = "retry".takeIf { canRetry })
                else Modifier.focusProperties { canFocus = false }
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
