package com.hans.aura.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hans.aura.AuraApp
import com.hans.aura.R
import com.hans.aura.data.SmartPlaylists
import com.hans.aura.data.SourceSessionSnapshot
import com.hans.aura.model.Artist
import com.hans.aura.model.CollectionItem
import com.hans.aura.model.MediaItem
import com.hans.aura.model.Track
import com.hans.aura.ui.common.ArtworkCard
import com.hans.aura.ui.common.AuraLoadingIndicator
import com.hans.aura.ui.common.ErrorPane
import com.hans.aura.ui.common.TrackRow
import com.hans.aura.ui.common.resolve
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.smart.SmartCover
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.TextSecondary
import kotlinx.coroutines.launch

@Composable
internal fun LibraryViewport(
    app: AuraApp,
    session: SourceSessionSnapshot,
    kind: String,
    state: LibraryUiState,
    items: List<MediaItem>,
    tracks: List<Track>,
    current: Track?,
    hasMoreItems: Boolean,
    retry: Boolean,
    listState: LazyListState,
    gridState: LazyGridState,
    motionWindow: Set<Int>,
    focus: BrowseFocus,
    player: PlayerConnection,
    onRetry: () -> Unit,
    onLoadNextPage: () -> Unit,
    onOpenCollection: (CollectionItem) -> Unit,
    onOpenArtist: (Artist) -> Unit,
    onTrackMenu: (Track, String) -> Unit,
    onAlbumMenu: (CollectionItem) -> Unit
) {
    when {
        state.error != null && items.isEmpty() -> ErrorPane(
            message = stringResource(R.string.error_load),
            detail = state.error.resolve(),
            onRetry = onRetry,
            retryModifier = focus.target(BrowseRetry)
        )
        (!state.initialized || state.loading) && items.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) {
            AuraLoadingIndicator(stringResource(R.string.library_loading))
        }
        items.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) {
            androidx.tv.material3.Text(
                stringResource(
                    when {
                        state.atmosEffective && state.likedOnly -> R.string.library_empty_liked_atmos
                        state.atmosEffective && kind == "Tracks" -> R.string.library_empty_atmos_tracks
                        state.atmosEffective -> R.string.library_empty_atmos_albums
                        state.likedOnly -> R.string.library_empty_liked
                        else -> R.string.library_empty
                    }
                ),
                color = TextSecondary, fontSize = 16.sp
            )
        }
        kind == "Tracks" -> LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp)
        ) {
            itemsIndexed(
                items = tracks,
                key = { _, track -> track.id },
                contentType = { _, _ -> "track" }
            ) { i, track ->
                TrackRow(
                    index = i + 1,
                    track = track,
                    isCurrent = track.id == current?.id,
                    atmos = track.albumId?.let { it in state.atmosAlbumIds } == true,
                    onClick = { player.playQueue(tracks, i, resume = true) },
                    contentModifier = focus.target(browseItem(track.id)),
                    favoriteModifier = focus.target(browseFavorite(track.id)),
                    overflowModifier = focus.target(browseOverflow(track.id)),
                    onLongPress = { onTrackMenu(track, browseItem(track.id)) },
                    onOverflowClick = { onTrackMenu(track, browseOverflow(track.id)) },
                    favorite = app.container.session.favorites.isFavorite(track),
                    onToggleFavorite = {
                        app.container.mutations.scope.launch {
                            app.container.media.toggleFavorite(track)
                        }
                    }
                )
            }
            item {
                Spacer(Modifier.height(60.dp))
                if (retry) {
                    SortPill(stringResource(R.string.action_retry), false, onLoadNextPage, focus.target(BrowseRetry))
                } else if (hasMoreItems && state.loading) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        AuraLoadingIndicator(stringResource(R.string.library_loading_more_tracks))
                    }
                } else if (!hasMoreItems) androidx.tv.material3.Text(
                    pluralStringResource(R.plurals.track_count, items.size, items.size),
                    color = TextSecondary, fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 24.dp)
                )
                Spacer(Modifier.height(120.dp))
            }
        }
        else -> LazyVerticalGrid(
            columns = GridCells.Fixed(5),
            state = gridState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                horizontal = 32.dp,
                vertical = AuraMotion.artworkFocusInset(210.dp)
            ),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            itemsIndexed(
                items = items,
                key = { _, item -> "${kind}_${item.id}" },
                contentType = { _, _ -> kind }
            ) { index, item ->
                ArtworkCard(
                    item = item,
                    serverUrl = session.serverUrl,
                    size = 210.dp,
                    badge = when {
                        kind == "Albums" && item.id in state.atmosAlbumIds -> "ATMOS"
                        SmartPlaylists.isSmart(item.id) -> stringResource(R.string.smart_badge)
                        else -> null
                    },
                    placeholder = if (SmartPlaylists.isSmart(item.id)) {
                        { SmartCover(app, item.id, session.serverUrl) }
                    } else null,
                    modifier = focus.target(browseItem(item.id)),
                    animate = kind == "Albums" && index in motionWindow,
                    motionPriority = -index,
                    onLongPress = if (kind != "Artists") {
                        (item as? CollectionItem)?.let { collection -> { onAlbumMenu(collection) } }
                    } else null,
                    favorite = if (kind != "Artists" && !SmartPlaylists.isSmart(item.id)) {
                        app.container.session.favorites.isFavorite(item)
                    } else null,
                    onToggleFavorite = if (kind != "Artists" && !SmartPlaylists.isSmart(item.id)) {
                        {
                            app.container.mutations.scope.launch {
                                app.container.media.toggleFavorite(item)
                            }
                        }
                    } else null
                ) {
                    when (kind) {
                        "Artists" -> (item as? Artist)?.let(onOpenArtist)
                        else -> (item as? CollectionItem)?.let(onOpenCollection)
                    }
                }
            }
            item(span = { GridItemSpan(5) }) {
                Column {
                    Spacer(Modifier.height(24.dp))
                    if (retry) {
                        SortPill(stringResource(R.string.action_retry), false, onLoadNextPage, focus.target(BrowseRetry))
                    } else if (hasMoreItems && state.loading) {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            AuraLoadingIndicator(stringResource(R.string.library_loading_more_items))
                        }
                    } else if (!hasMoreItems) androidx.tv.material3.Text(
                        pluralStringResource(
                            when (kind) {
                                "Artists" -> R.plurals.artist_count
                                "Playlists" -> R.plurals.playlist_count
                                else -> R.plurals.album_count
                            },
                            items.size,
                            items.size
                        ),
                        color = TextSecondary, fontSize = 12.sp
                    )
                    Spacer(Modifier.height(120.dp))
                }
            }
        }
    }
}
