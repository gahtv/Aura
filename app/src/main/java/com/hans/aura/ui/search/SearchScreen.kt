package com.hans.aura.ui.search

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.hans.aura.AuraApp
import com.hans.aura.R
import com.hans.aura.data.AtmosFilter
import com.hans.aura.model.Album
import com.hans.aura.model.Artist
import com.hans.aura.model.CollectionItem
import com.hans.aura.model.MediaItem
import com.hans.aura.model.Playlist
import com.hans.aura.model.Track
import com.hans.aura.ui.common.ArtworkCard
import com.hans.aura.ui.common.AuraTextField
import com.hans.aura.ui.common.ContextMenuHost
import com.hans.aura.ui.common.ContextMenus
import com.hans.aura.ui.common.CoordinatedFocusScope
import com.hans.aura.ui.common.ErrorPane
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.FocusMaterializer
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.LocalDestinationActive
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.LocalFocusScope
import com.hans.aura.ui.common.RegionId
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.common.contextMenuKeys
import com.hans.aura.ui.common.rememberAtmosAlbumIds
import com.hans.aura.ui.common.resolve
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.Accent
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.Border
import com.hans.aura.ui.theme.SurfaceHigh
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary
import androidx.compose.runtime.withFrameNanos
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
    val voicePrompt = stringResource(R.string.search_voice_prompt)
    var tipDismissed by remember { mutableStateOf(com.hans.aura.data.Prefs.searchRemoteTipDismissed) }
    val atmosAlbumIds = rememberAtmosAlbumIds(session.userId)
    var focusedResultRegion by rememberSaveable(query) { mutableStateOf<String?>(null) }
    var focusedResultKey by rememberSaveable(query) { mutableStateOf<String?>(null) }
    val rememberedShelfItem = remember(query) { mutableStateMapOf<RegionId, String>() }
    var menuOrigin by remember { mutableStateOf<FocusId?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // Only catalog-capable sources opt in; for the server-backed build this is false and
    // every catalog branch below disappears.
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

    // Initial entry & BACK restoration from pushed destinations.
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

    // Restore exact card after ContextMenu / PlaylistPicker overlay closes.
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

    // An import reached "ready": the ViewModel has dropped the source caches, so
    // the navigation host only has to re-read the library screens.
    LaunchedEffect(state.catalog.libraryChangedTick) {
        if (state.catalog.libraryChangedTick == 0) return@LaunchedEffect
        onLibraryChanged()
    }

    // Debug hook: the parent verifies chip state from logcat.
    LaunchedEffect(state.recentSearches) {
        Log.d("AURA_SEARCH", "history=${state.recentSearches.size}")
    }

    // Voice search: a TV without a speech service returns RESULT_CANCELED, so
    // both "no recogniser" and "cancelled" land here and only ever log +
    // show a one-line note. No busy state is entered, nothing can crash.
    val voiceLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val spoken = if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()?.trim()
        } else null
        if (!spoken.isNullOrBlank()) {
            viewModel.onQueryChange(spoken)
            viewModel.submit()
            runtime.enter(graph.fieldId)
        } else {
            Log.d("AURA_SEARCH", "voice=unavailable")
            voiceUnavailable = true
            if (runtime.actualTarget() == null) runtime.enter(graph.voiceId)
        }
    }

    fun startVoiceSearch() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_PROMPT, voicePrompt)
        }
        // Feature detection: resolve first (emulators have no speech service),
        // then still guard launch, because resolution can succeed on packages
        // that fail to start.
        val resolvable = runCatching {
            context.packageManager.resolveActivity(intent, 0)
        }.getOrNull()
        if (resolvable == null) {
            Log.d("AURA_SEARCH", "voice=unavailable")
            voiceUnavailable = true
            return
        }
        runCatching { voiceLauncher.launch(intent) }.onFailure { e ->
            Log.d("AURA_SEARCH", "voice=unavailable (${e::class.java.simpleName})")
            voiceUnavailable = true
        }
    }

    // The one-line note clears itself so the screen never sits in a state.
    LaunchedEffect(voiceUnavailable) {
        if (voiceUnavailable) {
            delay(4000)
            voiceUnavailable = false
        }
    }

    // Staged handoff after selecting a recent search chip: keep Back focused while
    // loading so AuraTextField doesn't restart IME, then move to the first result
    // only if focus is still untouched on Back.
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

    // Staged handoff after pressing Retry on ErrorPane.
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
            Row(Modifier.fillMaxWidth().padding(horizontal = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.search_title), style = MaterialTheme.typography.headlineLarge, color = TextPrimary)
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = onBack,
                    modifier = Modifier.searchTarget(graph.backId)
                ) { Text(stringResource(R.string.action_back)) }
            }
            Spacer(Modifier.height(16.dp))

            Row(
                Modifier.fillMaxWidth().padding(horizontal = 56.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AuraTextField(
                    value = query,
                    onValueChange = { viewModel.onQueryChange(it) },
                    placeholder = stringResource(R.string.search_hint),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    onKeyboardAction = { viewModel.submit() },
                    modifier = Modifier
                        .weight(1f)
                        .searchTarget(graph.fieldId)
                        // When keys arrive directly via Compose (e.g. non-activity tests)
                        // instead of FocusRuntime.dispatch, route DOWN to the next band
                        // so Material3 TextField doesn't swallow it; ENTER/OK submits.
                        .onPreviewKeyEvent { e ->
                            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (e.key) {
                                Key.DirectionDown -> graph.belowSearchField()?.let { target ->
                                    runtime.enter(target)
                                    true
                                } ?: false
                                Key.Enter, Key.NumPadEnter, Key.DirectionCenter -> {
                                    viewModel.submit()
                                    true
                                }
                                else -> false
                            }
                        }
                )
                Spacer(Modifier.width(16.dp))
                VoiceSearchButton(
                    modifier = Modifier.searchTarget(graph.voiceId),
                    onClick = { startVoiceSearch() }
                )
            }

            if (voiceUnavailable) {
                Text(
                    stringResource(R.string.search_voice_unavailable), color = TextSecondary, fontSize = 13.sp,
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

            // Recent searches: only while the field is empty, so the chips never
            // compete with live results. OK re-runs, long-press removes.
            if (recentTerms.isNotEmpty()) {
                Text(
                    stringResource(R.string.search_recent), style = MaterialTheme.typography.labelLarge, color = TextSecondary,
                    modifier = Modifier.padding(horizontal = 56.dp)
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Spacer(Modifier.width(56.dp))
                    recentTerms.forEach { term ->
                        androidx.compose.runtime.key(term) {
                            RecentQueryChip(
                                text = term,
                                modifier = Modifier.searchTarget(graph.recentId(term)),
                                onRun = {
                                    // Keep a non-editing target focused while the chip disappears.
                                    runtime.enter(graph.backId)
                                    viewModel.onQueryChange(term)
                                    viewModel.submit()
                                    pendingRecentQuery = term
                                },
                                onRemove = {
                                    val idx = recentTerms.indexOf(term)
                                    val remaining = recentTerms.filterNot { it == term }
                                    val next = remaining.getOrNull(idx) ?: remaining.lastOrNull()
                                    viewModel.removeRecent(term)
                                    runtime.enter(next?.let(graph::recentId) ?: graph.fieldId)
                                }
                            )
                        }
                    }
                    ClearHistoryChip(
                        modifier = Modifier.searchTarget(graph.clearHistoryId),
                        onClick = {
                            viewModel.clearRecent()
                            runtime.enter(graph.fieldId)
                        }
                    )
                    Spacer(Modifier.width(56.dp))
                }
                Text(
                    stringResource(R.string.search_recent_hint), fontSize = 12.sp, color = TextSecondary,
                    modifier = Modifier.padding(horizontal = 56.dp, vertical = 6.dp)
                )
            }

            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                when {
                    showError -> ErrorPane(
                        message = stringResource(R.string.error_load),
                        detail = state.error?.resolve(),
                        retryModifier = Modifier.searchTarget(graph.errorRetryId),
                        requestFocusOnEntry = false,
                        onRetry = {
                            runtime.enter(graph.backId)
                            viewModel.retry()
                            pendingRetry = true
                        }
                    )
                    showNoResults -> Text(
                        stringResource(R.string.search_no_results, q), color = TextSecondary, fontSize = 15.sp,
                        modifier = Modifier.padding(horizontal = 56.dp, vertical = 8.dp)
                    )
                }

                SearchResultShelf(
                    title = stringResource(R.string.kinds_artists),
                    region = SearchArtistsRegion,
                    rawItems = state.artists,
                    shown = shownArtists,
                    serverUrl = session.serverUrl,
                    idFor = graph::artistId,
                    onFocused = { id ->
                        rememberedShelfItem[SearchArtistsRegion] = id
                        focusedResultRegion = SearchArtistsRegion.value
                        focusedResultKey = id
                    },
                    onOpen = { item, _ -> (item as? Artist)?.let(onOpenArtist) }
                )

                SearchResultShelf(
                    title = stringResource(R.string.search_albums_playlists),
                    region = SearchAlbumsRegion,
                    rawItems = state.albums,
                    shown = shownAlbums,
                    serverUrl = session.serverUrl,
                    idFor = graph::albumId,
                    badgeFor = { if (it is Album && it.id in atmosAlbumIds) "ATMOS" else null },
                    onFocused = { id ->
                        rememberedShelfItem[SearchAlbumsRegion] = id
                        focusedResultRegion = SearchAlbumsRegion.value
                        focusedResultKey = id
                    },
                    onLongPress = { item ->
                        if (item is Album || item is Playlist) {
                            menuOrigin = graph.albumId(item.id)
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
                    serverUrl = session.serverUrl,
                    idFor = graph::trackId,
                    showLoading = false,
                    badgeFor = { track ->
                        if ((track as? Track)?.albumId?.let { it in atmosAlbumIds } == true) "ATMOS" else null
                    },
                    onFocused = { id ->
                        rememberedShelfItem[SearchTracksRegion] = id
                        focusedResultRegion = SearchTracksRegion.value
                        focusedResultKey = id
                    },
                    onLongPress = { item ->
                        (item as? Track)?.let { track ->
                            menuOrigin = graph.trackId(track.id)
                            ContextMenuHost.open(
                                ContextMenus.forTrack(
                                    app, player, scope, track,
                                    onOpenArtist = onOpenArtist, onOpenCollection = onOpenCollection
                                )
                            )
                        }
                    },
                    onOpen = { _, idx ->
                        // Play the clicked track with the rest of the track results queued behind it.
                        shownTracks?.let { list ->
                            if (list.isNotEmpty()) {
                                player.playQueue(list, idx.coerceIn(0, list.lastIndex), resume = true)
                            }
                        }
                    }
                )

                // Catalog-capable sources only: albums the catalog can import. Entirely absent for the
                // server-backed build (supportsCatalogImport defaults false).
                if (canImportCatalog) {
                    CatalogShelf(
                        hits = state.catalog.hits,
                        serverUrl = session.serverUrl,
                        imports = state.catalog.imports,
                        onImport = { hit ->
                            val fallback = graph.fallbackAfterCatalogImport(hit.id)
                            viewModel.importCatalogAlbum(hit)
                            runtime.enter(fallback)
                        },
                        error = state.catalog.error,
                        rowModifier = { hit, actionable ->
                            if (actionable) {
                                Modifier
                                    .searchTarget(graph.catalogId(hit.id))
                                    .onFocusChanged {
                                        if (it.isFocused) {
                                            focusedResultRegion = SearchCatalogRegion.value
                                            focusedResultKey = hit.id
                                        }
                                    }
                            } else Modifier
                        }
                    )
                }

                Spacer(Modifier.height(120.dp)) // clear of the now-playing bar
            }
        }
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
                    "$title \u2026", color = TextSecondary, fontSize = AuraTypography.bodySmall,
                    modifier = Modifier.padding(horizontal = AuraSpacing.screenHorizontal)
                )
                Spacer(Modifier.height(AuraSpacing.md))
            }
        }
        shown.isNullOrEmpty() -> Unit
        else -> {
            Text(
                title, style = MaterialTheme.typography.headlineSmall, color = TextPrimary,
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

/**
 * One recent-search chip. Focus ring + fill follow the app's language
 * (SurfaceHigh fill, amber border). OK re-runs, a held OK removes.
 * .onFocusChanged MUST precede .clickable or the ring never renders.
 */
@Composable
private fun RecentQueryChip(
    text: String,
    modifier: Modifier = Modifier,
    onRun: () -> Unit,
    onRemove: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val shape = AuraShapes.pill
    Row(
        modifier = modifier
            .clip(shape)
            .background(if (focused) SurfaceHigh else Border.copy(alpha = 0.35f))
            .then(if (focused) Modifier.border(2.dp, Accent, shape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .contextMenuKeys(onRemove)
            .clickable { onRun() }
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text, color = if (focused) TextPrimary else TextSecondary, fontSize = 14.sp)
    }
}

/** Trail of the recent-search row: wipes the history and returns focus to the field. */
@Composable
private fun ClearHistoryChip(
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val shape = AuraShapes.pill
    Box(
        modifier = modifier
            .clip(shape)
            .background(if (focused) SurfaceHigh else Color.Transparent)
            .then(
                if (focused) Modifier.border(AuraSizes.focusBorder, Accent, shape)
                else Modifier.border(AuraSizes.hairline, Border, shape)
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = AuraSpacing.md, vertical = AuraSpacing.xs),
        contentAlignment = Alignment.Center
    ) {
        Text(stringResource(R.string.search_clear_history), color = if (focused) TextPrimary else TextSecondary, fontSize = AuraTypography.bodySmall)
    }
}

/** Dismissible coachmark reminding users they can type searches from Aura Remote. */
@Composable
internal fun RemoteSearchTipBanner(
    dismissModifier: Modifier = Modifier,
    onDismiss: () -> Unit
) {
    var dismissFocused by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 56.dp, vertical = 8.dp)
            .clip(AuraShapes.control)
            .background(SurfaceHigh.copy(alpha = 0.7f))
            .border(1.dp, Border, AuraShapes.control)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.search_remote_tip),
            color = TextSecondary,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f)
        )
        Box(
            modifier = dismissModifier
                .clip(AuraShapes.pill)
                .background(if (dismissFocused) Accent else SurfaceHigh)
                .border(
                    width = if (dismissFocused) 2.dp else 1.dp,
                    color = if (dismissFocused) TextPrimary else Border,
                    shape = AuraShapes.pill
                )
                .onFocusChanged { dismissFocused = it.isFocused }
                .clickable { onDismiss() }
                .padding(horizontal = 14.dp, vertical = 6.dp)
        ) {
            Text(
                text = stringResource(R.string.search_remote_tip_dismiss),
                color = if (dismissFocused) com.hans.aura.ui.theme.AuraColors.OnAccent else TextPrimary,
                fontSize = 12.sp
            )
        }
    }
}

/** Mic beside the query field; same focus language as the chips. */
@Composable
private fun VoiceSearchButton(
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val shape = AuraShapes.pill
    Box(
        modifier = modifier
            .clip(shape)
            .background(if (focused) SurfaceHigh else Border.copy(alpha = 0.35f))
            .then(if (focused) Modifier.border(2.dp, Accent, shape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = 20.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(stringResource(R.string.search_voice), color = if (focused) TextPrimary else TextSecondary, fontSize = 14.sp)
    }
}
