package com.hans.aura.data

import com.hans.aura.model.Album
import com.hans.aura.model.Artist
import com.hans.aura.model.MediaPage
import com.hans.aura.model.Track
import com.hans.aura.util.AuraLog
import com.hans.aura.util.AuraTag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import retrofit2.HttpException

internal const val DEFAULT_LAUNCHER_SEARCH_TIMEOUT_MS = 2_500L

// ---- Browse ------------------------------------------------------------

internal suspend fun MediaRepository.rawRecentlyPlayed(limit: Int = 20): List<JellyfinItem> = withContext(Dispatchers.IO) {
    val uid = userId() ?: return@withContext emptyList()
    if (limit <= 0) return@withContext emptyList()
    LibraryFilter.queryItems(api(), uid, LibraryFilter.ItemsQuery(
        includeItemTypes = "Audio", filters = "IsPlayed",
        sortBy = "DatePlayed", sortOrder = "Descending", limit = limit
    )).items
}

internal suspend fun MediaRepository.rawRecentArtists(limit: Int = 20): List<JellyfinItem> = withContext(Dispatchers.IO) {
    val uid = userId() ?: return@withContext emptyList()
    if (limit <= 0) return@withContext emptyList()
    val ids = rawRecentlyPlayed(maxOf(100, limit)).asSequence().flatMap { track ->
        track.artistItems.orEmpty().filter { it.id.isNotBlank() }
            .ifEmpty { track.albumArtists.orEmpty().filter { it.id.isNotBlank() } }
            .asSequence()
    }.map { it.id }.distinct().take(limit).toList()
    if (ids.isEmpty()) return@withContext emptyList()

    val artists = LibraryFilter.queryItems(api(), uid, LibraryFilter.ItemsQuery(
        includeItemTypes = "MusicArtist", ids = ids.joinToString(","), limit = limit
    )).items.associateBy { it.id }
    ids.mapNotNull { artists[it] }
}

/**
 * Last cached copy of [prefix] (null when absent or past the 24h TTL).
 *
 * [LibraryCache] / [PagedLibrary] append the library-selection suffix
 * themselves, so callers pass the plain, stable key ("home_recent:…").
 */
internal suspend fun MediaRepository.rawCached(prefix: String): List<JellyfinItem>? = libraryCache.get(prefix)

/** Stores a browse result under [prefix] (TTL + selection scoped). */
internal fun MediaRepository.rawCache(prefix: String, items: List<JellyfinItem>) {
    if (items !is IndexAnswer) libraryCache.put(prefix, items)
}

/**
 * Runs a browse query through [LibraryFilter] (hidden libraries excluded)
 * and caches it under [cachePrefix] when one is given.
 */
internal suspend fun MediaRepository.rawBrowse(
    query: LibraryFilter.ItemsQuery,
    cachePrefix: String? = null
): ItemsResponse = withContext(Dispatchers.IO) {
    MusicSources.current?.takeIf { !it.usesRepositoryBrowse }?.let { return@withContext it.browse(query, cachePrefix) }
    val uid = userId() ?: return@withContext ItemsResponse()
    if (query.parentId != null && SmartPlaylists.isSmart(query.parentId)) {
        return@withContext smartTracks(query.parentId).let { ItemsResponse(it, it.size) }
    }
    val result = index()?.browse(query) ?: LibraryFilter.queryItems(api(), uid, query)
    if (cachePrefix != null && result.items.isNotEmpty()) {
        rawCache(cachePrefix, result.items)
    }
    result
}

/** Item detail (never filtered: detail screens must open for any id). */
internal suspend fun MediaRepository.rawItem(itemId: String): JellyfinItem? = withContext(Dispatchers.IO) {
    MusicSources.current?.takeIf { !it.usesRepositoryBrowse }?.let { return@withContext it.item(itemId) }
    val uid = userId() ?: return@withContext null
    if (SmartPlaylists.isSmart(itemId)) return@withContext smartItem(itemId)
    try {
        api().getItem(itemId = itemId, userId = uid)
    } catch (e: HttpException) {
        // HTTP 404 legitimately means the item does not exist; propagate other server/network errors.
        if (e.code() == 404) null else throw e
    }
}

// ---- Artist ------------------------------------------------------------

/** Albums by an album artist, both FLAC and Atmos copies (no dedupe). */
internal suspend fun MediaRepository.rawArtistAlbums(artistId: String, limit: Int = 100): List<JellyfinItem> =
    withContext(Dispatchers.IO) {
        MusicSources.current?.takeIf { !it.usesRepositoryBrowse }?.let { return@withContext it.artistAlbums(artistId, limit) }
        val uid = userId() ?: return@withContext emptyList()
        LibraryFilter.queryItems(
            api(), uid,
            LibraryFilter.ItemsQuery(
                includeItemTypes = "MusicAlbum",
                albumArtistIds = artistId,
                recursive = true,
                sortBy = "ProductionYear",
                sortOrder = "Descending",
                limit = limit
            )
        ).items
    }

/** Most-played tracks of an album artist. */
internal suspend fun MediaRepository.rawArtistTopTracks(artistId: String, limit: Int = 10): List<JellyfinItem> =
    withContext(Dispatchers.IO) {
        MusicSources.current?.takeIf { !it.usesRepositoryBrowse }?.let { return@withContext it.artistTopTracks(artistId, limit) }
        val uid = userId() ?: return@withContext emptyList()
        LibraryFilter.queryItems(
            api(), uid,
            LibraryFilter.ItemsQuery(
                includeItemTypes = "Audio",
                albumArtistIds = artistId,
                recursive = true,
                sortBy = "PlayCount",
                sortOrder = "Descending",
                limit = limit
            )
        ).items
    }

internal suspend fun MediaRepository.rawSimilarArtists(artistId: String, limit: Int = 20): List<JellyfinItem> =
    withContext(Dispatchers.IO) {
        MusicSources.current?.takeIf { it.ownsSessionData }?.let { return@withContext it.similarArtists(artistId, limit) }
        val uid = userId() ?: return@withContext emptyList()
        api().getSimilarArtists(artistId, uid, limit = limit).items
    }

// ---- Search / genres ---------------------------------------------------

/** One query across tracks, albums, artists and playlists (split by caller). */
internal suspend fun MediaRepository.rawSearch(term: String, limit: Int = 60): ItemsResponse = withContext(Dispatchers.IO) {
    MusicSources.current?.takeIf { !it.usesRepositoryBrowse }?.let { return@withContext it.search(term, limit) }
    val uid = userId() ?: return@withContext ItemsResponse()
    val query = LibraryFilter.ItemsQuery(
        includeItemTypes = "Audio,MusicAlbum,MusicArtist,Playlist",
        recursive = true,
        searchTerm = term,
        sortBy = "SortName",
        sortOrder = "Ascending",
        limit = limit
    )
    index()?.browse(query) ?: LibraryFilter.queryItems(api(), uid, query)
}

/**
 * Activity-free search (e.g. TV launcher suggestions): refreshes a stale
 * library list before filtering, serves from the local index only while its
 * snapshot is fresh, and falls back to a bounded concurrent filtered server
 * query otherwise (kicking off a background index sync when enabled).
 * Foreground network work is bounded by [timeoutMs] so a stalled server or
 * library neither blocks cached suggestions nor drops completed matches.
 */
internal suspend fun MediaRepository.rawSearchFresh(
    term: String,
    limit: Int = 15,
    maxAgeMs: Long = LibraryIndexSync.MIN_INTERVAL_MS,
    timeoutMs: Long = launcherSearchTimeoutMs
): ItemsResponse = withContext(Dispatchers.IO) {
    val query = LibraryFilter.ItemsQuery(
        includeItemTypes = "Audio,MusicAlbum,MusicArtist,Playlist",
        recursive = true,
        searchTerm = term,
        limit = limit
    )
    MusicSources.current?.takeIf { !it.usesRepositoryBrowse }?.let { return@withContext it.browse(query, null) }
    val initiatingSession = sessionProvider() ?: return@withContext ItemsResponse()
    val uid = initiatingSession.userId
    val api = api()
    val isStillCurrent = {
        val current = sessionProvider()
        current != null &&
            current.userId == initiatingSession.userId &&
            current.serverUrl == initiatingSession.serverUrl
    }
    val deadlineNs = System.nanoTime() + timeoutMs * 1_000_000L
    fun remainingMs(): Long = ((deadlineNs - System.nanoTime()) / 1_000_000L).coerceAtLeast(0L)

    if (LibraryFilter.hidden().isNotEmpty() && remainingMs() > 0L) {
        try {
            val refreshed = withTimeoutOrNull(remainingMs()) {
                LibraryFilter.refreshLibraryListIfStale(api, uid, maxAgeMs, shouldCommit = isStillCurrent)
            }
            if (refreshed == null) {
                AuraLog.w(AuraTag.LIBS, "launcher search library list refresh timed out")
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            AuraLog.w(AuraTag.LIBS, "launcher search library list refresh failed: ${e.message}")
        }
    }
    if (!isStillCurrent()) return@withContext ItemsResponse()

    val localIndex = index()
    if (localIndex != null) {
        localIndex.browse(query, maxAgeMs = maxAgeMs)?.let { return@withContext it }
        if (localIndex.isOn()) localIndex.refresh()
    }

    val serverBudgetMs = remainingMs()
    val serverResult = if (serverBudgetMs > 0L) {
        try {
            LibraryFilter.queryItemsBounded(api, uid, query, serverBudgetMs)
        } catch (c: CancellationException) {
            throw c
        } catch (serverError: Exception) {
            if (!isStillCurrent()) return@withContext ItemsResponse()
            return@withContext localIndex?.browse(query) ?: throw serverError
        }
    } else null
    if (!isStillCurrent()) return@withContext ItemsResponse()
    serverResult ?: localIndex?.browse(query) ?: ItemsResponse()
}

/**
 * Genres actually carried by tracks — never the server's MusicGenre table
 * (it keeps every genre ever seen and most entries match nothing).
 * Cached under "genres:<userId>".
 */
internal suspend fun MediaRepository.rawGenres(): List<JellyfinItem> = withContext(Dispatchers.IO) {
    MusicSources.current?.takeIf { it.ownsSessionData }?.let { return@withContext it.genres() }
    val uid = userId() ?: return@withContext emptyList()
    index()?.genres()?.let { return@withContext it }
    libraryCache.get("genres:$uid")?.let { return@withContext it }

    val genreArt = LinkedHashMap<String, Pair<String?, String?>>()
    var start = 0
    var total = Int.MAX_VALUE
    var pages = 0
    while (start < total && pages < 12) {
        val result = try {
            LibraryFilter.queryItems(
                api(), uid,
                LibraryFilter.ItemsQuery(
                    includeItemTypes = "Audio",
                    recursive = true,
                    sortBy = "SortName",
                    sortOrder = "Ascending",
                    limit = 500,
                    startIndex = start,
                    fields = "Genres"
                )
            )
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            if (pages == 0) throw e
            // Best-effort genre-artwork scan: stop paging and return the genres already collected.
            AuraLog.w(AuraTag.GENRES, "genre scan page start=$start failed: ${e.message}")
            break
        }
        result.items.forEach { item ->
            val artPair = (item.albumId ?: item.id) to (item.albumPrimaryImageTag ?: item.primaryImageTag)
            item.genres.orEmpty().forEach { g ->
                val clean = g.trim()
                if (clean.isNotBlank() && !genreArt.containsKey(clean)) {
                    genreArt[clean] = if (artPair.second != null) artPair else (null to null)
                }
            }
        }
        if (result.items.isEmpty()) break
        total = result.totalRecordCount
        start += result.items.size
        pages++
    }
    val items = genreArt.entries.sortedBy { it.key.lowercase() }.map { (name, art) ->
        JellyfinItem(
            id = "genre:$name",
            name = name,
            type = "MusicGenre",
            albumId = art.first,
            albumPrimaryImageTag = art.second
        )
    }
    libraryCache.put("genres:$uid", items)
    AuraLog.i(AuraTag.GENRES, "scanned=$start distinct=${items.size} pages=$pages")
    items
}

// ---- Atmos raws --------------------------------------------------------

internal suspend fun MediaRepository.rawAtmosAlbums(
    sortBy: String = "SortName",
    desc: Boolean = false,
    favoritesOnly: Boolean = false,
    startIndex: Int = 0,
    limit: Int = 60
): ItemsResponse = withContext(Dispatchers.IO) {
    MusicSources.current?.takeIf { !it.usesRepositoryBrowse }?.let { return@withContext it.atmosAlbums(sortBy, desc, favoritesOnly, startIndex, limit) }
    val uid = userId() ?: return@withContext ItemsResponse()
    atmosBrowse.albums(api(), uid, sortBy, desc, favoritesOnly, startIndex, limit)
}

internal suspend fun MediaRepository.rawAtmosTracks(
    sortBy: String = "SortName",
    desc: Boolean = false,
    favoritesOnly: Boolean = false,
    startIndex: Int = 0,
    limit: Int = 60
): ItemsResponse = withContext(Dispatchers.IO) {
    MusicSources.current?.takeIf { !it.usesRepositoryBrowse }?.let { return@withContext it.atmosTracks(sortBy, desc, favoritesOnly, startIndex, limit) }
    val uid = userId() ?: return@withContext ItemsResponse()
    atmosBrowse.tracks(api(), uid, sortBy, desc, favoritesOnly, startIndex, limit)
}

// ---- Artist wrappers ---------------------------------------------------

suspend fun MediaRepository.artists(
    sortBy: String = "SortName",
    sortOrder: String = "Ascending",
    limit: Int = 100,
    startIndex: Int = 0
): MediaPage<Artist> = withContext(Dispatchers.IO) {
    val raw = MusicSources.current?.takeIf { !it.usesRepositoryBrowse }?.artists(sortBy, sortOrder, limit, startIndex)
        ?: rawArtists(sortBy, sortOrder, limit, startIndex)
    raw.toDomainPage().typed()
}

suspend fun MediaRepository.artistAlbums(artistId: String, limit: Int = 100): List<Album> =
    rawArtistAlbums(artistId, limit).toAlbums()

suspend fun MediaRepository.artistTopTracks(artistId: String, limit: Int = 10): List<Track> =
    rawArtistTopTracks(artistId, limit).toTracks()

suspend fun MediaRepository.similarArtists(artistId: String, limit: Int = 20): List<Artist> =
    rawSimilarArtists(artistId, limit).toArtists()
