@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.hans.aura.ui.home

import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.currentCompositeKeyHashCode
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.hans.aura.AuraApp
import com.hans.aura.data.AtmosFilter
import com.hans.aura.data.HomeSection
import com.hans.aura.data.SourceQueries
import com.hans.aura.model.Album
import com.hans.aura.model.Artist
import com.hans.aura.model.CollectionItem
import com.hans.aura.model.Genre
import com.hans.aura.model.MediaItem
import com.hans.aura.model.Playlist
import com.hans.aura.model.Track
import com.hans.aura.ui.common.ContextMenuHost
import com.hans.aura.ui.common.ContextMenus
import com.hans.aura.ui.common.ErrorPane
import com.hans.aura.ui.common.FocusKeeper
import com.hans.aura.ui.common.LocalArtworkSource
import com.hans.aura.ui.common.LocalDestinationActive
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.RestoreFocusOnBack
import com.hans.aura.ui.common.listMotionWindow
import com.hans.aura.ui.common.rememberAtmosAlbumIds
import com.hans.aura.ui.common.requestFocusOnFrame
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.AuraSpacing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal data class HomeRow(
    val key: String,
    val contentType: String,
    val items: List<MediaItem>?,
    val content: @Composable LazyItemScope.(Int, FocusKeeper) -> Unit
)

internal fun keepForHome(item: MediaItem): Boolean = AtmosFilter.keep(item)

internal fun collectionMenuTarget(item: MediaItem): CollectionItem? = item as? CollectionItem

/** Home's callbacks, bundled so the row assembly can live in its own file. */
internal class HomeActions(
    private val app: AuraApp,
    private val player: PlayerConnection,
    private val scope: CoroutineScope,
    val onOpenCollection: (CollectionItem) -> Unit,
    val onOpenArtist: (Artist) -> Unit,
    val onPlayTrack: (track: Track, queue: List<Track>, index: Int) -> Unit,
    val onItemFocused: (id: String, shelf: String) -> Unit
) {
    fun trackMenu(track: MediaItem) {
        if (track !is Track) return
        ContextMenuHost.open(
            ContextMenus.forTrack(
                app, player, scope, track,
                onOpenArtist = onOpenArtist, onOpenCollection = onOpenCollection
            )
        )
    }

    fun albumMenu(item: MediaItem, onUnpin: (() -> Unit)? = null) {
        val collection = collectionMenuTarget(item) ?: return
        ContextMenuHost.open(
            ContextMenus.forAlbum(
                app, player, scope, collection, onOpenArtist = onOpenArtist, onUnpin = onUnpin
            )
        )
    }

    fun openItem(item: MediaItem, shelfList: List<MediaItem>?, idx: Int) {
        when (item) {
            is Artist -> onOpenArtist(item)
            is Track -> {
                val queue = shelfList?.filterIsInstance<Track>() ?: listOf(item)
                val index = queue.indexOf(item).takeIf { it >= 0 } ?: idx.coerceAtLeast(0)
                onPlayTrack(item, queue, index)
            }
            is Album -> onOpenCollection(item)
            is Playlist -> onOpenCollection(item)
            is Genre -> onOpenCollection(item)
        }
    }
}

@Composable
fun HomeScreen(
    app: AuraApp,
    player: PlayerConnection,
    onOpenSearch: () -> Unit,
    onOpenCollection: (CollectionItem) -> Unit,
    onOpenArtist: (Artist) -> Unit,
    onPlayTrack: (track: Track, queue: List<Track>, index: Int) -> Unit,
    refreshKey: Int = 0,
    focusTick: Int = 0,
    onOpenSettings: () -> Unit = {},
    viewModel: HomeViewModel = viewModel(
        key = "home:${SourceQueries.session()?.userId ?: "anon"}",
        factory = viewModelFactory { initializer { HomeViewModel(app) } }
    )
) {
    val session = SourceQueries.session() ?: return
    val serverUrl = session.serverUrl
    val state by viewModel.state.collectAsState()
    // A customized Home with nothing left to draw says so instead of staying blank.
    val showLayoutHint = !state.loading && state.error == null && state.layout.hidden.isNotEmpty() &&
        state.layout.rows.none { row -> state.items(row).orEmpty().any(::keepForHome) }
    ReportDrawnWhen { !state.allShelvesEmpty || state.error != null || showLayoutHint }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val atmosAlbumIds = rememberAtmosAlbumIds(session.userId)

    LaunchedEffect(refreshKey) { viewModel.onRefreshKey(refreshKey) }

    val quickAccessItems = remember(state) {
        if (state.layout.shows(HomeSection.QUICK_ACCESS)) state.quickAccess.filter(::keepForHome) else emptyList()
    }
    val itemsById = remember(state) {
        buildMap {
            // quickAccess included: a focused quick tile must drive the hero
            // preview exactly like a focused shelf card does.
            listOf(
                state.pinned,
                state.recentlyPlayed,
                state.recentArtists,
                state.recentAlbums,
                state.atmosAlbums,
                state.artists,
                state.playlists,
                state.quickAccess
            ).forEach { list ->
                list?.forEach { put(it.id, it) }
            }
        }
    }
    val contentFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    val coordinated = LocalFocusRuntime.current != null
    val active = LocalDestinationActive.current
    var enteredContent by remember { mutableStateOf(false) }
    val entryReady = showLayoutHint || quickAccessItems.isNotEmpty() ||
        itemsById.values.any(::keepForHome)
    LaunchedEffect(coordinated, active, entryReady, enteredContent) {
        if (coordinated && active && entryReady && !enteredContent) {
            withFrameNanos { }
            if (!enteredContent) contentFocus.requestFocus()
        }
    }
    val focusKeepers = remember { mutableMapOf<String, FocusKeeper>() }
    fun keeperForShelf(key: String) = focusKeepers.getOrPut(key) { FocusKeeper() }
    var savedCardId by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    var savedShelfKey by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val actions = HomeActions(
        app, player, scope,
        onOpenCollection = onOpenCollection,
        onOpenArtist = onOpenArtist,
        onPlayTrack = onPlayTrack,
        onItemFocused = { id, shelf ->
            savedCardId = id
            savedShelfKey = shelf
        }
    )
    // The row that held focus can be hidden, or lose its last pin, while Home is
    // in the background: start over from the top instead of chasing it.
    val savedRowRemoved = savedShelfKey?.let(HomeSection::of)?.let { row ->
        !state.layout.shows(row) || (row == HomeSection.PINNED && state.pins.isEmpty())
    } == true
    val focusedCardId = savedCardId.takeUnless { savedRowRemoved }
    val focusedShelfKey = savedShelfKey.takeUnless { savedRowRemoved }
    // The hero belongs to the top row: quick access, unless the layout puts another first.
    val heroRow = state.layout.rows.firstOrNull { row ->
        row == HomeSection.QUICK_ACCESS || state.items(row).orEmpty().any(::keepForHome)
    }
    val activePreview = focusedCardId?.removePrefix("qa:")?.let(itemsById::get)
        ?: if (heroRow == null || heroRow == HomeSection.QUICK_ACCESS) {
            quickAccessItems.firstOrNull() ?: state.recentAlbums?.firstOrNull()
        } else {
            state.items(heroRow)?.firstOrNull(::keepForHome)
        }
    val listState = rememberLazyListState()
    LaunchedEffect(savedRowRemoved) {
        if (!savedRowRemoved) return@LaunchedEffect
        listState.scrollToItem(0)
        savedCardId = null
        savedShelfKey = null
    }
    val motionWindow by remember(listState) {
        derivedStateOf { listMotionWindow(listState.layoutInfo) }
    }
    // The hero showcases only while quick access (or whichever row the layout
    // puts on top) holds focus, or nothing has been focused yet. Selecting the
    // home-screen rows collapses it upward and fades it out; highlighting any
    // quick tile brings it right back.
    val heroShown = state.layout.shows(HomeSection.HERO) &&
        (focusedShelfKey == null || focusedShelfKey == heroRow?.key)
    val artworkSource = LocalArtworkSource.current
    val heroToken = currentCompositeKeyHashCode

    /** Unpinning removes the focused card: hand focus over first, or it falls to the rail. */
    fun leavePinnedCard(id: String) {
        fun claim(row: HomeSection, item: MediaItem): Boolean {
            val focusId = if (row == HomeSection.QUICK_ACCESS) "qa:${item.id}" else item.id
            return try {
                keeperForShelf(row.key).requesterFor(focusId).requestFocus()
            } catch (_: IllegalStateException) {
                false
            }
        }
        val pinned = state.pinned.orEmpty()
        val index = pinned.indexOfFirst { it.id == id }
        val neighbours = listOfNotNull(pinned.getOrNull(index + 1), pinned.getOrNull(index - 1))
        if (neighbours.any { claim(HomeSection.PINNED, it) }) return
        val rows = state.layout.rows
        val at = rows.indexOf(HomeSection.PINNED)
        val nearest = rows.drop(at + 1) + rows.take(at).reversed()
        if (nearest.any { row -> state.items(row).orEmpty().filter(::keepForHome).any { claim(row, it) } }) return
        scope.launch { contentFocus.requestFocusOnFrame() }
    }

    Column(
        Modifier
            .fillMaxSize()
            .padding(top = AuraSpacing.xs)
            .focusRequester(contentFocus)
            .focusRestorer()
            .then(if (coordinated) {
                Modifier.onFocusChanged { if (it.hasFocus) enteredContent = true }.focusGroup()
            } else Modifier)
    ) {
        if (!state.loading && state.error != null && state.allShelvesEmpty) {
            ErrorPane(
                message = "Couldn't load from server",
                detail = state.error,
                onRetry = { viewModel.retry() }
            )
            return@Column
        }

        val available = homeRowList(
            state = state,
            showLayoutHint = showLayoutHint,
            quickAccessItems = quickAccessItems,
            atmosAlbumIds = atmosAlbumIds,
            serverUrl = serverUrl,
            motionWindow = motionWindow,
            artworkSource = artworkSource,
            heroShown = heroShown,
            activePreview = activePreview,
            heroToken = heroToken,
            actions = actions,
            leavePinnedCard = ::leavePinnedCard,
            onOpenSettings = onOpenSettings,
            retry = { viewModel.retry() }
        )
        // The layout decides which sections stay and in what order; the error and
        // hint rows lead and the spacer closes the list whatever it says.
        val sections = available.filter { HomeSection.of(it.key) != null }.associateBy { it.key }
        val rows = available.filter { it.key !in sections && it.key != "bottomSpacer" } +
            state.layout.rows.mapNotNull { sections[it.key] } +
            available.filter { it.key == "bottomSpacer" }
        val savedCardAvailable = rows.firstOrNull { it.key == focusedShelfKey }?.items.orEmpty()
            .any { it.id == focusedCardId?.removePrefix("qa:") && keepForHome(it) }
        val shelfReady = homeShelfReady(focusTick, listState, rows.map { it.key }, focusedShelfKey,
            savedCardAvailable, layoutKey = state.layout.rows
                .filter { it != HomeSection.PINNED || state.pins.isNotEmpty() }.joinToString(",") { it.key })
        RestoreFocusOnBack(focusTick, contentFocus, focusedCardId, focusedShelfKey?.let { keeperForShelf(it) },
            ready = !savedRowRemoved &&
                (showLayoutHint || quickAccessItems.isNotEmpty() || itemsById.values.any { keepForHome(it) }) &&
                (focusedCardId == null || (savedCardAvailable && shelfReady) ||
                    (!savedCardAvailable && !state.loading)),
            cancelled = !state.loading && !showLayoutHint && quickAccessItems.isEmpty() &&
                itemsById.values.none { keepForHome(it) })
        // Hero, pinned to the very top while quick access holds focus. A
        // structural pin, not scroll choreography: inside the LazyColumn it
        // fought bring-into-view races and could end up mid-viewport. When the
        // user selects the home-screen rows it collapses upward (reads as
        // scrolling away with the grid) and the rows get the full height;
        // highlighting any quick tile expands it right back. No scroll effect
        // is needed: the grid is the list's first item, so bring-into-view
        // lands the list at the top by itself.
        AnimatedVisibility(
            visible = heroShown,
            enter = expandVertically(
                animationSpec = AuraMotion.scheme.defaultSpatialSpec(),
                expandFrom = Alignment.Top
            ) + fadeIn(AuraMotion.scheme.defaultEffectsSpec()),
            exit = shrinkVertically(
                animationSpec = AuraMotion.scheme.defaultSpatialSpec(),
                shrinkTowards = Alignment.Top
            ) + fadeOut(AuraMotion.scheme.defaultEffectsSpec())
        ) {
            Column {
                if (activePreview != null) {
                    HomeLivePreviewHero(
                        item = activePreview,
                        serverUrl = serverUrl,
                        isAtmos = activePreview.id in atmosAlbumIds || (activePreview as? Track)?.albumId in atmosAlbumIds,
                        shareArtwork = artworkSource?.value == heroToken
                    )
                    Spacer(Modifier.height(AuraSpacing.md))
                }
            }
        }
        KeepHomeAtTop(listState, rows.map { it.key }, untouched = focusedShelfKey == null)
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            itemsIndexed(rows, key = { _, row -> row.key }, contentType = { _, row -> row.contentType }) { index, row ->
                row.content(this, index, keeperForShelf(row.key))
            }
        }
    }
}
