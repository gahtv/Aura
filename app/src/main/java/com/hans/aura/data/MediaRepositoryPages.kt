package com.hans.aura.data

import com.hans.aura.model.Album
import com.hans.aura.model.Artist
import com.hans.aura.model.MediaItem
import com.hans.aura.model.MediaPage
import com.hans.aura.model.Track
import com.hans.aura.util.AuraLog
import com.hans.aura.util.AuraTag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ---- Page stores -------------------------------------------------------

/** Paged list store: accumulated page for a screen key, or null. */
internal fun MediaRepository.rawCachedPage(key: String): PagedLibrary.Page? = pagedLibrary.get(key)

internal fun MediaRepository.rawStorePage(
    key: String,
    items: List<JellyfinItem>,
    total: Int,
    requiresRefresh: Boolean = false
) {
    pagedLibrary.put(key, items, total, requiresRefresh)
}

internal fun MediaRepository.cachedPageImpl(key: String): MediaPage<MediaItem>? = rawCachedPage(key)?.let {
    MediaPage(items = it.items.toDomainItems(), total = it.total)
}

internal fun MediaRepository.cachedPageRequiresRefreshImpl(key: String): Boolean =
    rawCachedPage(key)?.requiresRefresh == true

internal fun MediaRepository.hasCachedPageImpl(key: String): Boolean = rawCachedPage(key) != null

internal suspend fun MediaRepository.cachedLibraryPageImpl(key: String, sortBy: String): MediaPage<MediaItem>? {
    cachedPageImpl(key)?.let { return it }
    // Younger than any saved page, and as quick to read.
    if (index()?.isReady() == true) return null
    val cached = rawCached(key)
    if (cached.isNullOrEmpty()) return null
    val items = if (sortBy == "Random") cached.distinctBy { it.id } else cached
    rawStorePage(key, items, Int.MAX_VALUE, requiresRefresh = true)
    return MediaPage(items = items.toDomainItems(), total = Int.MAX_VALUE)
}

internal suspend fun MediaRepository.libraryPageImpl(
    key: String,
    kind: String,
    sortBy: String,
    desc: Boolean,
    likedOnly: Boolean,
    atmos: Boolean,
    letter: String?,
    startIndex: Int,
    limit: Int,
    replace: Boolean,
    valid: () -> Boolean = { true }
): MediaPage<MediaItem> = withContext(Dispatchers.IO) {
    val order = if (desc) "Descending" else "Ascending"
    val index = index()
    val revision = index?.revision?.value
    val favoriteWrites = index?.favoriteWrites
    var indexed = false
    // A like stored during the read, or the index being switched off, evicted this list
    // before it was put there.
    fun dropIfOutdated() {
        if (indexed && (favoriteWrites != index?.favoriteWrites || index?.isOn() == false)) pagedLibrary.evictWhere { it.startsWith(key) }
    }
    suspend fun fetchPage(offset: Int): ItemsResponse = index
        ?.libraryPage(kind, sortBy, desc, likedOnly, atmos, letter, offset, limit)
        .also { indexed = it != null } ?: when {
        atmos -> if (kind == "Tracks") {
            rawAtmosTracks(sortBy, desc, likedOnly, offset, limit)
        } else {
            rawAtmosAlbums(sortBy, desc, likedOnly, offset, limit)
        }
        likedOnly -> rawBrowseLiked(sortBy, order, offset, limit)
        letter != null -> rawLetterPage(kind, letter, offset, limit)
        kind == "Artists" -> MusicSources.current?.takeIf { !it.usesRepositoryBrowse }
            ?.artists(sortBy, order, limit, offset)
            ?: rawArtists(sortBy, order, limit, offset)
        kind == "Albums" -> rawBrowse(LibraryFilter.ItemsQuery(
            includeItemTypes = "MusicAlbum", recursive = true,
            sortBy = sortBy, sortOrder = order, limit = limit, startIndex = offset
        ))
        kind == "Tracks" -> rawBrowse(LibraryFilter.ItemsQuery(
            includeItemTypes = "Audio", recursive = true,
            sortBy = sortBy, sortOrder = order, limit = limit, startIndex = offset
        ))
        // Favorites first, each group in the chosen order.
        kind == "Playlists" -> rawBrowse(LibraryFilter.ItemsQuery(
            includeItemTypes = "Playlist", recursive = true,
            sortBy = if (sortBy == "Random") sortBy else "IsFavoriteOrLiked,$sortBy",
            sortOrder = if (sortBy == "Random") order else "Descending,$order",
            limit = limit, startIndex = offset
        ))
        else -> throw IllegalArgumentException("Unknown kind $kind")
    }
    if (sortBy == "Random") {
        val previous = if (replace) null else rawCachedPage(key)
        val merged = previous?.items.orEmpty().toMutableList()
        val seen = merged.mapTo(HashSet()) { it.id }
        var nextStartIndex = previous?.nextStartIndex ?: startIndex
        var remaining: Int
        do {
            val result = fetchPage(nextStartIndex)
            if (!valid()) throw CancellationException("stale library page")
            nextStartIndex += result.items.size
            remaining = if (result.items.isEmpty()) 0
                else (result.totalRecordCount - nextStartIndex).coerceAtLeast(0)
            val added = result.items.filter { seen.add(it.id) }
            merged.addAll(added)
            // The screen asks again on list growth, so skip pages that add no visible rows.
        } while (remaining > 0 && added.none { it.toDomainItem() != null })
        val items = merged.toDomainItems()
        val total = items.size + remaining
        pagedLibrary.put(key, merged, total, nextStartIndex = nextStartIndex)
        dropIfOutdated()
        if (!indexed) rawCache(key, merged.take(60))
        return@withContext MediaPage(items = items, total = total)
    }
    val result = fetchPage(startIndex)
    if (!valid()) throw CancellationException("stale library page")
    val previous = if (replace) emptyList() else rawCachedPage(key)?.items.orEmpty()
    val merged = if (replace) result.items else previous + result.items
    val total = if (letter != null && !indexed) {
        if (result.items.size < 60) startIndex + result.items.size else Int.MAX_VALUE
    } else {
        result.totalRecordCount
    }
    // A sync that landed during the read makes this page old already.
    rawStorePage(key, merged, total, requiresRefresh = indexed && revision != index?.revision?.value)
    dropIfOutdated()
    if (!indexed) rawCache(key, merged.take(60))
    MediaPage(items = merged.toDomainItems(), total = total)
}

// ---- Library paging raws -----------------------------------------------

internal suspend fun MediaRepository.rawBrowseLiked(
    sortBy: String,
    sortOrder: String,
    startIndex: Int,
    limit: Int
): ItemsResponse {
    MusicSources.current?.takeIf { it.ownsSessionData }?.let {
        return it.browseLiked(sortBy, sortOrder, startIndex, limit)
    }
    val uid = userId() ?: return ItemsResponse()
    return favorites.browseLiked(api(), uid, sortBy, sortOrder, startIndex, limit)
}

internal suspend fun MediaRepository.rawLetterPage(
    kind: String,
    letter: String,
    startIndex: Int,
    limit: Int
): ItemsResponse {
    MusicSources.current?.takeIf { it.ownsSessionData }?.let {
        return it.browse(
            LibraryFilter.ItemsQuery(
                includeItemTypes = if (kind == "Artists") "MusicArtist" else "MusicAlbum",
                limit = limit,
                startIndex = startIndex,
                nameStartsWithOrGreater = letter
            )
        )
    }
    val uid = userId() ?: return ItemsResponse()
    return if (kind == "Artists") {
        LibraryFilter.queryAlbumArtists(
            api(), uid, limit = limit, startIndex = startIndex, nameStartsWithOrGreater = letter
        )
    } else {
        rawBrowse(LibraryFilter.ItemsQuery(
            includeItemTypes = "MusicAlbum",
            limit = limit,
            startIndex = startIndex,
            nameStartsWithOrGreater = letter
        ))
    }
}

internal suspend fun MediaRepository.rawArtists(
    sortBy: String,
    sortOrder: String,
    limit: Int,
    startIndex: Int
): ItemsResponse = withContext(Dispatchers.IO) {
    val uid = userId() ?: return@withContext ItemsResponse()
    LibraryFilter.queryAlbumArtists(api(), uid, sortBy, sortOrder, limit, startIndex)
}

// ---- Domain-facing wrappers --------------------------------------------

suspend fun MediaRepository.recentlyPlayed(limit: Int = 20): List<MediaItem> = rawRecentlyPlayed(limit).toDomainItems()

suspend fun MediaRepository.recentArtists(limit: Int = 20): List<Artist> = rawRecentArtists(limit).toArtists()

suspend fun MediaRepository.cached(prefix: String): List<MediaItem>? = rawCached(prefix)?.toDomainItems()

suspend fun MediaRepository.browse(
    query: LibraryFilter.ItemsQuery,
    cachePrefix: String? = null
): MediaPage<MediaItem> = rawBrowse(query, cachePrefix).toDomainPage()

suspend fun MediaRepository.item(itemId: String): MediaItem? = rawItem(itemId)?.toDomainItem()

suspend fun MediaRepository.search(term: String, limit: Int = 60): MediaPage<MediaItem> =
    rawSearch(term, limit).toDomainPage()

suspend fun MediaRepository.genres(): List<com.hans.aura.model.Genre> = rawGenres().toGenres()

suspend fun MediaRepository.atmosAlbums(
    sortBy: String = "SortName",
    desc: Boolean = false,
    favoritesOnly: Boolean = false,
    startIndex: Int = 0,
    limit: Int = 60
): MediaPage<Album> = rawAtmosAlbums(sortBy, desc, favoritesOnly, startIndex, limit).toDomainPage().typed()

suspend fun MediaRepository.atmosTracks(
    sortBy: String = "SortName",
    desc: Boolean = false,
    favoritesOnly: Boolean = false,
    startIndex: Int = 0,
    limit: Int = 60
): MediaPage<Track> = rawAtmosTracks(sortBy, desc, favoritesOnly, startIndex, limit).toDomainPage().typed()

suspend fun MediaRepository.browseLiked(
    sortBy: String = "SortName",
    sortOrder: String = "Ascending",
    startIndex: Int = 0,
    limit: Int = 60
): MediaPage<Track> = rawBrowseLiked(sortBy, sortOrder, startIndex, limit).toDomainPage().typed()

/** Album ids carrying an E-AC-3 JOC track (one scan per session). */
suspend fun MediaRepository.atmosAlbumIds(): Set<String> = withContext(Dispatchers.IO) {
    MusicSources.current?.takeIf { !it.usesRepositoryBrowse }?.let { return@withContext it.atmosAlbumIds() }
    val uid = userId() ?: return@withContext emptySet()
    atmosCatalog.albumIds(api(), uid)
}

suspend fun MediaRepository.atmosCatalog(): AtmosCatalog.Catalog = withContext(Dispatchers.IO) {
    MusicSources.current?.takeIf { !it.usesRepositoryBrowse }?.let { return@withContext it.atmosCatalog() }
    val uid = userId() ?: return@withContext AtmosCatalog.Catalog()
    try {
        atmosCatalog.catalog(api(), uid)
    } catch (c: CancellationException) {
        throw c
    } catch (e: Exception) {
        AuraLog.w(AuraTag.ATMOS, "atmos catalog scan failed: ${e.message}", e)
        throw e
    }
}
