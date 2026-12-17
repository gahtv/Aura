package com.hans.aura.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.MaterialTheme
import com.hans.aura.R
import com.hans.aura.model.MediaItem
import com.hans.aura.ui.common.ItemShelf
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary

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

/** Shown when the layout leaves Home with no row to draw; its button keeps Home focusable. */
@Composable
internal fun HomeLayoutHint(onOpenSettings: () -> Unit, buttonModifier: Modifier = Modifier) {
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
        androidx.tv.material3.Button(onClick = onOpenSettings, modifier = buttonModifier) {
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
    focus: HomeFocusBindings,
    row: String,
    onOpen: (MediaItem, Int) -> Unit,
    badgeFor: ((MediaItem) -> String?)? = null,
    onLongPress: ((MediaItem) -> Unit)? = null
) {
    val slots = focus.slots(row)
    ItemShelf(
        title = title,
        items = items,
        showLoading = showLoading,
        serverUrl = serverUrl,
        onFocused = {},
        listState = focus.shelf(row),
        itemKey = { index, _ -> slots[index].key },
        focusModifier = { index -> focus.modifier(slots[index]) },
        onOpen = onOpen,
        badgeFor = badgeFor,
        onLongPress = onLongPress,
        animate = animate
    )
}
