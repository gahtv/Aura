package com.hans.aura.data

import android.util.Log
import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Browse query (shelves, library tabs, search): honours the hidden set.
 * A query already scoped to a parent (album tracklist, playlist tracks) or
 * to a known id set (Atmos hydration) is passed through untouched — that is
 * a direct item lookup, not a browse.
 */
internal suspend fun queryItemsImpl(api: JellyfinApi, userId: String, q: LibraryFilter.ItemsQuery): ItemsResponse {
    // Playlists are user-owned virtual content, not library content: hiding
    // a music library must not hide the playlists tab.
    if (!LibraryFilter.isActive() || q.parentId != null || q.ids != null || q.includeItemTypes == "Playlist") {
        return api.getItems(
            userId = userId,
            includeItemTypes = q.includeItemTypes,
            excludeItemTypes = q.excludeItemTypes,
            genres = q.genres,
            filters = q.filters,
            enableUserData = q.enableUserData,
            recursive = q.recursive,
            parentId = q.parentId,
            artistIds = q.artistIds,
            albumArtistIds = q.albumArtistIds,
            searchTerm = q.searchTerm,
            ids = q.ids,
            sortBy = q.sortBy,
            sortOrder = q.sortOrder,
            limit = q.limit,
            startIndex = q.startIndex,
            fields = q.fields,
            imageTypeLimit = q.imageTypeLimit,
            nameStartsWithOrGreater = q.nameStartsWithOrGreater
        )
    }
    val libs = LibraryFilter.librariesFor(q.includeItemTypes)
    if (libs.isEmpty()) {
        // Everything hidden: return nothing rather than falling back to an
        // unfiltered query that would show what the user just switched off.
        Log.w(LIBS_TAG, "all libraries hidden — returning empty result for ${q.includeItemTypes}")
        return ItemsResponse()
    }
    if (q.limit > 0 && q.sortBy in INCREMENTAL_CURSOR_SORTS && q.searchTerm == null) {
        val cursorQuery = q.copy(fields = withSortName(q.fields))
        val playlists = q.includeItemTypes?.contains("Playlist", ignoreCase = true) == true
        LibraryFilter.cursorStore.logStrategy(q.includeItemTypes, libs)
        return LibraryFilter.cursorStore.cursorPage(api, userId, q, libs, sourceCount = libs.size + if (playlists) 1 else 0) { index, offset, count ->
            if (index < libs.size) {
                queryItemsImpl(api, userId, cursorQuery.copy(parentId = libs[index].id, startIndex = offset, limit = count))
            } else {
                queryItemsImpl(api, userId, LibraryFilter.ItemsQuery(includeItemTypes = "Playlist", filters = q.filters,
                    enableUserData = q.enableUserData, searchTerm = q.searchTerm, sortBy = q.sortBy,
                    sortOrder = q.sortOrder, limit = count, startIndex = offset, fields = cursorQuery.fields,
                    imageTypeLimit = q.imageTypeLimit, nameStartsWithOrGreater = q.nameStartsWithOrGreater))
            }
        }
    }
    val perLibraryLimit = (q.startIndex + q.limit).coerceAtMost(MAX_FETCH_PER_LIBRARY)
    val fields = fieldsForMerge(q.fields, q.sortBy)
    val responses = libs.map { lib ->
        runCatching {
            api.getItems(
                userId = userId,
                includeItemTypes = q.includeItemTypes,
                excludeItemTypes = q.excludeItemTypes,
                genres = q.genres,
                filters = q.filters,
                enableUserData = q.enableUserData,
                recursive = q.recursive,
                parentId = lib.id,
                artistIds = q.artistIds,
                albumArtistIds = q.albumArtistIds,
                searchTerm = q.searchTerm,
                ids = q.ids,
                sortBy = q.sortBy,
                sortOrder = q.sortOrder,
                limit = perLibraryLimit,
                startIndex = 0,
                fields = fields,
                imageTypeLimit = q.imageTypeLimit,
                nameStartsWithOrGreater = q.nameStartsWithOrGreater
            )
        }.onFailure {
            if (it is CancellationException) throw it
            Log.w(LIBS_TAG, "library \"${lib.name}\" (${lib.id}) query failed: ${it.message}")
        }
    }
    // Mixed-type queries (search) also ask for Playlists, which live in the
    // server's virtual playlists view rather than inside a music library —
    // without this they would vanish from results once anything is hidden.
    val playlists = if (q.includeItemTypes?.contains("Playlist", ignoreCase = true) == true) {
        listOf(
            runCatching {
                api.getItems(
                    userId = userId,
                    includeItemTypes = "Playlist",
                    filters = q.filters,
                    enableUserData = q.enableUserData,
                    recursive = true,
                    searchTerm = q.searchTerm,
                    sortBy = q.sortBy,
                    sortOrder = q.sortOrder,
                    limit = perLibraryLimit,
                    startIndex = 0,
                    fields = fields,
                    imageTypeLimit = q.imageTypeLimit,
                    nameStartsWithOrGreater = q.nameStartsWithOrGreater
                )
            }.onFailure {
                if (it is CancellationException) throw it
                // Best-effort fanout: a playlist query failure must not discard matched music-library items.
                Log.w(LIBS_TAG, "playlist query failed: ${it.message}")
            }
        )
    } else emptyList()
    LibraryFilter.cursorStore.logStrategy(q.includeItemTypes, libs)
    return merge(successfulResponses(responses + playlists), q)
}

/**
 * Bounded variant of [queryItems] for latency-sensitive callers such as the TV
 * launcher. Fans out visible-library and playlist requests concurrently under
 * [timeoutMs], returning merged results from whichever requests completed if
 * the deadline expires, or `null` if the deadline elapsed without matches.
 */
internal suspend fun queryItemsBoundedImpl(
    api: JellyfinApi,
    userId: String,
    q: LibraryFilter.ItemsQuery,
    timeoutMs: Long
): ItemsResponse? {
    if (timeoutMs <= 0L) return null
    if (!LibraryFilter.isActive() || q.parentId != null) {
        return withTimeoutOrNull(timeoutMs) { queryItemsImpl(api, userId, q) }
    }
    val libs = LibraryFilter.librariesFor(q.includeItemTypes)
    if (libs.isEmpty()) {
        Log.w(LIBS_TAG, "all libraries hidden — returning empty result for ${q.includeItemTypes}")
        return ItemsResponse()
    }
    val perLibraryLimit = (q.startIndex + q.limit).coerceAtMost(MAX_FETCH_PER_LIBRARY)
    val fields = fieldsForMerge(q.fields, q.sortBy)
    val includePlaylists = q.includeItemTypes?.contains("Playlist", ignoreCase = true) == true
    val completed = Collections.synchronizedList(mutableListOf<Result<ItemsResponse>>())

    val finishedInTime = withTimeoutOrNull(timeoutMs) {
        coroutineScope {
            val jobs = libs.map { lib ->
                async {
                    val result = runCatching {
                        api.getItems(
                            userId = userId,
                            includeItemTypes = q.includeItemTypes,
                            excludeItemTypes = q.excludeItemTypes,
                            genres = q.genres,
                            filters = q.filters,
                            enableUserData = q.enableUserData,
                            recursive = q.recursive,
                            parentId = lib.id,
                            artistIds = q.artistIds,
                            albumArtistIds = q.albumArtistIds,
                            searchTerm = q.searchTerm,
                            ids = q.ids,
                            sortBy = q.sortBy,
                            sortOrder = q.sortOrder,
                            limit = perLibraryLimit,
                            startIndex = 0,
                            fields = fields,
                            imageTypeLimit = q.imageTypeLimit,
                            nameStartsWithOrGreater = q.nameStartsWithOrGreater
                        )
                    }.onFailure {
                        if (it is CancellationException) throw it
                        Log.w(LIBS_TAG, "library \"${lib.name}\" (${lib.id}) query failed: ${it.message}")
                    }
                    completed.add(result)
                }
            } + if (includePlaylists) {
                listOf(async {
                    val result = runCatching {
                        api.getItems(
                            userId = userId,
                            includeItemTypes = "Playlist",
                            filters = q.filters,
                            enableUserData = q.enableUserData,
                            recursive = true,
                            searchTerm = q.searchTerm,
                            sortBy = q.sortBy,
                            sortOrder = q.sortOrder,
                            limit = perLibraryLimit,
                            startIndex = 0,
                            fields = fields,
                            imageTypeLimit = q.imageTypeLimit,
                            nameStartsWithOrGreater = q.nameStartsWithOrGreater
                        )
                    }.onFailure {
                        if (it is CancellationException) throw it
                        // Best-effort bounded fanout: drop failed playlist branch so library matches still return.
                        Log.w(LIBS_TAG, "playlist query failed: ${it.message}")
                    }
                    completed.add(result)
                })
            } else emptyList()
            jobs.awaitAll()
        }
        true
    } != null

    val snapshot = synchronized(completed) { completed.toList() }
    if (finishedInTime) {
        LibraryFilter.cursorStore.logStrategy(q.includeItemTypes, libs)
        return merge(successfulResponses(snapshot), q)
    }
    val partial = snapshot.mapNotNull { it.getOrNull() }
    if (partial.isEmpty()) return null
    val merged = merge(partial, q)
    return merged.takeIf { it.items.isNotEmpty() }
}

/** Same treatment for the album-artist endpoint (Artists tab + Home shelf). */
internal suspend fun queryAlbumArtistsImpl(
    api: JellyfinApi,
    userId: String,
    sortBy: String = "SortName",
    sortOrder: String = "Ascending",
    limit: Int = 200,
    startIndex: Int = 0,
    fields: String = "PrimaryImageAspectRatio",
    imageTypeLimit: Int = 1,
    nameStartsWithOrGreater: String? = null
): ItemsResponse {
    if (!LibraryFilter.isActive()) {
        return api.getAlbumArtists(
            userId = userId, sortBy = sortBy, sortOrder = sortOrder,
            limit = limit, startIndex = startIndex,
            fields = fields, imageTypeLimit = imageTypeLimit,
            nameStartsWithOrGreater = nameStartsWithOrGreater
        )
    }
    val libs = LibraryFilter.librariesFor("MusicArtist")
    if (libs.isEmpty()) {
        Log.w(LIBS_TAG, "all music libraries hidden — returning empty artist result")
        return ItemsResponse()
    }
    if (limit > 0 && sortBy in INCREMENTAL_CURSOR_SORTS) {
        LibraryFilter.cursorStore.logStrategy("MusicArtist", libs)
        return LibraryFilter.cursorStore.cursorPage(api, userId, LibraryFilter.ItemsQuery(sortBy = sortBy, sortOrder = sortOrder,
            limit = limit, startIndex = startIndex, fields = fields, imageTypeLimit = imageTypeLimit,
            nameStartsWithOrGreater = nameStartsWithOrGreater),
            libs, artists = true) { index, offset, count ->
            api.getAlbumArtists(userId = userId, sortBy = sortBy, sortOrder = sortOrder,
                limit = count, startIndex = offset, fields = withSortName(fields), imageTypeLimit = imageTypeLimit,
                parentId = libs[index].id, nameStartsWithOrGreater = nameStartsWithOrGreater)
        }
    }
    val perLibraryLimit = (startIndex + limit).coerceAtMost(MAX_FETCH_PER_LIBRARY)
    val mergeFields = fieldsForMerge(fields, sortBy)
    val responses = libs.map { lib ->
        runCatching {
            api.getAlbumArtists(
                userId = userId, sortBy = sortBy, sortOrder = sortOrder,
                limit = perLibraryLimit, startIndex = 0,
                fields = mergeFields, imageTypeLimit = imageTypeLimit,
                parentId = lib.id, nameStartsWithOrGreater = nameStartsWithOrGreater
            )
        }.onFailure {
            if (it is CancellationException) throw it
            Log.w(LIBS_TAG, "library \"${lib.name}\" artist query failed: ${it.message}")
        }
    }
    LibraryFilter.cursorStore.logStrategy("MusicArtist", libs)
    return merge(successfulResponses(responses), LibraryFilter.ItemsQuery(sortBy = sortBy, sortOrder = sortOrder,
        limit = limit, startIndex = startIndex))
}
