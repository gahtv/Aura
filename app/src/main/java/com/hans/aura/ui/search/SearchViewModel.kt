package com.hans.aura.ui.search

import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hans.aura.AuraApp
import com.hans.aura.R
import com.hans.aura.data.CatalogHit
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import com.hans.aura.data.Prefs
import com.hans.aura.ui.common.UiText
import com.hans.aura.ui.common.toUiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.hans.aura.data.SourceQueries
import com.hans.aura.model.Artist
import com.hans.aura.model.CollectionItem
import com.hans.aura.model.Track

private const val TAG = "AURA_SEARCH"
private const val DEBOUNCE_MS = 220L

/** How often an import job is polled, and for how long before it is called stuck. */
private const val JOB_POLL_MS = 2_000L
private const val JOB_MAX_POLLS = 450 // ~15 minutes

@Immutable
data class SearchUiState(
    val query: String = "",
    val tracks: List<Track>? = null,
    val albums: List<CollectionItem>? = null,
    val artists: List<Artist>? = null,
    val searching: Boolean = false,
    val recentSearches: List<String> = emptyList(),
    val error: UiText? = null,
    val catalog: CatalogUiState = CatalogUiState()
) {
    val allEmpty: Boolean
        get() = tracks.isNullOrEmpty() && albums.isNullOrEmpty() && artists.isNullOrEmpty()

    /** Nothing found anywhere — neither the library nor the catalog had a match. */
    val nothingAnywhere: Boolean
        get() = allEmpty && catalog.hits.isEmpty()
}

/**
 * "From the catalog" state: hits for the current query plus the import jobs the
 * user started from them, keyed by catalog album id.
 *
 * Only populated when [MusicSource.supportsCatalogImport] is true, so the
 * server-backed build never sees a hit and renders the screen it always has.
 */
data class CatalogUiState(
    val hits: List<CatalogHit> = emptyList(),
    val loading: Boolean = false,
    val imports: Map<String, CatalogImport> = emptyMap(),
    /** Incremented when an import finishes and the library should be re-read. */
    val libraryChangedTick: Int = 0,
    val error: UiText? = null
)

/** One in-flight (or finished) import, as the row shows it. */
data class CatalogImport(
    @param:StringRes val label: Int,
    val running: Boolean = true,
    val failed: Boolean = false
)

/**
 * Search execution and recent-search history.
 *
 * ONE getItems query (`Audio,MusicAlbum,MusicArtist,Playlist`) split client-side
 * by type — the three shelves are rendered stacked on one page, never as tabs.
 * Typing debounces; ENTER/resubmit runs immediately.
 *
 * When the installed source can import (`supportsCatalogImport`), the same term
 * also runs against the catalog and the import-job polling lives here, so the
 * screen stays a pure renderer of [SearchUiState].
 */
class SearchViewModel(private val app: AuraApp) : ViewModel() {

    private val _state = MutableStateFlow(SearchUiState(recentSearches = Prefs.recentSearches()))
    val state: StateFlow<SearchUiState> = _state.asStateFlow()

    private var searchJob: Job? = null

    /** One poller per catalog album, so repeated Imports cannot fork a second chain. */
    private val importJobs = mutableMapOf<String, Job>()

    private val userId: String get() = SourceQueries.session()?.userId ?: ""

    private val source: MusicSource? get() = MusicSources.current

    private val canImport: Boolean get() = source?.supportsCatalogImport == true

    fun onQueryChange(value: String) {
        if (value == _state.value.query) return
        _state.update { it.copy(query = value, error = null) }
        scheduleSearch(immediate = false)
    }

    /** Submit [raw]: record history, log the AURA_SEARCH hook, re-run. */
    fun submit() {
        val q = _state.value.query.trim()
        if (q.length >= 2) {
            _state.update { it.copy(recentSearches = Prefs.addRecentSearch(q)) }
        }
        val recent = _state.value.recentSearches.size
        Log.d(TAG, "query=$q recent=$recent")
        _state.update { it.copy(searching = q.length >= 2) }
        scheduleSearch(immediate = true)
    }

    fun retry() = scheduleSearch(immediate = true)

    fun removeRecent(term: String) {
        _state.update { it.copy(recentSearches = Prefs.removeRecentSearch(term)) }
    }

    fun clearRecent() {
        Prefs.clearRecentSearches()
        _state.update { it.copy(recentSearches = emptyList()) }
    }

    /**
     * Starts the import for [hit] and polls its job every [JOB_POLL_MS].
     *
     * A second tap on a row that is already importing (or already imported) is a
     * no-op; a failed import can be retried.
     */
    fun importCatalogAlbum(hit: CatalogHit) {
        val src = source ?: return
        if (src.supportsCatalogImport.not()) return
        val existing = _state.value.catalog.imports[hit.id]
        if (existing != null && !existing.failed) return
        if (importJobs[hit.id]?.isActive == true) return

        setImport(hit.id, CatalogImport(label = R.string.catalog_queued))
        Log.d(TAG, "import id=${hit.id} title=${hit.title}")
        importJobs[hit.id] = viewModelScope.launch {
            val jobId = withContext(Dispatchers.IO) {
                try {
                    src.importFromCatalog(hit.id)
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Exception) {
                    Log.w(TAG, "import id=${hit.id} start failed: ${e.message}")
                    null
                }
            }
            if (jobId.isNullOrBlank()) {
                Log.w(TAG, "import id=${hit.id} did not start")
                setImport(hit.id, CatalogImport(R.string.catalog_start_failed, running = false, failed = true))
                return@launch
            }
            pollImport(hit.id, jobId)
        }
    }

    private suspend fun pollImport(albumId: String, jobId: String) {
        repeat(JOB_MAX_POLLS) {
            delay(JOB_POLL_MS)
            val jobState = withContext(Dispatchers.IO) {
                try {
                    source?.catalogImportState(jobId)
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Exception) {
                    // Transient poll failure (offline, 5xx): keep retrying until JOB_MAX_POLLS.
                    Log.d(TAG, "import state poll failed (job=$jobId): ${e.message}", e)
                    null
                }
            } ?: return@repeat

            when (val label = jobLabel(jobState)) {
                null -> Unit
                R.string.catalog_ready -> {
                    // Drop the source's caches first, then let the screen ask the
                    // navigation host for a library refresh: the album has to be
                    // in /v1/library by the time Albums re-reads it.
                    withContext(Dispatchers.IO) {
                        try {
                            source?.refreshAll()
                        } catch (c: CancellationException) {
                            throw c
                        } catch (e: Exception) {
                            // Best-effort post-import cache refresh; libraryChangedTick still triggers a reload.
                            Log.w(TAG, "post-import refreshAll failed: ${e.message}")
                        }
                    }
                    _state.update { st ->
                        st.copy(
                            catalog = st.catalog.copy(
                                imports = st.catalog.imports + (albumId to CatalogImport(
                                    label = label,
                                    running = false
                                )),
                                libraryChangedTick = st.catalog.libraryChangedTick + 1
                            )
                        )
                    }
                    Log.d(TAG, "import id=$albumId ready")
                    return
                }
                else -> {
                    val failed = jobState in TERMINAL_FAILURES
                    setImport(albumId, CatalogImport(label, running = !failed, failed = failed))
                    if (failed) return
                }
            }
        }
        setImport(albumId, CatalogImport(R.string.catalog_still_working, running = false))
    }

    private fun setImport(albumId: String, value: CatalogImport) {
        _state.update { st ->
            st.copy(catalog = st.catalog.copy(imports = st.catalog.imports + (albumId to value)))
        }
    }

    private fun scheduleSearch(immediate: Boolean) {
        searchJob?.cancel()
        val query = _state.value.query.trim()
        if (query.length < 2) {
            _state.update {
                it.copy(
                    tracks = emptyList(), albums = emptyList(), artists = emptyList(),
                    searching = false, error = null,
                    catalog = it.catalog.copy(hits = emptyList(), loading = false, error = null)
                )
            }
            return
        }
        searchJob = viewModelScope.launch {
            if (!immediate) delay(DEBOUNCE_MS)
            runSearch(query)
            // The catalog half runs after the library half so local results paint
            // first; a slow index can never hold the shelves back.
            searchCatalog(query)
        }
    }

    private suspend fun runSearch(term: String) {
        _state.update { it.copy(searching = true) }
        try {
            val result = withContext(Dispatchers.IO) {
                SourceQueries.searchLibrary(term)
            }
            _state.update {
                it.copy(
                    tracks = result.items.filterIsInstance<Track>(),
                    albums = result.items.filterIsInstance<CollectionItem>(),
                    artists = result.items.filterIsInstance<Artist>(),
                    searching = false,
                    error = null
                )
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            Log.w(TAG, "search term=\"$term\" failed: ${e.message}")
            _state.update {
                it.copy(
                    tracks = emptyList(), albums = emptyList(), artists = emptyList(),
                    searching = false,
                    error = e.toUiText()
                )
            }
        }
    }

    /** Catalog hits for [term]; a no-op (and no network) for sources without one. */
    private suspend fun searchCatalog(term: String) {
        val src = source ?: return
        if (!src.supportsCatalogImport) return
        _state.update { it.copy(catalog = it.catalog.copy(loading = true, error = null)) }
        try {
            val hits = withContext(Dispatchers.IO) { src.catalogSearch(term) }
            Log.d(TAG, "catalog term=\"$term\" hits=${hits.size}")
            _state.update {
                it.copy(catalog = it.catalog.copy(hits = hits, loading = false, error = null))
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            Log.w(TAG, "catalog term=\"$term\" failed: ${e.message}")
            _state.update {
                it.copy(
                    catalog = it.catalog.copy(
                        hits = emptyList(),
                        loading = false,
                        error = e.toUiText(R.string.catalog_search_failed)
                    )
                )
            }
        }
    }

    override fun onCleared() {
        importJobs.values.forEach { it.cancel() }
        importJobs.clear()
        super.onCleared()
    }

    private companion object {
        /** Job states that mean "nothing more will happen without the user". */
        val TERMINAL_FAILURES = setOf("failed", "cancelled")

        /** Index job states -> the one line shown on the row. */
        @StringRes
        fun jobLabel(state: String): Int? = when (state.lowercase()) {
            "queued", "pending" -> R.string.catalog_queued
            "resolving" -> R.string.catalog_resolving
            "downloading" -> R.string.catalog_downloading
            "decrypting" -> R.string.catalog_decrypting
            "packaging" -> R.string.catalog_packaging
            "tagging" -> R.string.catalog_tagging
            "ingesting" -> R.string.catalog_ingesting
            "ready", "ready_partial" -> R.string.catalog_ready
            "failed" -> R.string.catalog_failed
            "cancelled" -> R.string.catalog_cancelled
            else -> null
        }
    }
}
