@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.hans.aura.ui.collection

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.tv.material3.MaterialTheme
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import com.hans.aura.AuraApp
import com.hans.aura.R
import com.hans.aura.model.Artist
import com.hans.aura.model.CollectionItem
import com.hans.aura.data.Mixes
import com.hans.aura.data.artistArtwork
import com.hans.aura.ui.common.ArtworkCard
import com.hans.aura.ui.common.artworkRequest
import com.hans.aura.ui.common.resolve
import com.hans.aura.ui.common.sharedArtistPortrait
import com.hans.aura.ui.common.url
import com.hans.aura.ui.common.BioPreview
import com.hans.aura.ui.common.ErrorPane
import com.hans.aura.ui.common.FocusMaterializer
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.LocalFocusScope
import com.hans.aura.ui.common.filterPillShape
import com.hans.aura.ui.common.rememberBioFocus
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraDynamicTheme
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.Canvas
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.util.PerfTrace
import kotlinx.coroutines.launch

internal enum class ArtistTab(@param:StringRes val label: Int) {
    DISCOGRAPHY(R.string.artist_tab_discography),
    POPULAR(R.string.artist_tab_popular),
    SIMILAR(R.string.artist_tab_similar)
}

internal fun artistAvailableTabs(
    visibleAlbums: List<*>,
    visibleTracks: List<*>,
    similarArtists: List<*>,
    albumsError: Any?,
    topTracksError: Any?,
    similarError: Any?
): List<ArtistTab> = buildList {
    if (
        visibleAlbums.isNotEmpty() || albumsError != null ||
        (visibleTracks.isEmpty() && topTracksError == null &&
            similarArtists.isEmpty() && similarError == null)
    ) {
        add(ArtistTab.DISCOGRAPHY)
    }
    if (visibleTracks.isNotEmpty() || topTracksError != null) add(ArtistTab.POPULAR)
    if (similarArtists.isNotEmpty() || similarError != null) add(ArtistTab.SIMILAR)
}

internal fun <T : Any> activeArtistTabError(
    tab: ArtistTab,
    albumsError: T?,
    topTracksError: T?,
    similarError: T?,
    fallbackError: T?
): T? = when (tab) {
    ArtistTab.DISCOGRAPHY -> albumsError
    ArtistTab.POPULAR -> topTracksError
    ArtistTab.SIMILAR -> similarError
} ?: fallbackError

private val artistGridCardSize = 176.dp

/** Artist page: 2-column split with fixed artist pane + tabbed right pane. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ArtistScreen(
    app: AuraApp,
    artist: Artist,
    player: PlayerConnection,
    onBack: () -> Unit,
    onOpenCollection: (CollectionItem) -> Unit,
    onOpenArtist: (Artist) -> Unit = {},
    viewModel: ArtistViewModel = viewModel(
        factory = viewModelFactory { initializer { ArtistViewModel(app, artist.id) } }
    )
) {
    val session = com.hans.aura.data.SourceQueries.session() ?: return
    val state by viewModel.state.collectAsState()
    val contentReady =
        state.albums != null || state.topTracks != null || state.error != null
    LaunchedEffect(contentReady) { if (contentReady) { withFrameNanos { }; PerfTrace.endScreenLoad() } }
    val shownArtist = state.shown(artist)
    val artUrl = shownArtist.artwork?.url(session.serverUrl, maxWidth = 480)
    AuraDynamicTheme(artUrl) {
        ArtistContent(
            app, artist, player, onBack,
            onOpenCollection, onOpenArtist, viewModel, state, artUrl
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ArtistContent(
    app: AuraApp,
    artist: Artist,
    player: PlayerConnection,
    onBack: () -> Unit,
    onOpenCollection: (CollectionItem) -> Unit,
    onOpenArtist: (Artist) -> Unit,
    viewModel: ArtistViewModel,
    state: ArtistUiState,
    artUrl: String?
) {
    val session = com.hans.aura.data.SourceQueries.session() ?: return
    val current by player.current.collectAsState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    val shownArtist = state.shown(artist)
    val artwork = shownArtist.artistArtwork(session.serverUrl)
    val atmosAlbumIds = state.atmosAlbumIds
    val bioFocus = rememberBioFocus()
    var sourceBio by remember(artist.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(artist.id) {
        sourceBio = try {
            com.hans.aura.data.MusicSources.current?.artistBio(artist.id)
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (_: Exception) {
            // Best-effort editorial bio fetch: fall back to the artist's overview field on failure.
            null
        }
    }
    val bio = sourceBio?.takeIf { it.isNotBlank() } ?: state.overview

    val visibleAlbums = state.visibleAlbums
    val visibleTracks = state.visibleTopTracks
    val similarArtists = state.similar.orEmpty()
    val albumsError = state.albumsError
    val topTracksError = state.topTracksError
    val similarError = state.similarError

    val availableTabs = remember(
        visibleAlbums, visibleTracks, similarArtists,
        albumsError, topTracksError, similarError
    ) {
        artistAvailableTabs(
            visibleAlbums, visibleTracks, similarArtists,
            albumsError, topTracksError, similarError
        )
    }
    var selectedTab by rememberSaveable(artist.id) { mutableStateOf(ArtistTab.DISCOGRAPHY) }
    val activeTab = if (selectedTab in availableTabs) selectedTab else availableTabs.first()
    val contentReady = when (activeTab) {
        ArtistTab.DISCOGRAPHY -> visibleAlbums.isNotEmpty()
        ArtistTab.POPULAR -> visibleTracks.isNotEmpty()
        ArtistTab.SIMILAR -> similarArtists.isNotEmpty()
    }
    val loadError = state.error != null && !state.hasContent
    val activeError = activeArtistTabError(activeTab, albumsError, topTracksError, similarError, state.error)
    val showError = loadError || (!contentReady && when (activeTab) {
        ArtistTab.DISCOGRAPHY -> albumsError != null
        ArtistTab.POPULAR -> topTracksError != null
        ArtistTab.SIMILAR -> similarError != null
    })
    val albumKeys = remember(visibleAlbums) { visibleAlbums.map { "album:${it.id}" } }
    val artistKeys = remember(similarArtists) { similarArtists.map { "artist:${it.id}" } }
    val focusRows = remember(visibleTracks) { detailTrackKeys(visibleTracks).map { DetailRow(it, false) } }
    val cards = when (activeTab) {
        ArtistTab.DISCOGRAPHY -> albumKeys
        ArtistTab.SIMILAR -> artistKeys
        ArtistTab.POPULAR -> emptyList()
    }
    val showAtmos = !com.hans.aura.data.AtmosFilter.on
    val graph = DetailGraph(
        actions = if (showAtmos) listOf("radio", "atmos", DetailBack) else listOf("radio", DetailBack),
        bio = bio != null,
        tabs = availableTabs.map { it.name },
        activeTab = activeTab.name,
        cards = cards,
        rows = focusRows.takeIf { activeTab == ArtistTab.POPULAR }.orEmpty(),
        retry = showError,
        artist = true
    )
    val runtime = LocalFocusRuntime.current
    val focusScope = LocalFocusScope.current
    val albumGrid = rememberLazyGridState()
    val similarGrid = rememberLazyGridState()
    val trackList = rememberLazyListState()
    if (runtime != null && focusScope != null) {
        FocusMaterializer(runtime, focusScope, DetailBody) { key ->
            when (activeTab) {
                ArtistTab.POPULAR -> focusRows.indexOfFirst { key.value in it.leaves }
                    .takeIf { it >= 0 }?.let { trackList.scrollToItem(it) }
                ArtistTab.DISCOGRAPHY -> albumKeys.indexOf(key.value)
                    .takeIf { it >= 0 }?.let { albumGrid.scrollToItem(it) }
                ArtistTab.SIMILAR -> artistKeys.indexOf(key.value)
                    .takeIf { it >= 0 }?.let { similarGrid.scrollToItem(it) }
            }
        }
    }
    val focus = DetailFocus(graph, stageEntry = !contentReady && !loadError && !state.focusContentSettled,
        blocked = bioFocus.open)

    DetailBackdrop(
        imageUrl = artwork.bannerUrl,
        imageAlpha = 0.22f,
        washAlpha = 0.80f,
        midAlpha = 0.86f
    ) {

        Row(
            Modifier
                .fillMaxSize()
                .padding(horizontal = AuraSpacing.screenHorizontal, vertical = AuraSpacing.lg),
            horizontalArrangement = Arrangement.spacedBy(AuraSpacing.xl)
        ) {
            // Left pane (~35%): circular portrait, title/logo, bio, and actions.
            Column(
                modifier = Modifier
                    .weight(0.35f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.Top
            ) {
                if (artUrl != null) {
                    AsyncImage(
                        model = artworkRequest(artUrl),
                        contentDescription = shownArtist.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(180.dp)
                            .sharedArtistPortrait(shownArtist.id)
                            .background(androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh)
                    )
                    Spacer(Modifier.height(AuraSpacing.md))
                }
                ArtistTitle(shownArtist.name, artwork.logoUrl)
                bio?.let { text ->
                    BioPreview(text, bioFocus.PreviewModifier(focus(DetailBio)), bioFocus::show)
                }
                Spacer(Modifier.height(AuraSpacing.md))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(AuraSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(AuraSpacing.sm)
                ) {
                    ArtistRadioButton(
                        modifier = focus("radio"),
                        onClick = {
                            scope.launch {
                                Mixes.playMix(
                                    media = app.container.media,
                                    player = player,
                                    kind = Mixes.Kind.ARTIST,
                                    seed = shownArtist
                                )
                            }
                        }
                    )
                    if (showAtmos) {
                        com.hans.aura.ui.common.AtmosFilterPill(
                            selected = state.atmosView,
                            onClick = { viewModel.toggleAtmos() },
                            modifier = focus("atmos")
                        )
                    }
                    androidx.tv.material3.Button(
                        modifier = focus(DetailBack),
                        onClick = onBack
                    ) {
                        androidx.tv.material3.Text(stringResource(R.string.action_back))
                    }
                }
            }

            // Right pane (~65%): sub-filter pills + content list/grid.
            Column(
                modifier = Modifier
                    .weight(0.65f)
                    .fillMaxHeight()
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(AuraSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    availableTabs.forEach { tab ->
                        ArtistTabPill(
                            label = stringResource(tab.label),
                            selected = tab == activeTab,
                            onClick = { selectedTab = tab },
                            modifier = focus(tab.name)
                        )
                    }
                }
                Spacer(Modifier.height(AuraSpacing.md))

                if (showError) {
                    ErrorPane(
                        message = stringResource(R.string.error_load),
                        detail = activeError?.resolve(),
                        onRetry = { viewModel.retry() },
                        retryModifier = if (runtime != null) focus(DetailRetry) else null
                    )
                } else {
                    when (activeTab) {
                        ArtistTab.DISCOGRAPHY -> ArtistGrid(albumGrid) {
                            itemsIndexed(
                                items = visibleAlbums,
                                key = { i, _ -> albumKeys[i] },
                                contentType = { _, _ -> "album" }
                            ) { i, album ->
                                ArtworkCard(
                                    item = album,
                                    serverUrl = session.serverUrl,
                                    size = artistGridCardSize,
                                    badge = "ATMOS".takeIf { album.id in atmosAlbumIds },
                                    modifier = focus(albumKeys[i])
                                ) { onOpenCollection(album) }
                            }
                        }

                        ArtistTab.POPULAR -> LazyColumn(
                            state = trackList,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = AuraSizes.bottomBarClearance)
                        ) {
                            itemsIndexed(
                                items = visibleTracks,
                                key = { i, _ -> focusRows[i].key },
                                contentType = { _, _ -> "track" }
                            ) { i, track ->
                                val row = focusRows[i]
                                DetailTrackRow(
                                    row = row,
                                    graph = graph,
                                    focus = focus,
                                    index = i + 1,
                                    track = track,
                                    isCurrent = track.id == current?.id,
                                    atmos = track.albumId?.let { it in atmosAlbumIds } == true,
                                    onClick = { player.playQueue(visibleTracks, i, resume = true) },
                                    onMenu = { restoreFocus ->
                                        com.hans.aura.ui.common.ContextMenuHost.open(
                                            com.hans.aura.ui.common.ContextMenus.forTrack(
                                                app, player, scope, track,
                                                onOpenArtist = null, onOpenCollection = onOpenCollection,
                                                restoreFocus = restoreFocus
                                            )
                                        )
                                    }
                                )
                            }
                        }

                        ArtistTab.SIMILAR -> ArtistGrid(similarGrid) {
                            itemsIndexed(
                                items = similarArtists,
                                key = { i, _ -> artistKeys[i] },
                                contentType = { _, _ -> "artist" }
                            ) { i, similar ->
                                ArtworkCard(
                                    item = similar,
                                    serverUrl = session.serverUrl,
                                    size = artistGridCardSize,
                                    modifier = focus(artistKeys[i])
                                ) { onOpenArtist(similar) }
                            }
                        }
                    }
                }
            }
        }

        bioFocus.Dialog(shownArtist.name, stringResource(R.string.kind_artist), bio, focusScope?.let { graph.id(it, DetailBio) })
    }
}

@Composable
private fun ArtistGrid(
    state: LazyGridState,
    content: LazyGridScope.() -> Unit
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        state = state,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            vertical = AuraMotion.artworkFocusInset(artistGridCardSize),
            horizontal = AuraSpacing.xs
        ),
        horizontalArrangement = Arrangement.spacedBy(AuraSpacing.md),
        verticalArrangement = Arrangement.spacedBy(AuraSpacing.lg)
    ) {
        content()
        item { Spacer(Modifier.height(AuraSizes.bottomBarClearance)) }
    }
}

@Composable
private fun ArtistTabPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val shape = filterPillShape(selected, focused)
    val fill by animateColorAsState(
        if (focused) AuraColors.FocusedFill else AuraColors.PillBackground,
        animationSpec = AuraMotion.scheme.fastEffectsSpec(),
        label = "artistTabFill"
    )
    val borderColor = when {
        focused -> TextPrimary
        selected -> Color.Transparent
        else -> AuraColors.FocusedFillSubtle
    }
    Box(
        modifier
            .semantics { this.selected = selected }
            .clip(shape)
            .background(if (selected) colors.secondaryContainer else fill)
            .border(if (focused) AuraSizes.focusBorder else AuraSizes.hairline, borderColor, shape)
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = AuraSpacing.md, vertical = AuraSpacing.xs)
    ) {
        androidx.tv.material3.Text(
            text = label,
            color = when {
                selected -> colors.onSecondaryContainer
                else -> colors.onSurface
            },
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}

@Composable
private fun ArtistTitle(name: String, logoUrl: String?) {
    if (logoUrl != null) {
        val context = LocalContext.current
        val request = remember(context, logoUrl) {
            ImageRequest.Builder(context)
                .data(logoUrl)
                .size(640, 160)
                .bitmapConfig(android.graphics.Bitmap.Config.ARGB_8888)
                .build()
        }
        val painter = rememberAsyncImagePainter(request)
        if (painter.state is AsyncImagePainter.State.Success) {
            Image(
                painter = painter,
                contentDescription = name,
                contentScale = ContentScale.Fit,
                alignment = Alignment.CenterStart,
                modifier = Modifier.widthIn(max = 320.dp).height(64.dp)
            )
            return
        }
    }
    androidx.tv.material3.Text(name, style = MaterialTheme.typography.headlineLarge, color = TextPrimary)
}

@Composable
private fun ArtistRadioButton(
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val shape = AuraShapes.control
    Box(
        modifier
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .clip(shape)
            .background(if (focused) TextPrimary else colors.primary)
            .border(3.dp, if (focused) TextPrimary else Color.Transparent, shape)
            .padding(horizontal = 18.dp, vertical = 10.dp)
    ) {
        androidx.tv.material3.Text(
            stringResource(R.string.action_radio),
            color = if (focused) Canvas else colors.onPrimary,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
        )
    }
}
