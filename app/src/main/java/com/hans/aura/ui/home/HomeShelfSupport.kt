package com.hans.aura.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.MaterialTheme
import com.hans.aura.R
import com.hans.aura.model.MediaItem
import com.hans.aura.ui.common.FocusKeeper
import com.hans.aura.ui.common.ItemShelf
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary
import kotlinx.coroutines.flow.first

/**
 * Shelves load in any order, and a keyed list stays anchored to the row it
 * showed first: rows arriving above it would end up off screen. Until a card
 * has held focus, Home stays at its first row instead.
 */
@Composable
internal fun KeepHomeAtTop(listState: LazyListState, rowKeys: List<String>, untouched: Boolean) {
    val shown = remember { mutableStateOf(rowKeys) }
    SideEffect {
        if (shown.value != rowKeys) {
            shown.value = rowKeys
            if (untouched) listState.requestScrollToItem(0)
        }
    }
}

@Composable
internal fun homeShelfReady(
    focusTick: Int,
    listState: LazyListState,
    rowKeys: List<String>,
    shelfKey: String?,
    cardAvailable: Boolean,
    // A tab switch restores the scroll by index alone, so rows reordered while
    // Home was away need the same correction as a BACK (focusTick).
    layoutKey: String = ""
): Boolean {
    var savedIndex by rememberSaveable { mutableStateOf(0) }
    var savedOffset by rememberSaveable { mutableStateOf(0) }
    var savedLayout by rememberSaveable { mutableStateOf(layoutKey) }
    val awaitedShelf = remember(focusTick) { shelfKey }
    var ready by remember(focusTick) {
        mutableStateOf((focusTick <= 0 && savedLayout == layoutKey) || shelfKey == null)
    }
    LaunchedEffect(ready, layoutKey) { if (ready) savedLayout = layoutKey }
    LaunchedEffect(ready, listState, shelfKey) {
        if (!ready) return@LaunchedEffect
        snapshotFlow {
            listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == shelfKey }?.let { it.index to it.offset }
        }
            .collect { shelf ->
                if (shelf != null) {
                    savedIndex = shelf.first
                    savedOffset = shelf.second
                }
            }
    }
    LaunchedEffect(focusTick, rowKeys, shelfKey, cardAvailable) {
        // No BACK to answer and the user has already moved on: leave the scroll alone.
        if (focusTick <= 0 && shelfKey != awaitedShelf) ready = true
        val index = rowKeys.indexOf(shelfKey)
        if (ready || !cardAvailable || index < 0) return@LaunchedEffect
        val layout = snapshotFlow { listState.layoutInfo }.first {
            it.totalItemsCount == rowKeys.size && it.visibleItemsInfo.isNotEmpty()
        }
        if (index != savedIndex || layout.visibleItemsInfo.none { it.key == shelfKey }) {
            listState.scrollToItem(index, -savedOffset)
        }
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.any { it.key == shelfKey } }.first { it }
        ready = true
    }
    return ready
}

/** Shown when the layout leaves Home with no row to draw; its button keeps Home focusable. */
@Composable
internal fun HomeLayoutHint(onOpenSettings: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = AuraSpacing.screenHorizontal, vertical = AuraSpacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AuraSpacing.md)
    ) {
        androidx.tv.material3.Text(
            stringResource(R.string.home_hint_title),
            style = MaterialTheme.typography.headlineSmall, color = TextPrimary
        )
        androidx.tv.material3.Text(
            stringResource(R.string.home_hint_body),
            fontSize = AuraTypography.bodySmall, color = TextSecondary
        )
        androidx.tv.material3.Button(onClick = onOpenSettings) {
            androidx.tv.material3.Text(stringResource(R.string.home_hint_open_settings))
        }
    }
}

@Composable
internal fun MotionShelf(
    animate: Boolean,
    title: String,
    items: List<MediaItem>?,
    showLoading: Boolean,
    serverUrl: String,
    focusKeeper: FocusKeeper,
    onFocused: (String) -> Unit,
    onOpen: (MediaItem, Int) -> Unit,
    badgeFor: ((MediaItem) -> String?)? = null,
    onLongPress: ((MediaItem) -> Unit)? = null
) {
    ItemShelf(
        title = title,
        items = items,
        showLoading = showLoading,
        serverUrl = serverUrl,
        focusKeeper = focusKeeper,
        onFocused = onFocused,
        onOpen = onOpen,
        badgeFor = badgeFor,
        onLongPress = onLongPress,
        animate = animate,
        coordinateHorizontalFocus = true
    )
}
