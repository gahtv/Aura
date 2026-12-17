@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.hans.aura.ui.home

import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.focusable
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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.currentCompositeKeyHashCode
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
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
import com.hans.aura.ui.common.FocusMaterializer
import com.hans.aura.ui.common.FocusRecovery
import com.hans.aura.ui.common.LocalArtworkSource
import com.hans.aura.ui.common.LocalDestinationActive
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.LocalFocusScope
import androidx.tv.material3.Text
import com.hans.aura.ui.common.listMotionWindow
import com.hans.aura.ui.common.rememberAtmosAlbumIds
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.AuraSpacing
import kotlinx.coroutines.CoroutineScope
import androidx.compose.ui.res.stringResource
import com.hans.aura.R
import com.hans.aura.ui.common.resolve

internal data class HomeRow(
    val key: String,
    val contentType: String,
    val items: List<MediaItem>?,
    val control: Boolean,
    val content: @Composable LazyItemScope.(Int, HomeFocusBindings) -> Unit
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
    private val onPin: (String) -> Unit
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

    fun albumMenu(item: MediaItem) {
        val collection = collectionMenuTarget(item) ?: return
        ContextMenuHost.open(
            ContextMenus.forAlbum(
                app, player, scope, collection, onOpenArtist = onOpenArtist,
                onPin = { onPin(collection.id) }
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
    onOpenSettings: () -> Unit = {},
    focusSuspended: Boolean = false,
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
    val runtime = LocalFocusRuntime.current
    val focusScope = LocalFocusScope.current
    val active = LocalDestinationActive.current
    var savedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var focusedCardId by rememberSaveable { mutableStateOf<String?>(null) }
    var focusedShelfKey by rememberSaveable { mutableStateOf<String?>(null) }
    var savedColumn by rememberSaveable { mutableStateOf(0) }
    var savedOffset by rememberSaveable { mutableStateOf(0) }
    val layoutOrder = state.layout.rows.joinToString(",") { it.key }
    var savedLayoutOrder by rememberSaveable { mutableStateOf(layoutOrder) }
    var pinnedFromMenu by remember { mutableStateOf<String?>(null) }
    var contentReady by rememberSaveable { mutableStateOf(!state.loading) }
    val awaitingContent = runtime != null && state.loading && !contentReady
    val inputMode = LocalInputModeManager.current
    val windowActive = runtime?.isWindowActive == true
    val entryNeedsKeyboard = savedKey == null && inputMode.inputMode == InputMode.Touch
    LaunchedEffect(focusScope, active, windowActive, focusSuspended) {
        if (focusScope != null && active && windowActive && !focusSuspended && entryNeedsKeyboard) {
            inputMode.requestInputMode(InputMode.Keyboard)
        }
    }
    SideEffect { if (!state.loading) contentReady = true }
    val actions = HomeActions(app, player, scope, onOpenCollection, onOpenArtist, onPlayTrack) {
        if (state.layout.shows(HomeSection.PINNED)) pinnedFromMenu = it
    }
    // The hero belongs to the top row: quick access, unless the layout puts another first.
    val heroRow = state.layout.rows.firstOrNull { row ->
        row == HomeSection.QUICK_ACCESS || state.items(row).orEmpty().any(::keepForHome)
    }
    val activePreview = focusedCardId?.let(itemsById::get)
        ?: if (heroRow == null || heroRow == HomeSection.QUICK_ACCESS) {
            quickAccessItems.firstOrNull() ?: state.recentAlbums?.firstOrNull()
        } else {
            state.items(heroRow)?.firstOrNull(::keepForHome)
        }
    val listState = rememberLazyListState()
    LaunchedEffect(active, focusedShelfKey) {
        if (active) {
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == focusedShelfKey }?.offset }
                .collect { if (it != null) savedOffset = it }
        }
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

    Column(Modifier.fillMaxSize().padding(top = AuraSpacing.xs)) {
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
            onOpenSettings = onOpenSettings,
            retry = { viewModel.retry() }
        )
        // The layout decides which sections stay and in what order; the error and
        // hint rows lead and the spacer closes the list whatever it says.
        val sections = available.filter { HomeSection.of(it.key) != null }.associateBy { it.key }
        val layoutRows = available.filter { it.key !in sections && it.key != "bottomSpacer" } +
            state.layout.rows.mapNotNull { sections[it.key] } +
            available.filter { it.key == "bottomSpacer" }
        val fullError = !state.loading && state.error != null && state.allShelvesEmpty
        val rows = if (awaitingContent || fullError || homeFocusSlots(layoutRows).isEmpty()) {
            val status = HomeRow("status", "status", null, control = true) { _, focus ->
                val modifier = focus.modifier(focus.slots("status").single(), opensRail = !state.loading)
                if (state.loading) {
                    Text(stringResource(R.string.home_loading_shelves), modifier = modifier.focusable().padding(AuraSpacing.lg))
                } else {
                    ErrorPane(
                        message = stringResource(if (fullError) R.string.error_load else R.string.home_no_music),
                        detail = state.error?.resolve(),
                        onRetry = viewModel::retry,
                        modifier = Modifier.fillParentMaxSize(),
                        retryModifier = modifier,
                        requestFocusOnEntry = false
                    )
                }
            }
            if (awaitingContent || fullError) listOf(status) else listOf(status) + layoutRows
        } else layoutRows
        SideEffect {
            if (active && savedLayoutOrder != layoutOrder) {
                val index = rows.indexOfFirst { it.key == focusedShelfKey }
                listState.requestScrollToItem(index.coerceAtLeast(0), if (index >= 0) -savedOffset else 0)
                savedLayoutOrder = layoutOrder
            }
        }
        val graph = HomeFocusGraph(homeFocusSlots(rows))
        val entry = graph.slots.firstOrNull { HomeSection.of(it.row) != null }
            ?: graph.slots.firstOrNull()
        val shelfStates = rows.filter { it.contentType == "shelf" }.associate { row ->
            row.key to key(row.key) { rememberLazyListState() }
        }
        val focus = HomeFocusBindings(
            runtime, focusScope, graph, shelfStates, entry = entry?.takeIf { savedKey == null }
        ) { slot ->
            if (!awaitingContent && !focusSuspended) {
                savedKey = slot.key
                focusedCardId = slot.itemId
                focusedShelfKey = slot.row
                savedColumn = slot.itemIndex
            }
        }
        if (runtime != null && focusScope != null) {
            FocusMaterializer(runtime, focusScope, HomeRegion) { focus.reveal(it, listState, savedKey, savedOffset) }
            val candidates = if (savedKey == null) listOfNotNull(entry)
                else graph.candidates(savedKey, focusedShelfKey, savedColumn)
            val recovery = candidates
                .map { HomeFocusBindings.id(focusScope, it) }
            FocusRecovery(runtime, focusScope, if (active && !focusSuspended && !entryNeedsKeyboard) recovery else emptyList())
            val pinned = graph.slots.firstOrNull { it.row == HomeSection.PINNED.key && it.itemId == pinnedFromMenu }
            LaunchedEffect(pinned, active, focusSuspended) {
                if (pinned != null && active && !focusSuspended) {
                    runtime.enter(HomeFocusBindings.id(focusScope, pinned))
                    pinnedFromMenu = null
                }
            }
        }
        // Hero, pinned to the very top while the leading row holds focus. A
        // structural pin, not scroll choreography: inside the LazyColumn it
        // fought bring-into-view races and could end up mid-viewport. When the
        // user selects the home-screen rows it collapses upward (reads as
        // scrolling away with the grid) and the rows get the full height;
        // highlighting the leading row expands it right back. No scroll effect
        // is needed: the leading row is at the top, so bring-into-view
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
                row.content(this, index, focus)
            }
        }
    }
}
