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
    onOpenSettings: () -> Unit,
    retry: () -> Unit
): List<HomeRow> = buildList {
    fun homeItem(
        key: String,
        contentType: String,
        items: List<MediaItem>? = null,
        control: Boolean = false,
        content: @Composable LazyItemScope.(Int, HomeFocusBindings) -> Unit
    ) {
        add(HomeRow(key, contentType, items, control, content))
    }

    if (!state.loading && state.error != null) {
        homeItem(key = "partialError", contentType = "error", control = true) { _, focus ->
            ErrorPane(
                message = stringResource(R.string.home_partial_error),
                onRetry = retry,
                modifier = Modifier.height(200.dp),
                retryModifier = focus.modifier(focus.slots("partialError").single(), opensRail = true),
                requestFocusOnEntry = false
            )
        }
    }

    if (showLayoutHint) {
        homeItem(key = "layoutHint", contentType = "hint", control = true) { _, focus ->
            HomeLayoutHint(onOpenSettings, focus.modifier(focus.slots("layoutHint").single()))
        }
    }

    if (state.pins.isNotEmpty()) {
        homeItem(key = HomeSection.PINNED.key, contentType = "shelf", items = state.pinned) { index, focus ->
            MotionShelf(
                animate = index in motionWindow,
                title = stringResource(R.string.home_row_pinned),
                items = state.pinned,
                showLoading = state.loading,
                serverUrl = serverUrl,
                focus = focus,
                row = HomeSection.PINNED.key,
                onLongPress = { item -> actions.albumMenu(item) },
                onOpen = { item, _ -> (item as? CollectionItem)?.let(actions.onOpenCollection) }
            )
        }
    }

    if (quickAccessItems.isNotEmpty()) {
        homeItem(key = "quickAccess", contentType = "quickAccess", items = quickAccessItems) { _, focus ->
            QuickAccessGrid(
                items = quickAccessItems,
                serverUrl = serverUrl,
                atmosAlbumIds = atmosAlbumIds,
                slots = focus.slots("quickAccess"),
                focus = focus,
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
        homeItem(key = "shelf_recent_played", contentType = "shelf", items = state.recentlyPlayed) { index, focus ->
            MotionShelf(
                animate = index in motionWindow,
                title = stringResource(R.string.home_row_recently_played),
                items = state.recentlyPlayed,
                showLoading = state.loading,
                serverUrl = serverUrl,
                focus = focus,
                row = "shelf_recent_played",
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
        homeItem(key = "shelf_recent_artists", contentType = "shelf", items = state.recentArtists) { index, focus ->
            MotionShelf(
                animate = index in motionWindow,
                title = stringResource(R.string.home_row_recent_artists),
                items = state.recentArtists,
                showLoading = state.loading,
                serverUrl = serverUrl,
                focus = focus,
                row = "shelf_recent_artists",
                onOpen = { item, _ -> (item as? Artist)?.let(actions.onOpenArtist) }
            )
        }
    }
    homeItem(key = "shelf_recent_albums", contentType = "shelf", items = state.recentAlbums) { index, focus ->
        MotionShelf(
            animate = index in motionWindow,
            title = stringResource(R.string.home_row_recent_albums),
            items = state.recentAlbums,
            showLoading = state.loading,
            serverUrl = serverUrl,
            focus = focus,
                row = "shelf_recent_albums",
            onLongPress = { actions.albumMenu(it) },
            onOpen = { item, _ -> (item as? CollectionItem)?.let(actions.onOpenCollection) }
        )
    }
    homeItem(key = "shelf_atmos", contentType = "shelf", items = state.atmosAlbums) { index, focus ->
        MotionShelf(
            animate = index in motionWindow,
            title = stringResource(R.string.home_row_atmos),
            items = state.atmosAlbums,
            showLoading = state.loading,
            serverUrl = serverUrl,
            focus = focus,
                row = "shelf_atmos",
            badgeFor = { "ATMOS" },
            onLongPress = { actions.albumMenu(it) },
            onOpen = { item, _ -> (item as? CollectionItem)?.let(actions.onOpenCollection) }
        )
    }
    homeItem(key = "shelf_artists", contentType = "shelf", items = state.artists) { index, focus ->
        MotionShelf(
            animate = index in motionWindow,
            title = stringResource(R.string.home_row_artists),
            items = state.artists,
            showLoading = state.loading,
            serverUrl = serverUrl,
            focus = focus,
                row = "shelf_artists",
            onOpen = { item, _ -> (item as? Artist)?.let(actions.onOpenArtist) }
        )
    }
    if (!state.playlists.isNullOrEmpty()) {
        homeItem(key = "shelf_playlists", contentType = "shelf", items = state.playlists) { index, focus ->
            MotionShelf(
                animate = index in motionWindow,
                title = stringResource(R.string.home_row_playlists),
                items = state.playlists,
                showLoading = state.loading,
                serverUrl = serverUrl,
                focus = focus,
                row = "shelf_playlists",
                onLongPress = { actions.albumMenu(it) },
                onOpen = { item, _ -> (item as? CollectionItem)?.let(actions.onOpenCollection) }
            )
        }
    }
    homeItem(key = "bottomSpacer", contentType = "spacer") { _, _ ->
        Spacer(Modifier.height(140.dp)) // clear of the now-playing bar
    }
}
