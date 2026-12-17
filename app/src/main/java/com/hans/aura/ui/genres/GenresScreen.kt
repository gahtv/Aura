@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.hans.aura.ui.genres

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.tv.material3.MaterialTheme
import coil.compose.AsyncImage
import com.hans.aura.AuraApp
import com.hans.aura.R
import com.hans.aura.model.CollectionItem
import com.hans.aura.model.Genre
import com.hans.aura.data.Mixes
import com.hans.aura.ui.common.ArtworkCard
import com.hans.aura.ui.common.ErrorPane
import com.hans.aura.ui.common.TrackRow
import com.hans.aura.ui.common.resolve
import com.hans.aura.ui.common.url
import com.hans.aura.ui.library.BrowseFocus
import com.hans.aura.ui.library.BrowseGraph
import com.hans.aura.ui.library.BrowseRetry
import com.hans.aura.ui.library.browseItem
import com.hans.aura.ui.library.rememberBrowseFocus
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.Accent
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.FocusOutline
import com.hans.aura.ui.theme.SurfaceHigh
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary
import com.hans.aura.ui.theme.AuraShapes
import kotlinx.coroutines.launch

/**
 * Music genres, reached directly from the navigation rail.
 *
 * The genre list comes from the library's own tracks: there is no
 * GET /MusicGenres collection endpoint in the 12.4.0 spec (only
 * /MusicGenres/{name} and /MusicGenres/{name}/InstantMix), so it is
 * `getItems(IncludeItemTypes=Audio, Fields=Genres)` through LibraryFilter,
 * exactly like every other browse query, which keeps hidden libraries hidden.
 */
@Composable
fun GenresScreen(
    app: AuraApp,
    onBack: () -> Unit,
    onOpenGenre: (String) -> Unit,
    viewModel: GenresViewModel = viewModel(
        key = "genres:${com.hans.aura.data.SourceQueries.session()?.userId ?: "anon"}",
        factory = viewModelFactory { initializer { GenresViewModel(app) } }
    )
) {
    val session = com.hans.aura.data.SourceQueries.session() ?: return
    val serverUrl = session.serverUrl
    val state by viewModel.state.collectAsState()

    val genres = state.genres
    val retry = genres == null && state.error != null
    val first = genres?.firstOrNull()?.let { browseItem(it.id) } ?: BrowseRetry.takeIf { retry }
    val graph = remember(genres, retry) {
        val content = if (retry) listOf(listOf(BrowseRetry))
            else genres.orEmpty().map { browseItem(it.id) }.chunked(4)
        BrowseGraph(listOf(listOf(GenreBack)), content, first ?: GenreBack, rail = true)
    }
    val focus = rememberBrowseFocus("genres", graph, genres == null && !retry, first)

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(title = stringResource(R.string.genres_title), onBack = onBack, backModifier = focus.target(GenreBack))
        when {
            genres == null && state.error != null -> ErrorPane(
                message = stringResource(R.string.error_load),
                detail = state.error?.resolve(),
                onRetry = { viewModel.retry() },
                retryModifier = focus.target(BrowseRetry)
            )
            genres == null -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                androidx.tv.material3.Text(stringResource(R.string.loading), color = TextSecondary, fontSize = 16.sp)
            }
            genres.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                androidx.tv.material3.Text(stringResource(R.string.genres_empty), color = TextSecondary, fontSize = 16.sp)
            }
            else -> GenreGrid(
                genres = genres,
                serverUrl = serverUrl,
                focus = focus,
                onOpenGenre = onOpenGenre
            )
        }
    }
}

private val GenreTileHeight = 128.dp

/** The Genres tab's tile grid. */
@Composable
internal fun GenreGrid(
    genres: List<Genre>,
    serverUrl: String,
    focus: BrowseFocus,
    onOpenGenre: (String) -> Unit
) {
    val state = rememberLazyGridState()
    val indices = remember(genres) {
        genres.withIndex().associate { (index, item) -> browseItem(item.id) to index }
    }
    focus.Materialize(indices) { state.scrollToItem(it) }
    LazyVerticalGrid(
        columns = GridCells.Fixed(4),
        state = state,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            horizontal = 32.dp,
            vertical = AuraMotion.artworkFocusInset(GenreTileHeight)
        ),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        items(genres, key = { "genre_${it.id}" }) { genre ->
            val artUrl = genre.artwork?.url(serverUrl, maxWidth = 200)
            GenreTile(
                name = genre.name,
                artworkUrl = artUrl,
                modifier = focus.target(browseItem(genre.id)),
                onClick = { onOpenGenre(genre.name) }
            )
        }
        item {
            Spacer(Modifier.height(140.dp))
        }
    }
}

/**
 * One genre: its albums grid plus "Play genre radio" (Mixes.genreMix, which
 * hits GET /MusicGenres/{name}/InstantMix). Falls back to a track list when a
 * genre has no albums of its own.
 */
@Composable
fun GenreScreen(
    app: AuraApp,
    player: PlayerConnection,
    genreName: String,
    onBack: () -> Unit,
    onOpenCollection: (CollectionItem) -> Unit,
    viewModel: GenreAlbumsViewModel = viewModel(
        factory = viewModelFactory { initializer { GenreAlbumsViewModel(app, genreName) } }
    )
) {
    val session = com.hans.aura.data.SourceQueries.session() ?: return
    val state by viewModel.state.collectAsState()
    var radioBusy by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val current by player.current.collectAsState()
    // Atmos badges on the genre page cost no extra scan: the catalog is a
    // session-wide result already warmed by Home's "Your Atmos" shelf.
    val atmosAlbumIds = com.hans.aura.ui.common.rememberAtmosAlbumIds(session.userId)
    val albumList = state.visibleAlbums
    val trackList = state.visibleTracks
    val retry = state.loading && state.error != null
    val graph = remember(albumList, trackList, retry) {
        val content = when {
            retry -> listOf(listOf(BrowseRetry))
            albumList.isNotEmpty() -> albumList.map { browseItem(it.id) }.chunked(5)
            else -> trackList.map { listOf(browseItem(it.id)) }
        }
        BrowseGraph(listOf(listOf(GenreRadio, GenreBack)), content, GenreRadio, rail = true)
    }
    val focus = rememberBrowseFocus("genre_detail", graph)
    val gridState = rememberLazyGridState()
    val listState = rememberLazyListState()
    val indices = remember(albumList, trackList) {
        val items: List<com.hans.aura.model.MediaItem> = if (albumList.isNotEmpty()) albumList else trackList
        items.withIndex().associate { (index, item) -> browseItem(item.id) to index }
    }
    focus.Materialize(indices) {
        if (albumList.isNotEmpty()) gridState.scrollToItem(it) else listState.scrollToItem(it)
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 40.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                androidx.tv.material3.Text(
                    genreName, style = MaterialTheme.typography.displaySmall, color = TextPrimary
                )
                androidx.tv.material3.Text(
                    listOfNotNull(
                        state.albums?.let { pluralStringResource(R.plurals.album_count, it.size, it.size) },
                        state.tracks?.let { pluralStringResource(R.plurals.track_count, it.size, it.size) }
                    ).joinToString(" \u00B7 "),
                    fontSize = 13.sp, color = TextSecondary
                )
            }
            Spacer(Modifier.width(20.dp))
            RadioButton(
                label = stringResource(if (radioBusy) R.string.genres_radio_starting else R.string.genres_play_radio),
                modifier = focus.target(GenreRadio),
                onClick = {
                    if (radioBusy) return@RadioButton
                    radioBusy = true
                    scope.launch {
                        Mixes.playMix(
                            media = app.container.media,
                            player = player,
                            kind = Mixes.Kind.GENRE,
                            // The seed carries the genre NAME; the endpoint is
                            // /MusicGenres/{name}/InstantMix.
                            seed = Genre(id = "", name = genreName)
                        )
                        radioBusy = false
                    }
                }
            )
            Spacer(Modifier.width(12.dp))
            androidx.tv.material3.Button(onClick = onBack, modifier = focus.target(GenreBack)) {
                androidx.tv.material3.Text(stringResource(R.string.action_back))
            }
        }

        when {
            retry -> ErrorPane(
                message = stringResource(R.string.error_load),
                detail = state.error?.resolve(),
                onRetry = { viewModel.retry() },
                retryModifier = focus.target(BrowseRetry)
            )
            state.loading -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                androidx.tv.material3.Text(stringResource(R.string.loading), color = TextSecondary, fontSize = 16.sp)
            }
            albumList.isNotEmpty() -> LazyVerticalGrid(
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
                items(albumList, key = { "galb_${it.id}" }) { album ->
                    ArtworkCard(
                        item = album,
                        serverUrl = session.serverUrl,
                        size = 210.dp,
                        badge = if (album.id in atmosAlbumIds) "ATMOS" else null,
                        modifier = focus.target(browseItem(album.id)),
                        onClick = { onOpenCollection(album) }
                    )
                }
                item { Spacer(Modifier.height(140.dp)) }
            }
            trackList.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                androidx.tv.material3.Text(stringResource(R.string.genre_detail_empty), color = TextSecondary, fontSize = 16.sp)
            }
            else -> androidx.compose.foundation.lazy.LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp)
            ) {
                itemsIndexed(
                    items = trackList,
                    key = { _, track -> "gtrack_${track.id}" },
                    contentType = { _, _ -> "track" }
                ) { i, track ->
                    TrackRow(
                        index = i + 1,
                        track = track,
                        isCurrent = track.id == current?.id,
                        atmos = track.albumId?.let { it in atmosAlbumIds } == true,
                        onClick = { player.playQueue(trackList, i, resume = true) },
                        contentModifier = focus.target(browseItem(track.id))
                    )
                }
                item { Spacer(Modifier.height(140.dp)) }
            }
        }
    }
}

/** Screen title row with a Back button; D-pad reachable like every other header. */
@Composable
private fun ScreenHeader(title: String, onBack: () -> Unit, backModifier: Modifier) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 40.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        androidx.tv.material3.Text(
            title, style = MaterialTheme.typography.headlineLarge, color = TextPrimary,
            modifier = Modifier.weight(1f)
        )
        androidx.tv.material3.Button(onClick = onBack, modifier = backModifier) {
            androidx.tv.material3.Text(stringResource(R.string.action_back))
        }
    }
}

private const val GenreBack = "back"
private const val GenreRadio = "radio"

private val GenrePalette = listOf(
    Color(0xFF4A2545), // plum
    Color(0xFF1E3A5F), // deep navy
    Color(0xFF2E4A36), // forest
    Color(0xFF5C2B29), // crimson
    Color(0xFF3E3356), // indigo
    Color(0xFF5A3D1E), // amber-umber
    Color(0xFF1F4E5F), // teal
    Color(0xFF4C392B), // espresso
    Color(0xFF2D4356), // slate blue
    Color(0xFF543344), // berry
    Color(0xFF2B4C3F), // pine
    Color(0xFF4B3D1F)  // ochre
)

internal fun genreCardColor(name: String): Color =
    GenrePalette[(name.hashCode() and Int.MAX_VALUE) % GenrePalette.size]

/** Visual genre card: deterministic rich gradient + rotated cover thumbnail. */
@Composable
private fun GenreTile(
    name: String,
    artworkUrl: String?,
    modifier: Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) AuraMotion.artworkFocusedScale else 1f,
        animationSpec = AuraMotion.scheme.fastSpatialSpec(),
        label = "genreScale"
    )
    val base = remember(name) { genreCardColor(name) }
    val shape = AuraShapes.cardHero
    Box(
        modifier
            .height(GenreTileHeight)
            .fillMaxWidth()
            // onFocusChanged BEFORE clickable, or the flag never flips.
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            // Scale inside the focus target so bring-into-view sees stable bounds.
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(
                        if (focused) base.copy(alpha = 0.95f) else base,
                        Color(0xFF14110E)
                    )
                )
            )
            .then(if (focused) Modifier.border(3.dp, Accent, shape) else Modifier)
    ) {
        if (artworkUrl != null) {
            AsyncImage(
                model = artworkUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 10.dp, y = 10.dp)
                    .size(76.dp)
                    .graphicsLayer { rotationZ = 12f }
                    .clip(AuraShapes.card)
                    .background(SurfaceHigh)
            )
        }
        androidx.tv.material3.Text(
            text = name,
            color = TextPrimary,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 18.dp, top = 16.dp, end = 72.dp)
        )
    }
}

/** amber-filled action pill with a grey cursor ring when focused. */
@Composable
private fun RadioButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = AuraShapes.control
    Box(
        modifier
            // onFocusChanged BEFORE clickable (focus-ring ordering rule).
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .clip(shape)
            .background(if (focused) Color(0xCCE8A44C) else Accent)
            .border(3.dp, if (focused) FocusOutline else Color.Transparent, shape)
            .padding(horizontal = 18.dp, vertical = 10.dp)
    ) {
        androidx.tv.material3.Text(
            label,
            color = Color(0xFF191410),
            fontSize = 15.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold
        )
    }
}
