@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.hans.aura.ui.nowplaying

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.MaterialTheme
import com.hans.aura.R
import com.hans.aura.model.Track
import com.hans.aura.ui.common.CoordinatedFocusScope
import com.hans.aura.ui.common.Dpad
import com.hans.aura.ui.common.Edge
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.common.focusTraceRegion
import com.hans.aura.ui.common.formatDuration
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.Border
import com.hans.aura.ui.theme.FocusOutline
import com.hans.aura.ui.theme.SurfaceHigh
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary

/**
 * Inline queue peek (B14): the next few tracks as a compact list over the
 * lower part of Now Playing.
 *
 * It is deliberately NOT the queue screen — the Queue button still opens the
 * full list — so it only offers two things: look ahead, and jump.
 *
 * Focus behaviour, which is the whole point on a D-pad-only remote:
 *  - the parent renders this as the LAST child of the screen-root Box, so it
 *    covers the transport row that opened it;
 *  - the modal owns its row focus until dismissed;
 *  - the key that opened the peek is still held for a moment, so DOWN repeats
 *    and any OK release are swallowed for a grace window ([graceUntil]) —
 *    without that the first row got clicked by the same press.
 */
@Composable
internal fun QueuePeekOverlay(
    upcoming: List<Track>,
    total: Int,
    focusToken: Int,
    graceUntil: Long,
    onExtend: () -> Unit,
    onCollapse: () -> Unit,
    onJump: (Int) -> Unit,
    entryKeys: List<String> = emptyList()
) {
    val keys = entryKeys.ifEmpty {
        val occurrences = mutableMapOf<String, Int>()
        upcoming.map {
            val occurrence = occurrences.getOrDefault(it.id, 0) + 1
            occurrences[it.id] = occurrence
            "${it.id}:$occurrence"
        }
    }
    val content: @Composable (Modifier) -> Unit = { dispatch ->
        QueuePeekContents(upcoming, keys, total, graceUntil, onExtend, onCollapse, onJump, dispatch)
    }
    if (LocalFocusRuntime.current == null) {
        PlayerFocusWindow(ScopeKind.Modal, content = content)
    } else {
        CoordinatedFocusScope(focusToken, ScopeKind.Modal) { content(Modifier) }
    }
}

@Composable
private fun QueuePeekContents(
    upcoming: List<Track>,
    keys: List<String>,
    total: Int,
    graceUntil: Long,
    onExtend: () -> Unit,
    onCollapse: () -> Unit,
    onJump: (Int) -> Unit,
    dispatch: Modifier
) {
    val colors = MaterialTheme.colorScheme
    val focus = playerFocus("queue_peek")
    var pendingRow by remember { mutableStateOf<Int?>(null) }
    var focusedKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(focus.scope) { keys.firstOrNull()?.let(focus::enter) }
    LaunchedEffect(keys, pendingRow) {
        if (focusedKey != null && focusedKey !in keys) keys.firstOrNull()?.let(focus::enter)
        val row = pendingRow ?: return@LaunchedEffect
        keys.getOrNull(row)?.let {
            focus.enter(it)
            pendingRow = null
        }
    }

    Box(
        dispatch
            .fillMaxSize()
            .focusTraceRegion("queue_peek")
            .onPreviewKeyEvent { e ->
                val stillHeld = android.os.SystemClock.uptimeMillis() < graceUntil
                stillHeld && (e.key == Key.DirectionCenter || e.key == Key.Enter)
            }
    ) {
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .padding(start = AuraSpacing.npHorizontal, bottom = AuraSpacing.screenHorizontal)
                .width(AuraSizes.peekWidth)
                .clip(AuraShapes.sheet)
                .background(AuraColors.PeekScrim)
                .border(AuraSizes.hairline, Border, AuraShapes.sheet)
                // Focus can never leave the panel while it is up.
                .focusProperties { onExit = { cancelFocusChange() } }
                .focusGroup()
                .padding(vertical = AuraSpacing.xs)
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(
                        start = AuraSpacing.md,
                        end = AuraSpacing.md,
                        bottom = AuraSpacing.xxs
                    ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                androidx.tv.material3.Text(
                    stringResource(R.string.peek_title),
                    fontSize = AuraTypography.caption,
                    color = colors.primary,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.weight(1f))
                androidx.tv.material3.Text(
                    pluralStringResource(
                        if (upcoming.size == 3 && total > 3) R.plurals.peek_queued_more else R.plurals.peek_queued,
                        total,
                        total
                    ),
                    fontSize = AuraTypography.caption,
                    color = TextSecondary
                )
            }
            upcoming.forEachIndexed { i, track ->
                val key = keys[i]
                PeekRow(
                    track = track,
                    modifier = focus.leaf(key, action = {
                        if (it == "collapse") onCollapse() else {
                            pendingRow = i + 1
                            onExtend()
                        }
                    }) {
                        when (it) {
                            Dpad.Up -> if (i == 0) Edge.Run("collapse") else focus.move(keys[i - 1])
                            Dpad.Down -> when {
                                android.os.SystemClock.uptimeMillis() < graceUntil -> Edge.Stay
                                i < keys.lastIndex -> focus.move(keys[i + 1])
                                keys.size < minOf(total, 5) -> Edge.Run("extend")
                                else -> Edge.Stay
                            }
                            else -> Edge.Stay
                        }
                    }.onFocusChanged {
                        if (it.isFocused) focusedKey = key
                    }
                ) {
                    onJump(i)
                }
            }
        }
    }
}

/**
 * One compact "up next" line: title, artist, duration. Focus is loud on
 * purpose (filled row + outline + accent bar) — the transport row behind it is
 * still visible and must never look like the focus target.
 */
@Composable
private fun PeekRow(
    track: Track,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val shape = AuraShapes.control
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = AuraSpacing.xs, vertical = AuraSpacing.xxs)
            .height(AuraSizes.peekRowHeight)
            .clip(shape)
            .background(if (focused) SurfaceHigh else Color.Transparent)
            .then(if (focused) Modifier.border(AuraSizes.focusBorder, FocusOutline, shape) else Modifier)
            // Before the focus target, as everywhere else in the app.
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClickLabel = stringResource(R.string.peek_jump_to, track.name)) { onClick() }
            .padding(horizontal = AuraSpacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .width(AuraSizes.accentBar)
                .height(AuraSpacing.lg)
                .background(
                    if (focused) colors.primary else Color.Transparent,
                    AuraShapes.pill
                )
        )
        Spacer(Modifier.width(AuraSpacing.sm))
        Column(Modifier.weight(1f)) {
            androidx.tv.material3.Text(
                track.name,
                fontSize = AuraTypography.body,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            androidx.tv.material3.Text(
                track.artistNames.ifBlank { stringResource(R.string.unknown_artist) },
                fontSize = AuraTypography.caption,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(AuraSpacing.sm))
        androidx.tv.material3.Text(
            formatDuration(track.durationMs),
            fontSize = AuraTypography.caption,
            color = TextSecondary
        )
    }
}
