package com.hans.aura.ui.search

import android.util.Log
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.tv.material3.Text
import com.hans.aura.AuraApp
import com.hans.aura.R
import com.hans.aura.data.AtmosFilter
import com.hans.aura.model.Artist
import com.hans.aura.model.CollectionItem
import com.hans.aura.ui.common.ContextMenuHost
import com.hans.aura.ui.common.CoordinatedFocusScope
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.LocalDestinationActive
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.LocalFocusScope
import com.hans.aura.ui.common.RegionId
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.common.rememberAtmosAlbumIds
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.TextSecondary
import kotlinx.coroutines.delay

// Search results render as home-style horizontal shelves (Artists / Albums /
// Tracks) stacked on one scrollable page — no tabs, all sections at once.
// The header and text field keep a 56dp inset; the shelf rows themselves
// bleed edge-to-edge (their inset lives inside the scroll row).
@Composable
fun SearchScreen(
    app: AuraApp,
    player: PlayerConnection,
    onBack: () -> Unit,
    onOpenCollection: (CollectionItem) -> Unit,
    onOpenArtist: (Artist) -> Unit,
    /** A catalog import finished: re-read the libraries (AppRoot's refresh key). */
    onLibraryChanged: () -> Unit = {},
    viewModel: SearchViewModel = viewModel(
        key = "search:${com.hans.aura.data.SourceQueries.session()?.userId ?: "anon"}",
        factory = viewModelFactory { initializer { SearchViewModel(app) } }
    )
) {
    val active = LocalDestinationActive.current
    val ambientRuntime = LocalFocusRuntime.current
    val ambientScope = LocalFocusScope.current
    if (ambientRuntime != null && ambientScope != null) {
        SearchScreenContent(
            app = app,
            player = player,
            active = active,
            onBack = onBack,
            onOpenCollection = onOpenCollection,
            onOpenArtist = onOpenArtist,
            onLibraryChanged = onLibraryChanged,
            viewModel = viewModel
        )
    } else {
        val localRuntime = remember { FocusRuntime().apply { windowActive(true) } }
        DisposableEffect(localRuntime) {
            onDispose { localRuntime.close() }
        }
        CompositionLocalProvider(LocalFocusRuntime provides localRuntime) {
            CoordinatedFocusScope("search_standalone", ScopeKind.Destination, active) {
                SearchScreenContent(
                    app = app,
                    player = player,
                    active = active,
                    onBack = onBack,
                    onOpenCollection = onOpenCollection,
                    onOpenArtist = onOpenArtist,
                    onLibraryChanged = onLibraryChanged,
                    viewModel = viewModel
                )
            }
        }
    }
}

@Composable
private fun SearchScreenContent(
    app: AuraApp,
    player: PlayerConnection,
    active: Boolean,
    onBack: () -> Unit,
    onOpenCollection: (CollectionItem) -> Unit,
    onOpenArtist: (Artist) -> Unit,
    onLibraryChanged: () -> Unit,
    viewModel: SearchViewModel
) {
    val session = com.hans.aura.data.SourceQueries.session() ?: return
    val runtime = LocalFocusRuntime.current ?: return
    val focusScope = LocalFocusScope.current ?: return
    val state by viewModel.state.collectAsState()
    val query = state.query
    var pendingRecentQuery by remember { mutableStateOf<String?>(null) }
    var pendingRetry by remember { mutableStateOf(false) }
    var voiceUnavailable by remember { mutableStateOf(false) }
    var tipDismissed by remember { mutableStateOf(com.hans.aura.data.Prefs.searchRemoteTipDismissed) }
    val atmosAlbumIds = rememberAtmosAlbumIds(session.userId)
    var focusedResultRegion by rememberSaveable(query) { mutableStateOf<String?>(null) }
    var focusedResultKey by rememberSaveable(query) { mutableStateOf<String?>(null) }
    val rememberedShelfItem = remember(query) { mutableStateMapOf<RegionId, String>() }
    var menuOrigin by remember { mutableStateOf<FocusId?>(null) }
    val scope = rememberCoroutineScope()
    val canImportCatalog = (com.hans.aura.data.MusicSources.current ?: app.container.source).supportsCatalogImport

    val q = query.trim()
    val showRecent = query.isBlank() && state.recentSearches.isNotEmpty()
    val recentTerms = remember(state.recentSearches, showRecent) {
        if (showRecent) state.recentSearches.distinct() else emptyList()
    }
    val showError = q.length >= 2 && !state.searching && state.error != null && state.nothingAnywhere
    val showNoResults = q.length >= 2 && !state.searching && state.error == null && state.nothingAnywhere
    val shownArtists = remember(state.artists) {
        state.artists?.filter { AtmosFilter.keep(it) }?.distinctBy { it.id }
    }
    val shownAlbums = remember(state.albums) {
        state.albums?.filter { AtmosFilter.keep(it) }?.distinctBy { it.id }
    }
    val shownTracks = remember(state.tracks) {
        state.tracks?.filter { AtmosFilter.keep(it) }?.distinctBy { it.id }
    }
    val actionableCatalogIds = remember(canImportCatalog, state.catalog.hits, state.catalog.imports) {
        if (!canImportCatalog) emptyList()
        else state.catalog.hits
            .distinctBy { it.id }
            .filter { isCatalogHitActionable(state.catalog.imports[it.id]) }
            .map { it.id }
    }

    val graph = SearchFocusGraph(
        scope = focusScope,
        showTip = !tipDismissed,
        recentTerms = recentTerms,
        showError = showError,
        artistIds = shownArtists.orEmpty().map { it.id },
        albumIds = shownAlbums.orEmpty().map { it.id },
        trackIds = shownTracks.orEmpty().map { it.id },
        catalogIds = actionableCatalogIds,
        rememberedShelfItem = rememberedShelfItem.toMap()
    )

    var needsEntryFocus by remember { mutableStateOf(true) }
    var wasActive by remember { mutableStateOf(active) }
    SideEffect {
        if (wasActive && !active) needsEntryFocus = true
        wasActive = active
    }
    LaunchedEffect(active, needsEntryFocus, state.searching, state.catalog.loading, focusScope) {
        if (!active || !needsEntryFocus) return@LaunchedEffect
        val savedRegion = focusedResultRegion
        val savedKey = focusedResultKey
        if (savedRegion != null && savedKey != null) {
            if (state.searching) return@LaunchedEffect
            if (savedRegion == SearchCatalogRegion.value && state.catalog.loading) return@LaunchedEffect
            withFrameNanos {}
            val saved = graph.resolveSavedResult(RegionId(savedRegion), savedKey)
            runtime.enter(saved ?: graph.fieldId)
            needsEntryFocus = false
        } else {
            withFrameNanos {}
            runtime.enter(graph.fieldId)
            needsEntryFocus = false
        }
    }

    val overlayOpen = ContextMenuHost.current != null || ContextMenuHost.pickerTracks != null
    var wasOverlayOpen by remember { mutableStateOf(false) }
    LaunchedEffect(overlayOpen) {
        if (wasOverlayOpen && !overlayOpen) {
            menuOrigin?.let { origin -> runtime.restoreFromModal(origin) }
            menuOrigin = null
        }
        wasOverlayOpen = overlayOpen
    }

    LaunchedEffect(Unit) {
        com.hans.aura.ui.AppIntents.consumeSearchQuery()?.let { incoming ->
            viewModel.onQueryChange(incoming)
            viewModel.submit()
        }
    }

    LaunchedEffect(state.catalog.libraryChangedTick) {
        if (state.catalog.libraryChangedTick == 0) return@LaunchedEffect
        onLibraryChanged()
    }

    LaunchedEffect(state.recentSearches) {
        Log.d("AURA_SEARCH", "history=${state.recentSearches.size}")
    }

    val startVoiceSearch = rememberVoiceSearch(
        onSpokenQuery = { spoken ->
            viewModel.onQueryChange(spoken)
            viewModel.submit()
            runtime.enter(graph.fieldId)
        },
        onUnavailable = {
            voiceUnavailable = true
            if (runtime.actualTarget() == null) runtime.enter(graph.voiceId)
        }
    )

    LaunchedEffect(voiceUnavailable) {
        if (voiceUnavailable) {
            delay(4000)
            voiceUnavailable = false
        }
    }

    LaunchedEffect(pendingRecentQuery, query, state.searching, state.catalog.loading) {
        val recentQuery = pendingRecentQuery ?: return@LaunchedEffect
        if (query != recentQuery) {
            pendingRecentQuery = null
            return@LaunchedEffect
        }
        if (state.searching || state.catalog.loading) return@LaunchedEffect
        val currentFocus = runtime.actualTarget()
        if (currentFocus == null || currentFocus == graph.backId) {
            runtime.enter(graph.firstResultTarget() ?: graph.backId)
        }
        pendingRecentQuery = null
    }

    LaunchedEffect(pendingRetry, state.searching, state.catalog.loading) {
        if (!pendingRetry || state.searching || state.catalog.loading) return@LaunchedEffect
        val currentFocus = runtime.actualTarget()
        if (currentFocus == null || currentFocus == graph.backId) {
            runtime.enter(graph.firstResultTarget() ?: graph.fieldId)
        }
        pendingRetry = false
    }

    CompositionLocalProvider(LocalSearchFocusGraph provides graph) {
        Column(Modifier.fillMaxSize().padding(vertical = 32.dp)) {
            SearchHeaderAndQueryBar(
                query = query,
                graph = graph,
                runtime = runtime,
                onBack = onBack,
                onQueryChange = { viewModel.onQueryChange(it) },
                onSubmit = { viewModel.submit() },
                onStartVoiceSearch = startVoiceSearch
            )

            if (voiceUnavailable) {
                Text(
                    stringResource(R.string.search_voice_unavailable),
                    color = TextSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 56.dp, vertical = 6.dp)
                )
            }
            if (!tipDismissed) {
                RemoteSearchTipBanner(
                    dismissModifier = Modifier.searchTarget(graph.tipDismissId),
                    onDismiss = {
                        tipDismissed = true
                        com.hans.aura.data.Prefs.searchRemoteTipDismissed = true
                        runtime.enter(graph.fieldId)
                    }
                )
            }
            Spacer(Modifier.height(8.dp))

            if (recentTerms.isNotEmpty()) {
                SearchRecentSection(
                    recentTerms = recentTerms,
                    graph = graph,
                    onRunTerm = { term ->
                        runtime.enter(graph.backId)
                        viewModel.onQueryChange(term)
                        viewModel.submit()
                        pendingRecentQuery = term
                    },
                    onRemoveTerm = { term ->
                        val idx = recentTerms.indexOf(term)
                        val remaining = recentTerms.filterNot { it == term }
                        val next = remaining.getOrNull(idx) ?: remaining.lastOrNull()
                        viewModel.removeRecent(term)
                        runtime.enter(next?.let(graph::recentId) ?: graph.fieldId)
                    },
                    onClearHistory = {
                        viewModel.clearRecent()
                        runtime.enter(graph.fieldId)
                    }
                )
            }

            SearchResultsColumn(
                app = app,
                player = player,
                scope = scope,
                serverUrl = session.serverUrl,
                query = q,
                state = state,
                showError = showError,
                showNoResults = showNoResults,
                shownArtists = shownArtists,
                shownAlbums = shownAlbums,
                shownTracks = shownTracks,
                atmosAlbumIds = atmosAlbumIds,
                canImportCatalog = canImportCatalog,
                graph = graph,
                onRetry = {
                    runtime.enter(graph.backId)
                    viewModel.retry()
                    pendingRetry = true
                },
                onResultFocused = { region, id ->
                    if (region != SearchCatalogRegion) rememberedShelfItem[region] = id
                    focusedResultRegion = region.value
                    focusedResultKey = id
                },
                onMenuOrigin = { menuOrigin = it },
                onOpenCollection = onOpenCollection,
                onOpenArtist = onOpenArtist,
                onImportCatalogAlbum = { hit ->
                    val fallback = graph.fallbackAfterCatalogImport(hit.id)
                    viewModel.importCatalogAlbum(hit)
                    runtime.enter(fallback)
                }
            )
        }
    }
}
