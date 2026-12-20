@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.hans.aura.ui.common

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.unit.Dp
import androidx.tv.material3.MaterialTheme
import com.hans.aura.R
import com.hans.aura.model.Album
import com.hans.aura.model.MediaItem
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary

/**
 * Horizontal home-style shelf: title inset, cards bleed edge-to-edge with the
 * resting inset carried by spacers INSIDE the scroll row (Column padding would
 * clip the row and kill the bleed).
 */
@Composable
fun ItemShelf(
    title: String,
    items: List<MediaItem>?,
    serverUrl: String,
    onFocused: (String) -> Unit,
    onOpen: (MediaItem, Int) -> Unit,
    size: Dp = AuraSizes.shelfCardWidth,
    showLoading: Boolean = true,
    badgeFor: ((MediaItem) -> String?)? = null,
    onLongPress: ((MediaItem) -> Unit)? = null,
    animate: Boolean = false,
    modifier: Modifier = Modifier,
    keepRightFocusAtEnd: Boolean = false,
    listState: LazyListState = rememberLazyListState(),
    itemKey: ((Int, MediaItem) -> String)? = null,
    focusModifier: (@Composable (Int) -> Modifier)? = null
) {
    // "Only Atmos" (Settings) filters shelves without a second request.
    val atmosFilter = rememberAppContainer().atmosFilter
    val shown = items?.filter { atmosFilter.keep(it) }
    val runtime = if (focusModifier == null && com.hans.aura.BuildConfig.DEBUG) LocalFocusRuntime.current else null
    val scope = if (runtime != null) LocalFocusScope.current else null
    val region = if (runtime != null && scope != null) {
        remember(runtime, scope) { RegionId("shelf${runtime.nextId()}") }
    } else null
    when {
        items == null -> {
            if (showLoading) {
                androidx.tv.material3.Text(
                    "$title \u2026", color = TextSecondary, fontSize = AuraTypography.bodySmall,
                    modifier = Modifier.padding(horizontal = AuraSpacing.screenHorizontal)
                )
                Spacer(Modifier.height(AuraSpacing.md))
            }
        }
        shown.isNullOrEmpty() -> {}
        else -> {
            androidx.tv.material3.Text(
                title, style = MaterialTheme.typography.headlineSmall, color = TextPrimary,
                modifier = Modifier.padding(horizontal = AuraSpacing.screenHorizontal)
            )
            Spacer(Modifier.height(AuraSpacing.sm))

            val animatableRange by remember(listState, animate) {
                derivedStateOf {
                    if (!animate) {
                        IntRange.EMPTY
                    } else {
                        val visible = listState.layoutInfo.visibleItemsInfo
                        if (visible.isEmpty()) IntRange.EMPTY
                        else visible.first().index..(visible.last().index + 2)
                    }
                }
            }
            LazyRow(
                state = listState,
                modifier = modifier
                    .fillMaxWidth()
                    .then(if (focusModifier == null) Modifier.focusRestorer() else Modifier),
                contentPadding = PaddingValues(
                    horizontal = AuraSizes.shelfEdgeSpacer,
                    vertical = AuraMotion.artworkFocusInset(size)
                ),
                horizontalArrangement = Arrangement.spacedBy(AuraSpacing.md)
            ) {
                itemsIndexed(
                    items = shown,
                    key = { index, item -> itemKey?.invoke(index, item) ?: item.id },
                    contentType = { _, item -> item::class }
                ) { idx, item ->
                    val cardModifier = if (keepRightFocusAtEnd && idx == shown.lastIndex) {
                        Modifier.focusProperties { right = FocusRequester.Cancel }
                    } else Modifier
                    val observedCard = if (focusModifier != null) {
                        focusModifier(idx).then(cardModifier)
                    } else if (runtime != null && scope != null && region != null) {
                        cardModifier.coordinatedFocusTarget(
                            runtime, FocusId(scope, region, TargetKey(item.id))
                        ) { key ->
                            val neighbor = when (key) {
                                Dpad.Left -> idx - 1
                                Dpad.Right -> idx + 1
                                else -> return@coordinatedFocusTarget Edge.Unmapped
                            }
                            val next = shown.getOrNull(neighbor)
                            when {
                                next != null -> Edge.Move(FocusId(scope, region, TargetKey(next.id)))
                                key == Dpad.Right -> Edge.Stay
                                else -> Edge.Unmapped
                            }
                        }
                    } else cardModifier
                    ArtworkCard(
                        item = item,
                        serverUrl = serverUrl,
                        size = size,
                        badge = badgeFor?.invoke(item),
                        onFocused = onFocused,
                        animate = item is Album && idx in animatableRange,
                        motionPriority = -idx,
                        modifier = observedCard,
                        onLongPress = onLongPress?.let { cb -> { cb(item) } }
                    ) {
                        onOpen(item, idx)
                    }
                }
            }
            Spacer(Modifier.height(AuraSpacing.md))
        }
    }
}

fun formatDuration(ms: Long): String {
    val total = ms / 1000
    return "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
}

/**
 * Human-readable "how stale is this" label for a wall-clock millisecond stamp.
 * Used by Settings for the last library refresh; 0 means "never".
 */
fun relativeTime(resources: Resources, ms: Long): String {
    if (ms <= 0L) return resources.getString(R.string.time_never)
    val elapsed = System.currentTimeMillis() - ms
    return when {
        elapsed < 60_000L -> resources.getString(R.string.time_just_now)
        elapsed < 3_600_000L -> resources.getString(R.string.time_minutes_ago, elapsed / 60_000L)
        elapsed < 86_400_000L -> resources.getString(R.string.time_hours_ago, elapsed / 3_600_000L)
        else -> java.text.SimpleDateFormat(resources.getString(R.string.time_date_pattern), resources.textLocale())
            .format(java.util.Date(ms))
    }
}
