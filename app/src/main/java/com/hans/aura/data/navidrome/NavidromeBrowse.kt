package com.hans.aura.data.navidrome

import android.util.Log
import androidx.core.text.HtmlCompat
import com.hans.aura.data.ItemsResponse
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.LibraryFilter
import com.hans.aura.util.runCatchingCancellable
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap

/** Browse, artist-detail, search, and genre queries for [NavidromeSource]. */
internal class NavidromeBrowse(
    private val client: NavidromeClient,
    private val playlists: NavidromePlaylists,
    private val itemsCache: ConcurrentHashMap<String, JellyfinItem>,
    private val remember: (JellyfinItem, NavidromeItemKind) -> JellyfinItem,
    private val resolveItem: suspend (String) -> JellyfinItem?,
    private val browseLiked: suspend (String, String, Int, Int) -> ItemsResponse
) {
    private val biosCache = ConcurrentHashMap<String, String>()
    private val similarCache = ConcurrentHashMap<String, List<JellyfinItem>>()
    @Volatile private var artistsCache: List<JellyfinItem>? = null
    @Volatile private var artistsCacheKey: String? = null

    fun clear() {
        biosCache.clear()
        similarCache.clear()
        artistsCache = null
        artistsCacheKey = null
    }

    suspend fun browse(query: LibraryFilter.ItemsQuery): ItemsResponse = when {
        !query.ids.isNullOrBlank() -> query.ids.split(',').map(String::trim).filter(String::isNotEmpty)
            .mapNotNull { resolveItem(it) }.let { ItemsResponse(it, it.size) }
        !query.searchTerm.isNullOrBlank() -> search(query.searchTerm, query.limit)
        !query.parentId.isNullOrBlank() -> browseParent(query.parentId)
        else -> browseByType(query)
    }

    private suspend fun browseParent(parentId: String): ItemsResponse {
        val albumResp = client.api.getAlbum(parentId)
        if (albumResp.response.isOk && albumResp.response.album != null) {
            val album = albumResp.response.album
            remember(album.toJellyfinItem(), NavidromeItemKind.ALBUM)
            val tracks = album.song.map { remember(it.toJellyfinItem(), NavidromeItemKind.SONG) }
            return ItemsResponse(items = tracks, totalRecordCount = tracks.size)
        }
        return playlists.items(parentId).let { ItemsResponse(it, it.size) }
    }

    private suspend fun browseByType(query: LibraryFilter.ItemsQuery): ItemsResponse {
        val types = query.includeItemTypes?.split(',')?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()
        return when {
            "MusicAlbum" in types -> browseAlbums(query)
            "MusicArtist" in types -> artists(query.sortBy, query.sortOrder, query.limit, query.startIndex, query.nameStartsWithOrGreater)
            "Playlist" in types -> slicePage(sortItems(playlists.list(), query.sortBy, query.sortOrder), query.startIndex, query.limit)
            "MusicGenre" in types -> genres().let { ItemsResponse(it, it.size) }
            "Audio" in types -> browseTracks(query)
            else -> browseAlbums(query)
        }
    }

    private suspend fun browseAlbums(query: LibraryFilter.ItemsQuery): ItemsResponse {
        val desc = query.sortOrder.equals("Descending", ignoreCase = true)
        val hasGenre = !query.genres.isNullOrBlank()
        val type = albumListType(query)
        val fromYear = if (type == "byYear") if (desc) 9999 else 0 else null
        val toYear = if (type == "byYear") if (desc) 0 else 9999 else null
        val size = query.limit.coerceAtLeast(1)
        val offset = query.startIndex.coerceAtLeast(0)
        val letter = query.nameStartsWithOrGreater?.takeIf { it.isNotBlank() }
        if (letter != null) {
            return browseAlbumsFromLetter(
                type = type,
                fromYear = fromYear,
                toYear = toYear,
                genre = query.genres?.takeIf { hasGenre },
                letter = letter,
                startIndex = offset,
                limit = size
            )
        }
        val mergeOrder = when (type) {
            "alphabeticalByName", "alphabeticalByArtist" -> "Ascending"
            "newest", "recent", "frequent" -> "Descending"
            else -> query.sortOrder
        }
        return pagedVisibleFolders(
            includeItemTypes = "MusicAlbum",
            startIndex = offset,
            limit = size,
            sortBy = query.sortBy,
            sortOrder = mergeOrder
        ) { folderId, pageSize, pageOffset ->
            NavidromeClient.requireOk(
                client.api.getAlbumList2(
                    type = type,
                    size = pageSize,
                    offset = pageOffset,
                    fromYear = fromYear,
                    toYear = toYear,
                    genre = query.genres?.takeIf { hasGenre },
                    musicFolderId = folderId
                )
            ).albumList2?.album.orEmpty().map { remember(it.toJellyfinItem(), NavidromeItemKind.ALBUM) }
        }
    }

    private suspend fun browseAlbumsFromLetter(
        type: String,
        fromYear: Int?,
        toYear: Int?,
        genre: String?,
        letter: String,
        startIndex: Int,
        limit: Int
    ): ItemsResponse {
        val targetCount = startIndex + limit + 1
        val matching = ArrayList<JellyfinItem>()
        val seen = HashSet<String>()
        var serverOffset = 0
        var hasMore = false
        for (page in 0 until MAX_LETTER_SCAN_PAGES) {
            val batch = forVisibleFolders("MusicAlbum") { folderId ->
                NavidromeClient.requireOk(
                    client.api.getAlbumList2(
                        type = type,
                        size = LETTER_SCAN_PAGE_SIZE,
                        offset = serverOffset,
                        fromYear = fromYear,
                        toYear = toYear,
                        genre = genre,
                        musicFolderId = folderId
                    )
                ).albumList2?.album.orEmpty().map { remember(it.toJellyfinItem(), NavidromeItemKind.ALBUM) }
            }
            if (batch.isEmpty()) break
            batch.forEach { item ->
                if (item.name.compareTo(letter, ignoreCase = true) >= 0 && seen.add(item.id)) {
                    matching.add(item)
                }
            }
            val pageExhausted = batch.size < LETTER_SCAN_PAGE_SIZE
            if (matching.size >= targetCount) {
                hasMore = true
                break
            }
            if (pageExhausted) break
            serverOffset += LETTER_SCAN_PAGE_SIZE
        }
        val page = if (startIndex >= matching.size) emptyList()
        else matching.subList(startIndex, (startIndex + limit).coerceAtMost(matching.size))
        val total = if (hasMore || matching.size > startIndex + page.size) startIndex + page.size + 1 else startIndex + page.size
        return ItemsResponse(items = page, totalRecordCount = total, startIndex = startIndex)
    }

    private suspend fun browseTracks(query: LibraryFilter.ItemsQuery): ItemsResponse {
        if (query.filters?.contains("IsFavorite", ignoreCase = true) == true) {
            return browseLiked(query.sortBy, query.sortOrder, query.startIndex, query.limit)
        }
        val artistId = query.artistIds ?: query.albumArtistIds
        if (!artistId.isNullOrBlank()) {
            return artistTopTracks(artistId, query.limit).let { ItemsResponse(it, it.size) }
        }
        if (!query.genres.isNullOrBlank()) {
            val songs = forVisibleFolders("Audio") { folderId ->
                NavidromeClient.requireOk(
                    client.api.getRandomSongs(size = query.limit.coerceAtLeast(1), genre = query.genres, musicFolderId = folderId)
                ).randomSongs?.song.orEmpty().map { remember(it.toJellyfinItem(), NavidromeItemKind.SONG) }
            }.take(query.limit.coerceAtLeast(1))
            return ItemsResponse(songs, songs.size)
        }
        return pagedVisibleFolders(
            includeItemTypes = "Audio",
            startIndex = query.startIndex,
            limit = query.limit,
            sortBy = query.sortBy,
            sortOrder = query.sortOrder,
            sortSinglePage = true
        ) { folderId, pageSize, pageOffset ->
            NavidromeClient.requireOk(
                client.api.search3(
                    query = "",
                    artistCount = 0,
                    albumCount = 0,
                    songCount = pageSize,
                    songOffset = pageOffset,
                    musicFolderId = folderId
                )
            ).searchResult3?.song.orEmpty().map { remember(it.toJellyfinItem(), NavidromeItemKind.SONG) }
        }
    }

    suspend fun artists(sortBy: String, sortOrder: String, limit: Int, startIndex: Int, letter: String? = null): ItemsResponse {
        val key = LibraryFilter.cacheSuffix()
        val all = if (artistsCacheKey == key) artistsCache else null
        val resolved = all ?: forVisibleFolders("MusicArtist") { folderId ->
            NavidromeClient.requireOk(client.api.getArtists(musicFolderId = folderId))
                .artists?.index.orEmpty().flatMap { it.artist }
                .map { remember(it.toJellyfinItem(), NavidromeItemKind.ARTIST) }
        }.also {
            artistsCache = it
            artistsCacheKey = key
        }
        val filtered = if (!letter.isNullOrBlank()) resolved.filter { it.name.compareTo(letter, ignoreCase = true) >= 0 } else resolved
        return slicePage(sortItems(filtered, sortBy, sortOrder), startIndex, limit)
    }

    suspend fun artistBio(artistId: String): String? {
        biosCache[artistId]?.let { return it.takeIf(String::isNotBlank) }
        loadArtistInfo(artistId)
        return biosCache[artistId]?.takeIf(String::isNotBlank)
    }

    suspend fun artistAlbums(artistId: String, limit: Int): List<JellyfinItem> {
        val artist = NavidromeClient.requireOk(client.api.getArtist(artistId)).artist ?: return emptyList()
        remember(artist.toJellyfinItem(), NavidromeItemKind.ARTIST)
        return artist.album.take(limit).map { remember(it.toJellyfinItem(), NavidromeItemKind.ALBUM) }
    }

    suspend fun artistTopTracks(artistId: String, limit: Int): List<JellyfinItem> {
        // Resolve the artist display name needed by Subsonic's getTopSongs; missing artist yields empty list.
        val artistName = itemsCache[artistId]?.name
            ?: runCatchingCancellable { NavidromeClient.requireOk(client.api.getArtist(artistId)).artist }
                .getOrNull()?.also { remember(it.toJellyfinItem(), NavidromeItemKind.ARTIST) }?.name
            ?: return emptyList()
        return NavidromeClient.requireOk(client.api.getTopSongs(artist = artistName, count = limit))
            .topSongs?.song.orEmpty().map { remember(it.toJellyfinItem(), NavidromeItemKind.SONG) }
    }

    suspend fun similarArtists(artistId: String, limit: Int): List<JellyfinItem> {
        similarCache[artistId]?.let { return it.take(limit) }
        loadArtistInfo(artistId, limit)
        return similarCache[artistId].orEmpty().take(limit)
    }

    private suspend fun loadArtistInfo(artistId: String, count: Int = 20) {
        try {
            val info = NavidromeClient.requireOk(client.api.getArtistInfo2(artistId, count)).artistInfo2
            val rawBio = info?.biography.orEmpty()
            biosCache[artistId] = if (rawBio.isBlank()) "" else {
                HtmlCompat.fromHtml(rawBio, HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim()
            }
            similarCache[artistId] = info?.similarArtist.orEmpty().map { remember(it.toJellyfinItem(), NavidromeItemKind.ARTIST) }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            // Artist bio and similar artists are optional enrichment; degrade gracefully on error.
            Log.w("AURA_DETAIL", "navidrome artistInfo2 failed for artist=$artistId: ${e.message}")
        }
    }

    suspend fun search(term: String, limit: Int): ItemsResponse {
        val perBucket = (limit / 3).coerceAtLeast(10)
        val combined = forVisibleFolders("Audio,MusicAlbum,MusicArtist") { folderId ->
            val sr = NavidromeClient.requireOk(
                client.api.search3(
                    query = term,
                    artistCount = perBucket,
                    albumCount = perBucket,
                    songCount = perBucket,
                    musicFolderId = folderId
                )
            ).searchResult3 ?: return@forVisibleFolders emptyList()
            buildList {
                sr.artist.forEach { add(remember(it.toJellyfinItem(), NavidromeItemKind.ARTIST)) }
                sr.album.forEach { add(remember(it.toJellyfinItem(), NavidromeItemKind.ALBUM)) }
                sr.song.forEach { add(remember(it.toJellyfinItem(), NavidromeItemKind.SONG)) }
            }
        }.take(limit)
        return ItemsResponse(items = combined, totalRecordCount = combined.size)
    }

    suspend fun genres(): List<JellyfinItem> =
        NavidromeClient.requireOk(client.api.getGenres()).genres?.genre.orEmpty()
            .filter { it.value.isNotBlank() }.map { it.toJellyfinItem() }.sortedBy { it.name.lowercase() }

    companion object {
        private const val LETTER_SCAN_PAGE_SIZE = 500
        private const val MAX_LETTER_SCAN_PAGES = 20

        internal suspend fun pagedVisibleFolders(
            includeItemTypes: String,
            startIndex: Int,
            limit: Int,
            sortBy: String,
            sortOrder: String,
            sortSinglePage: Boolean = false,
            fetch: suspend (musicFolderId: String?, pageSize: Int, pageOffset: Int) -> List<JellyfinItem>
        ): ItemsResponse {
            val safeOffset = startIndex.coerceAtLeast(0)
            val safeLimit = limit.coerceAtLeast(1)
            val visible = if (LibraryFilter.isActive()) {
                LibraryFilter.librariesFor(includeItemTypes).map { it.id }
            } else null
            if (visible != null && visible.isEmpty()) return ItemsResponse(startIndex = safeOffset)
            if (visible == null || visible.size == 1) {
                val raw = fetch(visible?.single(), safeLimit, safeOffset)
                val items = if (sortSinglePage) sortItems(raw, sortBy, sortOrder) else raw
                val total = if (items.size < safeLimit) safeOffset + items.size else safeOffset + items.size + 1
                return ItemsResponse(items = items, totalRecordCount = total, startIndex = safeOffset)
            }
            val needed = safeOffset + safeLimit + 1
            val seen = LinkedHashSet<String>()
            var anyMoreOnServer = false
            val merged = buildList {
                for (folderId in visible) {
                    var folderOffset = 0
                    while (folderOffset < needed) {
                        val chunk = (needed - folderOffset).coerceAtMost(LETTER_SCAN_PAGE_SIZE)
                        val batch = fetch(folderId, chunk, folderOffset)
                        batch.forEach { if (seen.add(it.id)) add(it) }
                        if (batch.size < chunk) break
                        folderOffset += batch.size
                        if (folderOffset >= needed) {
                            anyMoreOnServer = true
                            break
                        }
                    }
                }
            }
            val sorted = sortItems(merged, sortBy, sortOrder)
            val sliced = slicePage(sorted, safeOffset, safeLimit)
            val hasMore = sliced.items.isNotEmpty() && (anyMoreOnServer || sorted.size > safeOffset + sliced.items.size)
            val total = if (hasMore) safeOffset + sliced.items.size + 1 else safeOffset + sliced.items.size
            return sliced.copy(totalRecordCount = total)
        }

        internal suspend fun interleaveVisibleFolders(
            includeItemTypes: String,
            limit: Int,
            fetch: suspend (musicFolderId: String?) -> List<JellyfinItem>
        ): List<JellyfinItem> {
            if (!LibraryFilter.isActive()) return fetch(null).take(limit)
            val visible = LibraryFilter.librariesFor(includeItemTypes).map { it.id }
            if (visible.isEmpty()) return emptyList()
            if (visible.size == 1) return fetch(visible.single()).take(limit)
            val lists = visible.map { fetch(it) }
            val seen = LinkedHashSet<String>()
            val result = ArrayList<JellyfinItem>(limit)
            var idx = 0
            while (result.size < limit) {
                var progressed = false
                for (list in lists) {
                    if (idx < list.size) {
                        progressed = true
                        val item = list[idx]
                        if (seen.add(item.id)) {
                            result.add(item)
                            if (result.size >= limit) break
                        }
                    }
                }
                if (!progressed) break
                idx++
            }
            return result
        }

        internal suspend fun forVisibleFolders(
            includeItemTypes: String? = "Audio",
            fetch: suspend (musicFolderId: String?) -> List<JellyfinItem>
        ): List<JellyfinItem> {
            if (!LibraryFilter.isActive()) return fetch(null)
            val visible = LibraryFilter.librariesFor(includeItemTypes).map { it.id }
            if (visible.isEmpty()) return emptyList()
            if (visible.size == 1) return fetch(visible.single())
            val seen = LinkedHashSet<String>()
            return buildList {
                for (folderId in visible) {
                    fetch(folderId).forEach { if (seen.add(it.id)) add(it) }
                }
            }
        }

        fun albumListType(query: LibraryFilter.ItemsQuery): String = when {
            query.filters?.contains("IsFavorite", ignoreCase = true) == true -> "starred"
            !query.genres.isNullOrBlank() -> "byGenre"
            query.sortBy.equals("DateCreated", ignoreCase = true) -> "newest"
            query.sortBy.equals("DatePlayed", ignoreCase = true) -> "recent"
            query.sortBy.equals("PlayCount", ignoreCase = true) -> "frequent"
            query.sortBy.equals("Random", ignoreCase = true) -> "random"
            query.sortBy.equals("AlbumArtist", ignoreCase = true) -> "alphabeticalByArtist"
            query.sortBy.equals("ProductionYear", ignoreCase = true) -> "byYear"
            else -> "alphabeticalByName"
        }

        fun sortItems(items: List<JellyfinItem>, sortBy: String, sortOrder: String): List<JellyfinItem> {
            val desc = sortOrder.equals("Descending", ignoreCase = true)
            val primary = sortBy.substringAfterLast(',')
            val sorted = when {
                primary.equals("Random", ignoreCase = true) -> items.shuffled()
                primary.equals("DateCreated", ignoreCase = true) -> items.sortedBy { it.dateCreated.orEmpty() }
                primary.equals("PlayCount", ignoreCase = true) -> items.sortedBy { it.userData?.playCount ?: 0 }
                primary.equals("ProductionYear", ignoreCase = true) -> items.sortedBy { it.year ?: 0 }
                else -> items.sortedBy { (it.sortName ?: it.name).lowercase() }
            }
            return if (desc && !primary.equals("Random", ignoreCase = true)) sorted.reversed() else sorted
        }

        fun slicePage(items: List<JellyfinItem>, startIndex: Int, limit: Int): ItemsResponse {
            val safeStart = startIndex.coerceAtLeast(0)
            val safeLimit = limit.coerceAtLeast(0)
            val page = if (safeStart >= items.size || safeLimit == 0) emptyList()
            else items.subList(safeStart, (safeStart + safeLimit).coerceAtMost(items.size))
            return ItemsResponse(items = page, totalRecordCount = items.size, startIndex = safeStart)
        }
    }
}
