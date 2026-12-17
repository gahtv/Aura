@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.hans.aura.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.hans.aura.AuraApp
import com.hans.aura.data.SmartPlaylists
import com.hans.aura.data.SourceQueries
import com.hans.aura.model.Artist
import com.hans.aura.model.CollectionItem
import com.hans.aura.model.Track
import com.hans.aura.ui.common.ContextMenuHost
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.LocalDestinationActive
import com.hans.aura.ui.nav.Screen
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.smart.rememberSmartPlaylists
import com.hans.aura.ui.smart.smartPlaylistMenu

/**
 * Whole-library views: Artists, Albums, Tracks, Playlists.
 *
 * Layout and focus only — paging, the sort/filter axes and the cache keys live
 * in [LibraryViewModel], toolbar controls in [LibraryToolbar.kt], and grid/list
 * rendering in [LibraryContent.kt].
 */
@Composable
internal fun LibraryScreen(
    app: AuraApp,
    kind: String, // "Artists" | "Albums" | "Tracks" | "Playlists"
    player: PlayerConnection,
    refreshKey: Int = 0,
    onOpenCollection: (CollectionItem) -> Unit,
    onOpenArtist: (Artist) -> Unit,
    onSwitchCategory: (Screen) -> Unit = {},
    likedOnly: Boolean = false,
    onEditSmartPlaylist: (String) -> Unit = {},
    viewModel: LibraryViewModel = viewModel(
        key = "library:${if (likedOnly) "Liked" else kind}:${SourceQueries.session()?.userId ?: "anon"}",
        factory = viewModelFactory { initializer { LibraryViewModel(app, kind, likedOnly) } }
    )
) {
    val session = SourceQueries.session() ?: return
    val state by viewModel.state.collectAsState()
    val smartCapable = kind == "Playlists" && !likedOnly && app.container.source.id == "jellyfin"
    val smartPlaylists = rememberSmartPlaylists(app, enabled = smartCapable)
    val items = if (smartPlaylists.isEmpty() || (state.error != null && state.items.isEmpty())) state.items else {
        val favorites = if (state.sort == SortMode.RANDOM) emptyList()
        else state.items.takeWhile { (it as? com.hans.aura.model.Playlist)?.isFavorite == true }
        favorites + smartPlaylists + state.items.drop(favorites.size)
    }
    val hasMoreItems = state.items.size < state.total
    val tracks = items.filterIsInstance<Track>()
    val current by player.current.collectAsState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(refreshKey) { viewModel.onRefreshKey(refreshKey) }
    LaunchedEffect(viewModel) { viewModel.refreshIfEvicted() }
    val libraryRevision by SourceQueries.libraryRevisions().collectAsState(initial = SourceQueries.libraryRevision())
    LaunchedEffect(libraryRevision, state.initialized, state.loading) { viewModel.onLibraryRevision(libraryRevision) }

    var azOpen by remember { mutableStateOf(false) }

    val gridState = key(state.jumpTick) { rememberLazyGridState() }
    val listState = key(state.jumpTick) { rememberLazyListState() }
    val motionWindow = com.hans.aura.ui.common.rememberGridMotionWindow(gridState, columns = 5)
    val nearGridEnd by remember(gridState) {
        derivedStateOf {
            val info = gridState.layoutInfo
            (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - 10
        }
    }
    val nearListEnd by remember(listState) {
        derivedStateOf {
            val info = listState.layoutInfo
            (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - 10
        }
    }
    val nearEnd = if (kind == "Tracks") nearListEnd else nearGridEnd
    val canLoadNextPage =
        state.initialized && state.items.isNotEmpty() && hasMoreItems && !state.loading && state.error == null
    LaunchedEffect(viewModel, state.cacheKey, state.jumpTick, items.size, nearEnd, canLoadNextPage) {
        if (nearEnd && canLoadNextPage) viewModel.loadNextPage()
    }
    val viewportKey = state.jumpTick to state.cacheKey
    val loading = items.isEmpty() && state.error == null && (!state.initialized || state.loading)
    val retry = state.error != null
    val categories = if (likedOnly) emptyList() else LibraryCategories
    val sorts = sortModesFor(kind)
    val showAtmos = state.atmosCapable && !com.hans.aura.data.AtmosFilter.on
    val toolbar = buildList {
        if (showAtmos) add("atmos")
        sorts.forEach { add(sortKey(it)) }
        if (smartCapable) add(NewSmart)
        if (state.azCapable) add(AzToggle)
    }
    val letters = if (azOpen) (listOf("All") + AZ_LETTERS).map(::letterKey) else emptyList()
    val content = remember(items, kind) {
        if (kind == "Tracks") tracks.map { listOf(browseItem(it.id), browseFavorite(it.id), browseOverflow(it.id)) }
        else items.map { browseItem(it.id) }.chunked(5)
    }
    val firstItem = content.firstOrNull()?.firstOrNull()
    val graph = remember(categories, toolbar, letters, content, retry, kind) {
        val headers = listOf(categories.map { tabKey(it.first) }, toolbar, letters).filter { it.isNotEmpty() }
        val rows = if (retry) content + listOf(listOf(BrowseRetry)) else content
        BrowseGraph(
            headers, rows,
            firstItem ?: if (retry) BrowseRetry else if (likedOnly) toolbar.first() else tabKey(kind),
            rail = true
        )
    }
    var menuOrigin by remember { mutableStateOf<FocusId?>(null) }
    val overlayOpen = ContextMenuHost.current != null || ContextMenuHost.pickerTracks != null
    val focus = rememberBrowseFocus(
        "library", graph, loading, firstItem ?: BrowseRetry.takeIf { retry }, covered = overlayOpen || menuOrigin != null
    )
    val active = LocalDestinationActive.current
    LaunchedEffect(overlayOpen, active, menuOrigin) {
        val origin = menuOrigin
        if (!overlayOpen && origin != null) {
            if (active) {
                val epoch = focus.runtime?.inputEpoch
                withFrameNanos { }
                if (epoch == focus.runtime?.inputEpoch) focus.runtime?.restoreFromModal(origin)
            }
            menuOrigin = null
        }
    }
    fun trackMenu(track: Track, key: String) {
        menuOrigin = focus.id(key)
        ContextMenuHost.open(
            com.hans.aura.ui.common.ContextMenus.forTrack(
                app, player, scope, track, onOpenArtist = onOpenArtist, onOpenCollection = onOpenCollection
            )
        )
    }
    fun albumMenu(item: CollectionItem) {
        menuOrigin = focus.id(browseItem(item.id))
        ContextMenuHost.open(
            if (SmartPlaylists.isSmart(item.id)) {
                smartPlaylistMenu(app, player, scope, item, onEditSmartPlaylist) {
                    val at = items.indexOfFirst { it.id == item.id }
                    val neighbour = items.getOrNull(at + 1) ?: items.getOrNull(at - 1)
                    menuOrigin = focus.id(neighbour?.let { browseItem(it.id) } ?: NewSmart)
                }
            } else {
                com.hans.aura.ui.common.ContextMenus.forAlbum(app, player, scope, item, onOpenArtist = onOpenArtist)
            }
        )
    }

    val indices = remember(items, kind, retry) {
        buildMap {
            items.forEachIndexed { index, item ->
                put(browseItem(item.id), index)
                if (kind == "Tracks") {
                    put(browseFavorite(item.id), index)
                    put(browseOverflow(item.id), index)
                }
            }
            if (retry && items.isNotEmpty()) put(BrowseRetry, items.size)
        }
    }
    focus.Materialize(indices) { if (kind == "Tracks") listState.scrollToItem(it) else gridState.scrollToItem(it) }

    var pending by remember { mutableStateOf<ViewportFocus?>(null) }
    fun focusNewViewport(anchor: String, fromLetters: Boolean = false) {
        val latest = viewModel.state.value
        pending = ViewportFocus(latest.jumpTick to latest.cacheKey, anchor, focus.runtime?.inputEpoch, fromLetters)
    }
    LaunchedEffect(pending, viewportKey, firstItem, loading, active) {
        val pick = pending ?: return@LaunchedEffect
        if (!active || pick.isFinished(viewportKey, focus.runtime?.inputEpoch, loading, firstItem)) {
            pending = null
        } else if (firstItem != null && focus.runtime?.actualTarget() == focus.id(pick.anchor)) {
            pending = null
            if (pick.fromLetters) azOpen = false
            focus.enter(firstItem)
        }
    }

    if (azOpen) {
        BackHandler(enabled = active && !overlayOpen) {
            pending = null
            azOpen = false
            focus.enter(AzToggle)
        }
    }

    Column(Modifier.fillMaxSize()) {
        LibraryHeader(
            likedOnly = likedOnly,
            kind = kind,
            categories = categories,
            focus = focus,
            onSwitchCategory = onSwitchCategory
        )
        LibrarySortBar(
            state = state,
            showAtmos = showAtmos,
            sorts = sorts,
            smartCapable = smartCapable,
            azOpen = azOpen,
            focus = focus,
            onToggleAtmos = { viewModel.toggleAtmos() },
            onSortClick = { mode ->
                viewModel.onSortClick(mode)
                focusNewViewport(sortKey(mode))
            },
            onEditSmartPlaylist = onEditSmartPlaylist,
            onToggleAz = {
                if (azOpen) pending = null
                azOpen = !azOpen
            }
        )
        if (azOpen) {
            LibraryLetterRail(
                selectedLetter = state.letter,
                focus = focus,
                onClearLetter = {
                    viewModel.clearLetter(null)
                    focusNewViewport(letterKey("All"), fromLetters = true)
                },
                onSelectLetter = { candidate ->
                    viewModel.selectLetter(candidate)
                    focusNewViewport(letterKey(candidate), fromLetters = true)
                }
            )
        }
        key(state.jumpTick) {
            Box(Modifier.fillMaxSize().weight(1f)) {
                LibraryViewport(
                    app = app,
                    session = session,
                    kind = kind,
                    state = state,
                    items = items,
                    tracks = tracks,
                    current = current,
                    hasMoreItems = hasMoreItems,
                    retry = retry,
                    listState = listState,
                    gridState = gridState,
                    motionWindow = motionWindow,
                    focus = focus,
                    player = player,
                    onRetry = { viewModel.retry() },
                    onLoadNextPage = { viewModel.loadNextPage() },
                    onOpenCollection = onOpenCollection,
                    onOpenArtist = onOpenArtist,
                    onTrackMenu = ::trackMenu,
                    onAlbumMenu = ::albumMenu
                )
            }
        }
    }
}
