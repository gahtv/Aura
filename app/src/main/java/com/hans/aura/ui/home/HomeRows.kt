package com.hans.aura.ui.home

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hans.aura.R
import com.hans.aura.data.HomeSection
import com.hans.aura.model.Album
import com.hans.aura.model.Artist
import com.hans.aura.model.CollectionItem
import com.hans.aura.model.Genre
import com.hans.aura.model.MediaItem
import com.hans.aura.model.Playlist
import com.hans.aura.model.Track
import com.hans.aura.ui.common.ErrorPane
import com.hans.aura.ui.common.FocusKeeper
import com.hans.aura.ui.theme.AuraSpacing

/** Home's rows in layout order: the error and hint rows lead, the spacer closes. */
internal fun homeRowList(
    state: HomeUiState,
    showLayoutHint: Boolean,
    quickAccessItems: List<MediaItem>,
    atmosAlbumIds: Set<String>,
    serverUrl: String,
    motionWindow: Set<Int>,
    artworkSource: MutableState<Long?>?,
    heroShown: Boolean,
    activePreview: MediaItem?,
    heroToken: Long,
    actions: HomeActions,
    leavePinnedCard: (String) -> Unit,
    onOpenSettings: () -> Unit,
    retry: () -> Unit
): List<HomeRow> = buildList {
    fun homeItem(
        key: String,
        contentType: String,
        items: List<MediaItem>? = null,
        content: @Composable LazyItemScope.(Int, FocusKeeper) -> Unit
    ) {
        add(HomeRow(key, contentType, items, content))
    }

    if (!state.loading && state.error != null) {
        homeItem(key = "partialError", contentType = "error") { _, _ ->
            ErrorPane(
                message = "Some shelves couldn't load",
                onRetry = retry,
                modifier = Modifier.height(200.dp)
            )
        }
    }

    if (showLayoutHint) {
        homeItem(key = "layoutHint", contentType = "hint") { _, _ -> HomeLayoutHint(onOpenSettings) }
    }

    if (state.pins.isNotEmpty()) {
        homeItem(key = HomeSection.PINNED.key, contentType = "shelf", items = state.pinned) { index, focusKeeper ->
            MotionShelf(
                animate = index in motionWindow,
                title = stringResource(R.string.home_row_pinned),
                items = state.pinned,
                showLoading = state.loading,
                serverUrl = serverUrl,
                focusKeeper = focusKeeper,
                onFocused = { actions.onItemFocused(it, HomeSection.PINNED.key) },
                onLongPress = { item -> actions.albumMenu(item, onUnpin = { leavePinnedCard(item.id) }) },
                onOpen = { item, _ -> (item as? CollectionItem)?.let(actions.onOpenCollection) }
            )
        }
    }

    if (quickAccessItems.isNotEmpty()) {
        homeItem(key = "quickAccess", contentType = "quickAccess", items = quickAccessItems) { _, focusKeeper ->
            QuickAccessGrid(
                items = quickAccessItems,
                serverUrl = serverUrl,
                atmosAlbumIds = atmosAlbumIds,
                focusKeeper = focusKeeper,
                onFocused = { actions.onItemFocused(it, "quickAccess") },
                onOpen = { item, tileToken ->
                    artworkSource?.value = if (heroShown && activePreview?.id == item.id) {
                        heroToken
                    } else {
                        tileToken
                    }
                    actions.openItem(item, listOf(item), 0)
                },
                onLongPress = { item ->
                    when (item) {
                        is Artist -> Unit
                        is Track -> actions.trackMenu(item)
                        is Album -> actions.albumMenu(item)
                        is Playlist -> actions.albumMenu(item)
                        is Genre -> actions.albumMenu(item)
                    }
                }
            )
            Spacer(Modifier.height(AuraSpacing.lg))
        }
    }

    // History shelves only exist on a backend that records play history.
    if (!state.recentlyPlayed.isNullOrEmpty()) {
        homeItem(key = "shelf_recent_played", contentType = "shelf", items = state.recentlyPlayed) { index, focusKeeper ->
            MotionShelf(
                animate = index in motionWindow,
                title = stringResource(R.string.home_row_recently_played),
                items = state.recentlyPlayed,
                showLoading = state.loading,
                serverUrl = serverUrl,
                focusKeeper = focusKeeper,
                onFocused = { actions.onItemFocused(it, "shelf_recent_played") },
                onLongPress = { actions.trackMenu(it) },
                onOpen = { item, idx ->
                    (item as? Track)?.let { track ->
                        val queue = (state.recentlyPlayed ?: listOf(track)).filterIsInstance<Track>()
                        val index = queue.indexOf(track).takeIf { it >= 0 } ?: idx
                        actions.onPlayTrack(track, queue, index)
                    }
                }
            )
        }
    }
    if (!state.recentArtists.isNullOrEmpty()) {
        homeItem(key = "shelf_recent_artists", contentType = "shelf", items = state.recentArtists) { index, focusKeeper ->
            MotionShelf(
                animate = index in motionWindow,
                title = stringResource(R.string.home_row_recent_artists),
                items = state.recentArtists,
                showLoading = state.loading,
                serverUrl = serverUrl,
                focusKeeper = focusKeeper,
                onFocused = { actions.onItemFocused(it, "shelf_recent_artists") },
                onOpen = { item, _ -> (item as? Artist)?.let(actions.onOpenArtist) }
            )
        }
    }
    homeItem(key = "shelf_recent_albums", contentType = "shelf", items = state.recentAlbums) { index, focusKeeper ->
        MotionShelf(
            animate = index in motionWindow,
            title = stringResource(R.string.home_row_recent_albums),
            items = state.recentAlbums,
            showLoading = state.loading,
            serverUrl = serverUrl,
            focusKeeper = focusKeeper,
            onFocused = { actions.onItemFocused(it, "shelf_recent_albums") },
            onLongPress = { actions.albumMenu(it) },
            onOpen = { item, _ -> (item as? CollectionItem)?.let(actions.onOpenCollection) }
        )
    }
    homeItem(key = "shelf_atmos", contentType = "shelf", items = state.atmosAlbums) { index, focusKeeper ->
        MotionShelf(
            animate = index in motionWindow,
            title = stringResource(R.string.home_row_atmos),
            items = state.atmosAlbums,
            showLoading = state.loading,
            serverUrl = serverUrl,
            focusKeeper = focusKeeper,
            onFocused = { actions.onItemFocused(it, "shelf_atmos") },
            badgeFor = { "ATMOS" },
            onLongPress = { actions.albumMenu(it) },
            onOpen = { item, _ -> (item as? CollectionItem)?.let(actions.onOpenCollection) }
        )
    }
    homeItem(key = "shelf_artists", contentType = "shelf", items = state.artists) { index, focusKeeper ->
        MotionShelf(
            animate = index in motionWindow,
            title = stringResource(R.string.home_row_artists),
            items = state.artists,
            showLoading = state.loading,
            serverUrl = serverUrl,
            focusKeeper = focusKeeper,
            onFocused = { actions.onItemFocused(it, "shelf_artists") },
            onOpen = { item, _ -> (item as? Artist)?.let(actions.onOpenArtist) }
        )
    }
    if (!state.playlists.isNullOrEmpty()) {
        homeItem(key = "shelf_playlists", contentType = "shelf", items = state.playlists) { index, focusKeeper ->
            MotionShelf(
                animate = index in motionWindow,
                title = stringResource(R.string.home_row_playlists),
                items = state.playlists,
                showLoading = state.loading,
                serverUrl = serverUrl,
                focusKeeper = focusKeeper,
                onFocused = { actions.onItemFocused(it, "shelf_playlists") },
                onLongPress = { actions.albumMenu(it) },
                onOpen = { item, _ -> (item as? CollectionItem)?.let(actions.onOpenCollection) }
            )
        }
    }
    homeItem(key = "bottomSpacer", contentType = "spacer") { _, _ ->
        Spacer(Modifier.height(140.dp)) // clear of the now-playing bar
    }
}
