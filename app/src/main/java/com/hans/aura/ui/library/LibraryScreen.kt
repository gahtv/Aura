@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.hans.aura.ui.library

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.res.pluralStringResource
import com.hans.aura.ui.common.resolve
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.tv.material3.MaterialTheme
import com.hans.aura.AuraApp
import com.hans.aura.R
import com.hans.aura.data.SmartPlaylists
import com.hans.aura.data.SourceQueries
import com.hans.aura.model.Artist
import com.hans.aura.model.CollectionItem
import com.hans.aura.model.Track
import com.hans.aura.ui.common.ArtworkCard
import com.hans.aura.ui.common.AuraLoadingIndicator
import com.hans.aura.ui.common.ContextMenuHost
import com.hans.aura.ui.common.ErrorPane
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.LocalDestinationActive
import com.hans.aura.ui.common.TrackRow
import com.hans.aura.ui.common.filterPillShape
import com.hans.aura.ui.nav.Screen
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.smart.SmartCover
import com.hans.aura.ui.smart.rememberSmartPlaylists
import com.hans.aura.ui.smart.smartPlaylistMenu
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary

/**
 * Whole-library views: Artists, Albums, Tracks, Playlists.
 *
 * Layout and focus only — paging, the sort/filter axes and the cache keys live
 * in [LibraryViewModel], so navigating to a detail screen and pressing BACK
 * restores the exact loaded pages, sort and filters.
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
        // The tabs share a ViewModel store within the signed-in session.
        key = "library:${if (likedOnly) "Liked" else kind}:${SourceQueries.session()?.userId ?: "anon"}",
        factory = viewModelFactory { initializer { LibraryViewModel(app, kind, likedOnly) } }
    )
) {
    val session = SourceQueries.session() ?: return
    val state by viewModel.state.collectAsState()
    val smartCapable = kind == "Playlists" && !likedOnly && app.container.source.id == "jellyfin"
    val smartPlaylists = rememberSmartPlaylists(app, enabled = smartCapable)
    // Smart playlists come after the favorites and before the rest; sorting and paging concern
    // only the server's own. A card toggled here moves when the list is read again. A server
    // error with nothing loaded keeps its error pane.
    val items = if (smartPlaylists.isEmpty() || (state.error != null && state.items.isEmpty())) state.items else {
        val favorites = if (state.sort == SortMode.RANDOM) emptyList()
            else state.items.takeWhile { (it as? com.hans.aura.model.Playlist)?.isFavorite == true }
        favorites + smartPlaylists + state.items.drop(favorites.size)
    }
    val hasMoreItems = state.items.size < state.total
    val tracks = items.filterIsInstance<Track>()
    val current by player.current.collectAsState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    LaunchedEffect(refreshKey) { viewModel.onRefreshKey(refreshKey) }
    LaunchedEffect(viewModel) { viewModel.refreshIfEvicted() }
    val libraryRevision by SourceQueries.libraryRevisions().collectAsState(initial = SourceQueries.libraryRevision())
    LaunchedEffect(libraryRevision, state.initialized, state.loading) { viewModel.onLibraryRevision(libraryRevision) }

    var azOpen by remember { mutableStateOf(false) }

    val gridState = key(state.jumpTick) { rememberLazyGridState() }
    val listState = key(state.jumpTick) { rememberLazyListState() }
    // Covers animate only inside the visible rows plus two below, and only once
    // the grid has been still for a moment: a fling must not start (and then
    // immediately drop) a decoder per row it flies past. The process-wide
    // budget still caps the whole app at three.
    val motionWindow = com.hans.aura.ui.common.rememberGridMotionWindow(
        gridState, columns = 5
    )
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
        BrowseGraph(headers, rows, firstItem ?: if (retry) BrowseRetry else
            if (likedOnly) toolbar.first() else tabKey(kind), rail = true)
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
        ContextMenuHost.open(com.hans.aura.ui.common.ContextMenus.forTrack(
            app, player, scope, track, onOpenArtist = onOpenArtist, onOpenCollection = onOpenCollection
        ))
    }
    fun albumMenu(item: CollectionItem) {
        menuOrigin = focus.id(browseItem(item.id))
        ContextMenuHost.open(if (SmartPlaylists.isSmart(item.id)) {
            smartPlaylistMenu(app, player, scope, item, onEditSmartPlaylist) {
                // The card goes away: return to a neighbour, or to New smart playlist, never the rail.
                val at = items.indexOfFirst { it.id == item.id }
                val neighbour = items.getOrNull(at + 1) ?: items.getOrNull(at - 1)
                menuOrigin = focus.id(neighbour?.let { browseItem(it.id) } ?: NewSmart)
            }
        } else {
            com.hans.aura.ui.common.ContextMenus.forAlbum(app, player, scope, item, onOpenArtist = onOpenArtist)
        })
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
        androidx.activity.compose.BackHandler(enabled = active && !overlayOpen) {
            pending = null
            azOpen = false
            focus.enter(AzToggle)
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (likedOnly) {
            androidx.tv.material3.Text(
                stringResource(R.string.library_liked_title),
                modifier = Modifier.padding(start = 32.dp, top = 24.dp, bottom = 8.dp),
                style = androidx.tv.material3.MaterialTheme.typography.headlineLarge,
                color = TextPrimary
            )
        } else {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 32.dp, end = 32.dp, top = 24.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                categories.forEach { (category, label, screen) ->
                    SortPill(
                        label = stringResource(label),
                        selected = kind == category,
                        modifier = focus.target(tabKey(category)),
                        onClick = { onSwitchCategory(screen) }
                    )
                }
            }
        }
        // Sort pills: UP from the grid reaches them; the ACTIVE pill toggles
        // its direction on click (Random has no direction).
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 32.dp, end = 32.dp, top = 4.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // "Only Atmos" icon pill: Albums + Tracks. Hidden while the Settings
            // preference is on, because that already filters everything.
            if (showAtmos) {
                com.hans.aura.ui.common.AtmosFilterPill(
                    selected = state.atmosView,
                    modifier = focus.target("atmos"),
                    onClick = { viewModel.toggleAtmos() }
                )
                Spacer(Modifier.width(12.dp))
            }
            sorts.forEach { mode ->
                val active = mode == state.sort
                SortPill(
                    label = stringResource(mode.label),
                    trailingIcon = if (active && mode != SortMode.RANDOM) {
                        if (state.desc) com.hans.aura.R.drawable.ic_arrow_drop_down
                        else com.hans.aura.R.drawable.ic_arrow_drop_up
                    } else null,
                    selected = active,
                    modifier = focus.target(sortKey(mode)),
                    onClick = {
                        viewModel.onSortClick(mode)
                        focusNewViewport(sortKey(mode))
                    }
                )
            }
            if (smartCapable) {
                SortPill(
                    label = stringResource(R.string.smart_new),
                    selected = false,
                    modifier = focus.target(NewSmart),
                    leadingIcon = R.drawable.ic_playlist_add,
                    onClick = { onEditSmartPlaylist("") }
                )
            }
            // A-Z jump pill: only where the grid is alphabetical (Albums/Artists).
            if (state.azCapable) {
                SortPill(
                    label = state.letter?.let { "A\u2013Z \u00B7 $it" } ?: "A\u2013Z",
                    selected = azOpen || state.letter != null,
                    modifier = focus.target(AzToggle),
                    onClick = {
                        if (azOpen) pending = null
                        azOpen = !azOpen
                    }
                )
            }
        }
        // Letter rail: an inline strip above the grid (no overlay, so the grid
        // keeps its scroll and focus restore). UP from the grid reaches the
        // pills, UP again the rail; BACK closes the rail without leaving the tab.
        if (azOpen) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 32.dp, end = 32.dp, bottom = 6.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // "All" clears the letter without leaving the tab, so backing out
                // of a jump is one press instead of leaving the rail open.
                LetterChip(
                    label = stringResource(R.string.library_all_letters),
                    selected = state.letter == null,
                    modifier = focus.target(letterKey("All")),
                    onClick = {
                        viewModel.clearLetter(null)
                        focusNewViewport(letterKey("All"), fromLetters = true)
                    }
                )
                AZ_LETTERS.forEach { candidate ->
                    LetterChip(
                        label = candidate,
                        selected = candidate == state.letter,
                        modifier = focus.target(letterKey(candidate)),
                        onClick = {
                            // A-Z only means anything on SortName, so the jump
                            // pins the sort; the key changes and page 1 reloads.
                            viewModel.selectLetter(candidate)
                            focusNewViewport(letterKey(candidate), fromLetters = true)
                        }
                    )
                }
            }
            LaunchedEffect(Unit) { focus.enter(letterKey("All")) }
        }
        val viewport: @Composable BoxScope.() -> Unit = {
            when {
                state.error != null && items.isEmpty() -> ErrorPane(
                    message = stringResource(R.string.error_load),
                    detail = state.error?.resolve(),
                    onRetry = { viewModel.retry() },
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
                            onLongPress = { trackMenu(track, browseItem(track.id)) },
                            onOverflowClick = { trackMenu(track, browseOverflow(track.id)) },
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
                            SortPill(stringResource(R.string.action_retry), false, { viewModel.loadNextPage() }, focus.target(BrowseRetry))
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
                            // Only album covers have loops; and only the visible
                            // window asks. Earlier cards outrank later ones, so
                            // the budget keeps the top-left of the grid moving.
                            animate = kind == "Albums" && index in motionWindow,
                            motionPriority = -index,
                            onLongPress = if (kind != "Artists") {
                                (item as? CollectionItem)?.let { collection -> { albumMenu(collection) } }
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
                                SortPill(stringResource(R.string.action_retry), false, { viewModel.loadNextPage() }, focus.target(BrowseRetry))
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
        key(state.jumpTick) {
            Box(Modifier.fillMaxSize().weight(1f), content = viewport)
        }
    }
}

/** Focus key of the "New smart playlist" pill in the toolbar row. */
private const val NewSmart = "smart:new"

/** Sort pill: active = filled amber, focused = thick outline. Clicking the
 *  active pill (see call site) flips its direction. */
@Composable
internal fun SortPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: Int? = null,
    trailingIcon: Int? = null
) {
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val shape = filterPillShape(selected, focused)
    val fill by animateColorAsState(
        if (focused) AuraColors.FocusedFillSubtle else Color.Transparent,
        animationSpec = AuraMotion.scheme.fastEffectsSpec(),
        label = "sortPillFill"
    )
    Box(
        modifier
            .semantics { this.selected = selected }
            .clip(shape)
            .background(if (selected) colors.primary else fill)
            .border(
                width = AuraSizes.focusBorderLoud,
                color = if (focused) AuraColors.CursorRing else Color.Transparent,
                shape = shape
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 7.dp)
    ) {
        val content = if (selected) colors.onPrimary else colors.onSurface
        androidx.compose.foundation.layout.Row(
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
        ) {
            if (leadingIcon != null) {
                androidx.compose.material3.Icon(
                    painter = androidx.compose.ui.res.painterResource(leadingIcon),
                    contentDescription = null,
                    tint = content,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(6.dp))
            }
            androidx.tv.material3.Text(label, fontSize = 13.sp, color = content)
            if (trailingIcon != null) {
                Spacer(Modifier.width(2.dp))
                androidx.compose.material3.Icon(
                    painter = androidx.compose.ui.res.painterResource(trailingIcon),
                    contentDescription = null,
                    tint = content,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}

/** Category tabs: the untranslated name keys focus and selection, the resource is the label. */
private val LibraryCategories = listOf(
    Triple("Albums", R.string.kinds_albums, Screen.Albums),
    Triple("Artists", R.string.kinds_artists, Screen.Artists),
    Triple("Tracks", R.string.kinds_tracks, Screen.Tracks),
    Triple("Playlists", R.string.kinds_playlists, Screen.Playlists)
)
private const val AzToggle = "az"
private fun tabKey(label: String) = "tab:$label"
private fun sortKey(mode: SortMode) = "sort:${mode.name}"
private fun letterKey(letter: String) = "letter:$letter"
internal data class ViewportFocus(
    val viewport: Pair<Int, String>, val anchor: String, val epoch: Long?, val fromLetters: Boolean
) {
    fun isFinished(current: Pair<Int, String>, inputEpoch: Long?, loading: Boolean, first: String?) =
        viewport != current || epoch != inputEpoch || (!loading && first == null)
}

/**
 * One letter chip on the A-Z rail. Selected = filled amber (the jump in
 * effect), focused = bright 3dp ring, so the D-pad cursor is never ambiguous.
 * onFocusChanged comes BEFORE clickable or the flag never flips.
 */
@Composable
private fun LetterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var focused by remember { mutableStateOf(false) }
    val shape = AuraShapes.control
    Box(
        modifier
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .clip(shape)
            .background(
                when {
                    selected && focused -> androidx.compose.ui.graphics.Color(0x99E8A44C)
                    selected -> androidx.compose.ui.graphics.Color(0xFFE8A44C)
                    focused -> androidx.compose.ui.graphics.Color(0xFF3A322A)
                    else -> androidx.compose.ui.graphics.Color(0xFF1F1A16)
                }
            )
            .border(
                width = if (focused) 3.dp else 0.dp,
                color = if (focused) androidx.compose.ui.graphics.Color(0xFFF2EDE6)
                else androidx.compose.ui.graphics.Color.Transparent,
                shape = shape
            )
            .padding(horizontal = 13.dp, vertical = 8.dp)
    ) {
        androidx.tv.material3.Text(
            label,
            fontSize = 14.sp,
            color = if (selected) androidx.compose.ui.graphics.Color(0xFF191410) else TextPrimary
        )
    }
}
