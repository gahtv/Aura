package com.hans.aura.data.plex

import android.util.Log
import com.hans.aura.data.AtmosCatalog
import com.hans.aura.data.ItemsResponse
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.hasAtmosStream
import com.hans.aura.data.toDomainItems
import com.hans.aura.model.MediaItem
import com.hans.aura.model.MediaPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

internal suspend fun PlexSource.browseImpl(
    query: LibraryFilter.ItemsQuery,
    cachePrefix: String?
): ItemsResponse = withContext(ioDispatcher) {
    val response = when {
        !query.searchTerm.isNullOrBlank() -> searchImpl(query.searchTerm, query.limit)
        !query.parentId.isNullOrBlank() -> browseParentChildren(query)
        !query.ids.isNullOrBlank() -> browseByIds(query)
        query.includeItemTypes.equals("Playlist", ignoreCase = true) -> browsePlaylists(
            sortBy = query.sortBy,
            sortOrder = query.sortOrder,
            startIndex = query.startIndex,
            limit = query.limit
        )
        query.filters.equals("IsFavorite", ignoreCase = true) &&
            query.includeItemTypes.equals("Audio", ignoreCase = true) -> browseLikedImpl(
            sortBy = query.sortBy,
            sortOrder = query.sortOrder,
            startIndex = query.startIndex,
            limit = query.limit
        )
        else -> browseSections(query)
    }
    if (cachePrefix != null) libraryCache.put(cachePrefix, response.items)
    response
}

internal suspend fun PlexSource.libraryPageImpl(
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
    valid: () -> Boolean
): MediaPage<MediaItem> = withContext(ioDispatcher) {
    val order = if (desc) "Descending" else "Ascending"
    val result = when {
        atmos -> if (kind == "Tracks") {
            atmosTracksImpl(sortBy, desc, likedOnly, startIndex, limit)
        } else {
            atmosAlbumsImpl(sortBy, desc, likedOnly, startIndex, limit)
        }
        likedOnly -> browseLikedImpl(sortBy, order, startIndex, limit)
        letter != null -> browseImpl(
            LibraryFilter.ItemsQuery(
                includeItemTypes = if (kind == "Artists") "MusicArtist" else "MusicAlbum",
                nameStartsWithOrGreater = letter,
                sortBy = "SortName",
                sortOrder = "Ascending",
                startIndex = startIndex,
                limit = limit
            ),
            cachePrefix = null
        )
        kind == "Artists" -> artists(sortBy, order, limit, startIndex)
        kind == "Albums" -> browseImpl(
            LibraryFilter.ItemsQuery(
                includeItemTypes = "MusicAlbum",
                sortBy = sortBy,
                sortOrder = order,
                startIndex = startIndex,
                limit = limit
            ),
            cachePrefix = null
        )
        kind == "Tracks" -> browseImpl(
            LibraryFilter.ItemsQuery(
                includeItemTypes = "Audio",
                sortBy = sortBy,
                sortOrder = order,
                startIndex = startIndex,
                limit = limit
            ),
            cachePrefix = null
        )
        kind == "Playlists" -> browsePlaylists(sortBy, order, startIndex, limit)
        else -> throw IllegalArgumentException("Unknown kind $kind")
    }
    if (!valid()) throw CancellationException("stale library page")
    val previous = if (replace) emptyList() else pagedLibrary.get(key)?.items.orEmpty()
    val merged = if (replace) {
        result.items.distinctBy { it.id }
    } else {
        (previous + result.items).distinctBy { it.id }
    }
    val appendedUnique = merged.size > previous.size
    val total = if (!replace && !appendedUnique && sortBy.equals("Random", ignoreCase = true)) {
        merged.size
    } else {
        result.totalRecordCount.coerceAtLeast(merged.size)
    }
    pagedLibrary.put(key, merged, total)
    libraryCache.put(key, merged.take(60))
    MediaPage(items = merged.toDomainItems(), total = total)
}

internal suspend fun PlexSource.searchImpl(term: String, limit: Int): ItemsResponse =
    withContext(ioDispatcher) {
        val trimmed = term.trim()
        if (trimmed.isBlank()) return@withContext ItemsResponse()
        val container = client.api.hubsSearch(query = trimmed, limit = limit).mediaContainer
        val items = container.hub
            .filter { it.type?.lowercase() in SUPPORTED_HUB_TYPES }
            .flatMap { hub -> recordAndMap(hub.metadata) }
            .distinctBy { it.id }
            .take(limit)
        ItemsResponse(items = items, totalRecordCount = items.size, startIndex = 0)
    }

internal suspend fun PlexSource.genresImpl(): List<JellyfinItem> = withContext(ioDispatcher) {
    val sections = activeMusicSections()
    val byName = LinkedHashMap<String, JellyfinItem>()
    for (section in sections) {
        val dirs = client.api.sectionGenres(section.id).mediaContainer.directory
        for (dir in dirs) {
            if (dir.title.isBlank()) continue
            if (dir.key.isNotBlank()) genreIdsByName[dir.title.lowercase()] = dir.key
            byName.putIfAbsent(dir.title.lowercase(), dir.toGenreItem())
        }
    }
    byName.values.sortedBy { it.name.lowercase() }
}

internal suspend fun PlexSource.browseLikedImpl(
    sortBy: String,
    sortOrder: String,
    startIndex: Int,
    limit: Int
): ItemsResponse = withContext(ioDispatcher) {
    val sections = activeMusicSections()
    if (sections.isEmpty()) return@withContext ItemsResponse()
    val sort = plexSort(sortBy, sortOrder)
    if (sections.size == 1) {
        val container = client.api.sectionAll(
            sectionId = sections.first().id,
            type = PLEX_TYPE_TRACK,
            sort = sort,
            userRatingMin = LIKED_RATING_MIN,
            start = startIndex,
            size = limit
        ).mediaContainer
        return@withContext toItemsResponse(container, startIndex)
    }
    val merged = sections.flatMap { section ->
        recordAndMap(
            client.api.sectionAll(
                sectionId = section.id,
                type = PLEX_TYPE_TRACK,
                sort = sort,
                userRatingMin = LIKED_RATING_MIN,
                start = 0,
                size = startIndex + limit
            ).mediaContainer.metadata
        )
    }
    ItemsResponse(
        items = merged.drop(startIndex).take(limit),
        totalRecordCount = merged.size,
        startIndex = startIndex
    )
}

internal suspend fun PlexSource.recentlyPlayedImpl(limit: Int): List<JellyfinItem> =
    withContext(ioDispatcher) {
        if (limit <= 0) return@withContext emptyList()
        val sections = activeMusicSections()
        if (sections.isEmpty()) return@withContext emptyList()
        sections.flatMap { section ->
            recordAndMap(
                client.api.sectionAll(
                    sectionId = section.id,
                    type = PLEX_TYPE_TRACK,
                    sort = "lastViewedAt:desc",
                    start = 0,
                    size = limit
                ).mediaContainer.metadata
            )
        }
            .sortedByDescending { it.userData?.lastPlayedDate.orEmpty() }
            .take(limit)
    }

internal suspend fun PlexSource.resolveGenreParam(genreName: String): String {
    val key = genreName.trim().lowercase()
    genreIdsByName[key]?.let { return it }
    genresImpl()
    return genreIdsByName[key] ?: genreName.trim()
}

private suspend fun PlexSource.browseParentChildren(query: LibraryFilter.ItemsQuery): ItemsResponse {
    val parentId = query.parentId.orEmpty()
    if (metadataCache[parentId]?.type.equals("playlist", ignoreCase = true)) {
        return browsePlaylistChildren(parentId, query.startIndex, query.limit)
    }
    return try {
        val container = client.api.metadataChildren(
            ratingKey = parentId,
            start = query.startIndex.takeIf { it > 0 },
            size = query.limit
        ).mediaContainer
        val mapped = toItemsResponse(container, query.startIndex)
        if (mapped.items.isNotEmpty()) mapped else {
            tryPlaylistChildrenFallback(parentId, query.startIndex, query.limit) ?: mapped
        }
    } catch (c: CancellationException) {
        throw c
    } catch (e: retrofit2.HttpException) {
        if (e.code() == 404) {
            tryPlaylistChildrenFallback(parentId, query.startIndex, query.limit) ?: throw e
        } else {
            throw e
        }
    }
}

private suspend fun PlexSource.browsePlaylistChildren(
    playlistId: String,
    startIndex: Int,
    limit: Int
): ItemsResponse {
    val items = playlistItemsImpl(playlistId)
    return ItemsResponse(
        items = items.drop(startIndex).take(limit),
        totalRecordCount = items.size,
        startIndex = startIndex
    )
}

private suspend fun PlexSource.tryPlaylistChildrenFallback(
    parentId: String,
    startIndex: Int,
    limit: Int
): ItemsResponse? = try {
    browsePlaylistChildren(parentId, startIndex, limit).takeIf { it.items.isNotEmpty() }
} catch (c: CancellationException) {
    throw c
} catch (e: Exception) {
    // Parent was not a playlist; preserve the original metadataChildren result or error.
    Log.d("AURA_PLEX", "playlist fallback failed parent=$parentId: ${e.message}")
    null
}

private suspend fun PlexSource.browseByIds(query: LibraryFilter.ItemsQuery): ItemsResponse {
    val ids = query.ids.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
    val items = ids.mapNotNull { id ->
        try {
            fetchMetadataRaw(id)?.toJellyfinItem()
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            // Best-effort single-id hydration; skip missing/deleted items so remaining pinned items load.
            Log.d("AURA_PLEX", "hydrate id=$id failed: ${e.message}")
            null
        }
    }
    return ItemsResponse(items = items, totalRecordCount = items.size, startIndex = 0)
}

private suspend fun PlexSource.browsePlaylists(
    sortBy: String,
    sortOrder: String,
    startIndex: Int,
    limit: Int
): ItemsResponse {
    val container = client.api.playlists(
        playlistType = "audio",
        sort = plexSort(sortBy, sortOrder),
        start = startIndex,
        size = limit
    ).mediaContainer
    return toItemsResponse(container, startIndex)
}

private suspend fun PlexSource.browseSections(query: LibraryFilter.ItemsQuery): ItemsResponse {
    val sections = activeMusicSections()
    if (sections.isEmpty()) return ItemsResponse()
    val plexType = when {
        query.includeItemTypes?.contains("MusicArtist", ignoreCase = true) == true -> PLEX_TYPE_ARTIST
        query.includeItemTypes?.contains("MusicAlbum", ignoreCase = true) == true -> PLEX_TYPE_ALBUM
        else -> PLEX_TYPE_TRACK
    }
    val sort = plexSort(query.sortBy, query.sortOrder)
    val genreParam = query.genres?.takeIf { it.isNotBlank() }?.let { resolveGenreParam(it) }
    val artistParam = (query.artistIds ?: query.albumArtistIds)?.substringBefore(',')?.takeIf { it.isNotBlank() }
    val letter = query.nameStartsWithOrGreater?.takeIf { it.isNotBlank() }

    if (sections.size == 1 && letter == null) {
        val container = client.api.sectionAll(
            sectionId = sections.first().id,
            type = plexType,
            sort = sort,
            genre = genreParam,
            artistId = artistParam,
            start = query.startIndex,
            size = query.limit
        ).mediaContainer
        return toItemsResponse(container, query.startIndex)
    }

    val all = sections.flatMap { section ->
        recordAndMap(
            client.api.sectionAll(
                sectionId = section.id,
                type = plexType,
                sort = sort,
                genre = genreParam,
                artistId = artistParam,
                start = 0,
                size = if (letter != null) LETTER_SCAN_LIMIT else query.startIndex + query.limit
            ).mediaContainer.metadata
        )
    }
    val filtered = if (letter != null) {
        val prefix = letter.lowercase()
        all.filter { (it.sortName ?: it.name).lowercase() >= prefix }
    } else {
        all
    }
    return ItemsResponse(
        items = filtered.drop(query.startIndex).take(query.limit),
        totalRecordCount = filtered.size,
        startIndex = query.startIndex
    )
}

internal fun plexSort(sortBy: String, sortOrder: String): String {
    val primary = sortBy.split(',').lastOrNull {
        !it.equals("IsFavoriteOrLiked", ignoreCase = true)
    }?.trim().orEmpty()
    val dir = if (sortOrder.split(',').lastOrNull()?.equals("Descending", ignoreCase = true) == true) {
        "desc"
    } else {
        "asc"
    }
    return when (primary.lowercase()) {
        "random" -> "random"
        "datecreated", "addedat" -> "addedAt:$dir"
        "dateplayed", "lastviewedat" -> "lastViewedAt:$dir"
        "playcount", "viewcount" -> "viewCount:$dir"
        "productionyear", "year" -> "year:$dir"
        else -> "titleSort:$dir"
    }
}

internal suspend fun PlexSource.atmosCatalogImpl(): AtmosCatalog.Catalog = withContext(ioDispatcher) {
    val cacheKey = LibraryFilter.cacheSuffix()
    cachedAtmosCatalogs[cacheKey]?.let {
        atmosFilter.adopt(it)
        return@withContext it
    }
    val sections = activeMusicSections()
    if (sections.isEmpty()) return@withContext AtmosCatalog.Catalog()
    val albumIds = LinkedHashSet<String>()
    val trackIds = LinkedHashSet<String>()
    for (section in sections) {
        var offset = 0
        while (true) {
            val container = client.api.sectionAll(
                sectionId = section.id,
                type = PLEX_TYPE_TRACK,
                start = offset,
                size = ATMOS_SCAN_PAGE_SIZE
            ).mediaContainer
            val batch = recordAndMap(container.metadata)
            if (batch.isEmpty()) break
            for (track in batch) {
                if (track.hasAtmosStream()) {
                    trackIds += track.id
                    track.albumId?.takeIf { it.isNotBlank() }?.let { albumIds += it }
                }
            }
            offset += batch.size
            val total = container.totalSize ?: offset
            if (offset >= total || batch.size < ATMOS_SCAN_PAGE_SIZE) break
        }
    }
    val catalog = AtmosCatalog.Catalog(albumIds = albumIds, trackIds = trackIds)
    cachedAtmosCatalogs[cacheKey] = catalog
    atmosFilter.adopt(catalog)
    catalog
}

internal suspend fun PlexSource.atmosAlbumsImpl(
    sortBy: String,
    desc: Boolean,
    favoritesOnly: Boolean,
    startIndex: Int,
    limit: Int
): ItemsResponse = withContext(ioDispatcher) {
    val ids = atmosCatalogImpl().albumIds
    if (ids.isEmpty()) return@withContext ItemsResponse()
    val all = hydrateCatalogIds(ids)
        .filter { !favoritesOnly || it.userData?.isFavorite == true }
        .sortAtmosItems(sortBy, desc)
    ItemsResponse(
        items = all.drop(startIndex).take(limit),
        totalRecordCount = all.size,
        startIndex = startIndex
    )
}

internal suspend fun PlexSource.atmosTracksImpl(
    sortBy: String,
    desc: Boolean,
    favoritesOnly: Boolean,
    startIndex: Int,
    limit: Int
): ItemsResponse = withContext(ioDispatcher) {
    val ids = atmosCatalogImpl().trackIds
    if (ids.isEmpty()) return@withContext ItemsResponse()
    val all = hydrateCatalogIds(ids)
        .filter { !favoritesOnly || it.userData?.isFavorite == true }
        .sortAtmosItems(sortBy, desc)
    ItemsResponse(
        items = all.drop(startIndex).take(limit),
        totalRecordCount = all.size,
        startIndex = startIndex
    )
}

private suspend fun PlexSource.hydrateCatalogIds(ids: Set<String>): List<JellyfinItem> {
    val missing = ids.filter { !metadataCache.containsKey(it) }
    for (chunk in missing.chunked(METADATA_BATCH_SIZE)) {
        try {
            val container = client.api.metadata(chunk.joinToString(",")).mediaContainer
            recordAndMap(container.metadata)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            // Fall back per-id only if a chunk fails (e.g. a deleted item in the batch).
            Log.d("AURA_PLEX", "metadata batch size=${chunk.size} failed: ${e.message}")
            for (id in chunk) {
                try {
                    client.api.metadata(id).mediaContainer.metadata.firstOrNull()?.let(::recordMetadata)
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Exception) {
                    // Skip missing/deleted item so remaining Atmos entries still render.
                    Log.d("AURA_PLEX", "metadata id=$id failed: ${e.message}")
                }
            }
        }
    }
    return ids.mapNotNull { metadataCache[it]?.toJellyfinItem() }
}

private fun List<JellyfinItem>.sortAtmosItems(sortBy: String, desc: Boolean): List<JellyfinItem> {
    val primary = sortBy.split(',').lastOrNull {
        !it.equals("IsFavoriteOrLiked", ignoreCase = true)
    }?.trim().orEmpty().lowercase()
    if (primary == "random") return shuffled()
    val comparator: Comparator<JellyfinItem> = when (primary) {
        "runtime", "length" -> compareBy<JellyfinItem> { it.runTimeTicks ?: 0L }
        "album" -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.album ?: it.name }
        "albumartist", "artist" -> compareBy(String.CASE_INSENSITIVE_ORDER) {
            it.albumArtist ?: it.artists?.firstOrNull().orEmpty()
        }
        "productionyear", "year" -> compareBy<JellyfinItem> { it.year ?: 0 }
        "datecreated", "addedat" -> compareBy<JellyfinItem> { it.dateCreated.orEmpty() }
        "dateplayed", "lastviewedat" -> compareBy<JellyfinItem> { it.userData?.lastPlayedDate.orEmpty() }
        "playcount", "viewcount" -> compareBy<JellyfinItem> { it.userData?.playCount ?: 0 }
        else -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.sortName ?: it.name }
    }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.sortName ?: it.name }
    return if (desc) sortedWith(comparator.reversed()) else sortedWith(comparator)
}

private const val LIKED_RATING_MIN = 8
private const val LETTER_SCAN_LIMIT = 500
private const val ATMOS_SCAN_PAGE_SIZE = 500
private const val METADATA_BATCH_SIZE = 100
private val SUPPORTED_HUB_TYPES = setOf("artist", "album", "track", "playlist")
