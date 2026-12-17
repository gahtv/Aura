package com.hans.aura.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.hans.aura.AuraApp
import com.hans.aura.R
import com.hans.aura.data.CatalogHit
import com.hans.aura.model.Album
import com.hans.aura.model.Artist
import com.hans.aura.model.CollectionItem
import com.hans.aura.model.MediaItem
import com.hans.aura.model.Playlist
import com.hans.aura.model.Track
import com.hans.aura.ui.common.ArtworkCard
import com.hans.aura.ui.common.ContextMenuHost
import com.hans.aura.ui.common.ContextMenus
import com.hans.aura.ui.common.ErrorPane
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.FocusMaterializer
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.LocalFocusScope
import com.hans.aura.ui.common.RegionId
import com.hans.aura.ui.common.resolve
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary
import kotlinx.coroutines.CoroutineScope

@Composable
internal fun SearchResultsColumn(
    app: AuraApp,
    player: PlayerConnection,
    scope: CoroutineScope,
    serverUrl: String,
    query: String,
    state: SearchUiState,
    showError: Boolean,
    showNoResults: Boolean,
    shownArtists: List<Artist>?,
    shownAlbums: List<MediaItem>?,
    shownTracks: List<Track>?,
    atmosAlbumIds: Set<String>,
    canImportCatalog: Boolean,
    graph: SearchFocusGraph,
    onRetry: () -> Unit,
    onResultFocused: (RegionId, String) -> Unit,
    onMenuOrigin: (FocusId) -> Unit,
    onOpenCollection: (CollectionItem) -> Unit,
    onOpenArtist: (Artist) -> Unit,
    onImportCatalogAlbum: (CatalogHit) -> Unit
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        when {
            showError -> ErrorPane(
                message = stringResource(R.string.error_load),
                detail = state.error?.resolve(),
                retryModifier = Modifier.searchTarget(graph.errorRetryId),
                requestFocusOnEntry = false,
                onRetry = onRetry
            )
            showNoResults -> Text(
                stringResource(R.string.search_no_results, query),
                color = TextSecondary,
                fontSize = 15.sp,
                modifier = Modifier.padding(horizontal = 56.dp, vertical = 8.dp)
            )
        }

        SearchResultShelf(
            title = stringResource(R.string.kinds_artists),
            region = SearchArtistsRegion,
            rawItems = state.artists,
            shown = shownArtists,
            serverUrl = serverUrl,
            idFor = graph::artistId,
            onFocused = { id -> onResultFocused(SearchArtistsRegion, id) },
            onOpen = { item, _ -> (item as? Artist)?.let(onOpenArtist) }
        )

        SearchResultShelf(
            title = stringResource(R.string.search_albums_playlists),
            region = SearchAlbumsRegion,
            rawItems = state.albums,
            shown = shownAlbums,
            serverUrl = serverUrl,
            idFor = graph::albumId,
            badgeFor = { if (it is Album && it.id in atmosAlbumIds) "ATMOS" else null },
            onFocused = { id -> onResultFocused(SearchAlbumsRegion, id) },
            onLongPress = { item ->
                if (item is Album || item is Playlist) {
                    onMenuOrigin(graph.albumId(item.id))
                    ContextMenuHost.open(
                        ContextMenus.forAlbum(
                            app, player, scope, item, onOpenArtist = onOpenArtist
                        )
                    )
                }
            },
            onOpen = { item, _ -> (item as? CollectionItem)?.let(onOpenCollection) }
        )

        SearchResultShelf(
            title = stringResource(R.string.kinds_tracks),
            region = SearchTracksRegion,
            rawItems = state.tracks,
            shown = shownTracks,
            serverUrl = serverUrl,
            idFor = graph::trackId,
            showLoading = false,
            badgeFor = { track ->
                if ((track as? Track)?.albumId?.let { it in atmosAlbumIds } == true) "ATMOS" else null
            },
            onFocused = { id -> onResultFocused(SearchTracksRegion, id) },
            onLongPress = { item ->
                (item as? Track)?.let { track ->
                    onMenuOrigin(graph.trackId(track.id))
                    ContextMenuHost.open(
                        ContextMenus.forTrack(
                            app, player, scope, track,
                            onOpenArtist = onOpenArtist, onOpenCollection = onOpenCollection
                        )
                    )
                }
            },
            onOpen = { _, idx ->
                shownTracks?.let { list ->
                    if (list.isNotEmpty()) {
                        player.playQueue(list, idx.coerceIn(0, list.lastIndex), resume = true)
                    }
                }
            }
        )

        if (canImportCatalog) {
            CatalogShelf(
                hits = state.catalog.hits,
                serverUrl = serverUrl,
                imports = state.catalog.imports,
                onImport = onImportCatalogAlbum,
                error = state.catalog.error,
                rowModifier = { hit, actionable ->
                    if (actionable) {
                        Modifier
                            .searchTarget(graph.catalogId(hit.id))
                            .onFocusChanged {
                                if (it.isFocused) {
                                    onResultFocused(SearchCatalogRegion, hit.id)
                                }
                            }
                    } else Modifier
                }
            )
        }

        Spacer(Modifier.height(120.dp)) // clear of the now-playing bar
    }
}

@Composable
private fun SearchResultShelf(
    title: String,
    region: RegionId,
    rawItems: List<MediaItem>?,
    shown: List<MediaItem>?,
    serverUrl: String,
    idFor: (String) -> FocusId,
    showLoading: Boolean = true,
    badgeFor: ((MediaItem) -> String?)? = null,
    onFocused: (String) -> Unit,
    onLongPress: ((MediaItem) -> Unit)? = null,
    onOpen: (MediaItem, Int) -> Unit
) {
    val listState = rememberLazyListState()
    val runtime = LocalFocusRuntime.current
    val focusScope = LocalFocusScope.current
    if (runtime != null && focusScope != null) {
        FocusMaterializer(runtime, focusScope, region) { key ->
            val index = shown?.indexOfFirst { it.id == key.value } ?: -1
            if (index >= 0) listState.scrollToItem(index)
        }
    }
    when {
        rawItems == null -> {
            if (showLoading) {
                Text(
                    "$title \u2026",
                    color = TextSecondary,
                    fontSize = AuraTypography.bodySmall,
                    modifier = Modifier.padding(horizontal = AuraSpacing.screenHorizontal)
                )
                Spacer(Modifier.height(AuraSpacing.md))
            }
        }
        shown.isNullOrEmpty() -> Unit
        else -> {
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall,
                color = TextPrimary,
                modifier = Modifier.padding(horizontal = AuraSpacing.screenHorizontal)
            )
            Spacer(Modifier.height(AuraSpacing.sm))
            LazyRow(
                state = listState,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(
                    horizontal = AuraSizes.shelfEdgeSpacer,
                    vertical = AuraMotion.artworkFocusInset(AuraSizes.shelfCardWidth)
                ),
                horizontalArrangement = Arrangement.spacedBy(AuraSpacing.md)
            ) {
                itemsIndexed(
                    items = shown,
                    key = { _, item -> item.id },
                    contentType = { _, item -> item::class }
                ) { idx, item ->
                    val boundary = if (idx == shown.lastIndex) {
                        Modifier.focusProperties { right = FocusRequester.Cancel }
                    } else Modifier
                    ArtworkCard(
                        item = item,
                        serverUrl = serverUrl,
                        size = AuraSizes.shelfCardWidth,
                        badge = badgeFor?.invoke(item),
                        onFocused = onFocused,
                        modifier = boundary.searchTarget(idFor(item.id)),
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
