package com.hans.aura.ui.collection

import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hans.aura.AuraApp
import com.hans.aura.data.AtmosFilter
import com.hans.aura.data.SourceQueries
import com.hans.aura.model.Album
import com.hans.aura.model.Artist
import com.hans.aura.model.Track
import com.hans.aura.ui.common.UiText
import com.hans.aura.ui.common.toUiText
import com.hans.aura.util.runCatchingCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "AURA_ARTIST_VM"

@Immutable
data class ArtistUiState(
    val fetchedArtist: Artist? = null,
    val overview: String? = null,
    val albums: List<Album>? = null,
    val topTracks: List<Track>? = null,
    val similar: List<Artist>? = null,
    val atmosAlbumIds: Set<String> = emptySet(),
    val contentLoading: Boolean = true,
    val atmosLoading: Boolean = true,
    val atmosView: Boolean = false,
    val error: UiText? = null,
    val albumsError: UiText? = null,
    val topTracksError: UiText? = null,
    val similarError: UiText? = null,
    internal val atmosFilter: AtmosFilter = AtmosFilter()
) {
    fun shown(fallback: Artist): Artist = fetchedArtist ?: fallback

    val atmosOnly: Boolean
        get() = atmosView || atmosFilter.on

    val visibleAlbums: List<Album>
        get() = when {
            albums == null -> emptyList()
            atmosOnly -> albums.filter { it.id in atmosAlbumIds }
            else -> albums
        }

    val visibleTopTracks: List<Track>
        get() {
            val deduped = topTracks?.distinctBy { it.name.lowercase() to it.albumId } ?: return emptyList()
            return if (atmosOnly) {
                deduped.filter { it.albumId?.let { id -> id in atmosAlbumIds } == true }
            } else {
                deduped
            }
        }

    val loading: Boolean get() = albums == null && topTracks == null

    val hasContent: Boolean
        get() = visibleAlbums.isNotEmpty() || visibleTopTracks.isNotEmpty() || !similar.isNullOrEmpty()

    val focusContentSettled: Boolean
        get() = !contentLoading && (!atmosOnly || !atmosLoading)
}

class ArtistViewModel(
    private val app: AuraApp,
    private val artistId: String
) : ViewModel() {

    private val _state = MutableStateFlow(ArtistUiState(atmosFilter = app.container.atmosFilter))
    val state: StateFlow<ArtistUiState> = _state.asStateFlow()

    private var loadJob: Job? = null

    init {
        viewModelScope.launch {
            val albums = SourceQueries.cachedAlbums(DetailPresenter.artistAlbumsKey(artistId))
            val topTracks = SourceQueries.cachedTracks(DetailPresenter.artistTopTracksKey(artistId))
            val similar = SourceQueries.cachedArtists(DetailPresenter.artistSimilarKey(artistId))
            _state.update { it.copy(albums = albums, topTracks = topTracks, similar = similar) }
            load(force = false)
            scanAtmos()
        }
    }

    fun retry() = load(force = true)

    fun toggleAtmos() {
        _state.update { it.copy(atmosView = !it.atmosView) }
        Log.d(
            "AURA_ATMOS",
            "view=${if (_state.value.atmosView) "on" else "off"} kind=artist artist=$artistId"
        )
    }

    private fun load(force: Boolean) {
        loadJob?.cancel()
        _state.update {
            it.copy(
                contentLoading = true,
                error = null,
                albumsError = null,
                topTracksError = null,
                similarError = null
            )
        }
        loadJob = viewModelScope.launch {
            DetailPresenter.hydrateItem(artistId)?.let { full ->
                _state.update {
                    it.copy(
                        fetchedArtist = full as? Artist,
                        overview = DetailPresenter.overview((full as? Artist)?.overview)
                    )
                }
            }
            val failures = mutableListOf<Throwable>()
            if (force || _state.value.similar == null) {
                loadSection("similar", { DetailPresenter.loadSimilarArtists(artistId) }) {
                    _state.update { s -> s.copy(similar = it, similarError = null) }
                }?.let { e ->
                    failures.add(e)
                    _state.update { s -> s.copy(similarError = e.toUiText()) }
                }
            }
            if (force || _state.value.albums == null) {
                loadSection("albums", { DetailPresenter.loadArtistAlbums(artistId) }) {
                    _state.update { s -> s.copy(albums = it, albumsError = null) }
                }?.let { e ->
                    failures.add(e)
                    _state.update { s -> s.copy(albumsError = e.toUiText()) }
                }
            }
            if (force || _state.value.topTracks == null) {
                loadSection("top tracks", { DetailPresenter.loadArtistTopTracks(artistId) }) {
                    _state.update { s -> s.copy(topTracks = it, topTracksError = null) }
                }?.let { e ->
                    failures.add(e)
                    _state.update { s -> s.copy(topTracksError = e.toUiText()) }
                }
            }
            if (failures.isNotEmpty() && !_state.value.hasContent) {
                val error = failures.first()
                _state.update { it.copy(error = error.toUiText()) }
            }
        }.also { job ->
            job.invokeOnCompletion { cause ->
                if (cause !is CancellationException) _state.update { it.copy(contentLoading = false) }
            }
        }
    }

    private suspend fun <T> loadSection(
        label: String,
        request: suspend () -> T,
        apply: (T) -> Unit
    ): Throwable? = try {
        apply(request())
        null
    } catch (c: CancellationException) {
        throw c
    } catch (e: Exception) {
        Log.w(TAG, "artist=$artistId $label failed: ${e.message}")
        e
    }

    private fun scanAtmos() {
        viewModelScope.launch {
            runCatchingCancellable {
                withContext(Dispatchers.IO) { SourceQueries.atmosAlbumIds() }
            }.onSuccess { ids ->
                _state.update { it.copy(atmosAlbumIds = ids) }
                Log.d(
                    "AURA_ARTIST",
                    "state albums=${_state.value.albums?.size ?: -1} atmos=${ids.size}"
                )
            }.onFailure { Log.w(TAG, "atmos scan failed: ${it.message}") }
            _state.update { it.copy(atmosLoading = false) }
        }
    }
}
