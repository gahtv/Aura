package com.hans.aura.data

import androidx.sqlite.db.SimpleSQLiteQuery
import com.hans.aura.model.Artwork
import java.util.concurrent.ConcurrentHashMap

/**
 * SQL read/query execution and hydration for [LibraryIndex].
 */
internal class LibraryIndexQueries(
    private val index: LibraryIndex,
    private val randomOrders: ConcurrentHashMap<String, List<Long>>,
    private val dirtyPlaylists: MutableSet<String>
) {

    internal class Filter(val scopeId: Long) {
        val sql = StringBuilder()
        val args = mutableListOf<Any>()
        fun and(clause: String, vararg values: Any) {
            sql.append(" AND ").append(clause)
            args.addAll(values)
        }
    }

    suspend fun libraryPage(
        kind: String,
        sortBy: String,
        desc: Boolean,
        likedOnly: Boolean,
        atmos: Boolean,
        letter: String?,
        startIndex: Int,
        limit: Int
    ): ItemsResponse? {
        val type = when {
            atmos -> if (kind == "Tracks") IndexKind.TRACK else IndexKind.ALBUM
            likedOnly || kind == "Tracks" -> IndexKind.TRACK
            kind == "Artists" -> IndexKind.ALBUM_ARTIST
            kind == "Albums" -> IndexKind.ALBUM
            kind == "Playlists" -> IndexKind.PLAYLIST
            else -> return null
        }
        val byLetter = letter != null && !atmos && !likedOnly
        return page(
            type, if (byLetter) "SortName" else sortBy, desc && !byLetter, startIndex, limit,
            favoritesFirst = type == IndexKind.PLAYLIST
        ) {
            if (likedOnly) and("favorite = 1")
            if (atmos && type == IndexKind.TRACK) and("atmos = 1")
            if (atmos && type == IndexKind.ALBUM) {
                and("id IN (SELECT albumId FROM index_items WHERE scopeId = ? AND kind = 'Audio' AND atmos = 1)", scopeId)
            }
            if (byLetter) and("lower(sortName) >= ?", letter!!.lowercase())
        }
    }

    suspend fun browse(query: LibraryFilter.ItemsQuery, maxAgeMs: Long? = null): ItemsResponse? {
        val plain = LibraryFilter.ItemsQuery(
            includeItemTypes = query.includeItemTypes, genres = query.genres, searchTerm = query.searchTerm,
            sortBy = query.sortBy, sortOrder = query.sortOrder, limit = query.limit,
            startIndex = query.startIndex, fields = query.fields
        )
        if (query != plain) return null
        val kinds = query.includeItemTypes?.split(',').orEmpty()
        if (kinds.isEmpty() || kinds.any { it !in SERVED_TYPES }) return null
        val term = query.searchTerm
        if (term != null) return if (query.genres == null && query.startIndex == 0) search(term, kinds, query.limit, maxAgeMs) else null
        val genres = query.genres?.split('|')?.map(LibraryIndex::cleanValue)?.filter { it.isNotEmpty() }.orEmpty()
        if (genres.isEmpty() || kinds.size != 1) return null
        return page(
            kinds.single(), query.sortBy, query.sortOrder.equals("Descending", true), query.startIndex, query.limit,
            maxAgeMs = maxAgeMs
        ) {
            and(
                "pk IN (SELECT itemPk FROM index_genres WHERE cleanName IN (${genres.joinToString { "?" }}))",
                *genres.toTypedArray()
            )
        }
    }

    /** Same tiers as the server's SqlSearchProvider: exact, prefix, word, anywhere. */
    private suspend fun search(term: String, kinds: List<String>, limit: Int, maxAgeMs: Long? = null): ItemsResponse? {
        val clean = LibraryIndex.cleanValue(term)
        if (clean.isEmpty()) return null
        return index.read(maxAgeMs) { scope ->
            val filter = Filter(scope.id)
            filter.sql.append("scopeId = ? AND kind IN (${kinds.joinToString { "?" }}) AND (instr(cleanName, ?) > 0")
            filter.args.add(scope.id)
            filter.args.addAll(kinds)
            filter.args.add(clean)
            val sortShape = LibraryIndex.sortShape(term)
            if (sortShape.isNotEmpty()) {
                filter.sql.append(" OR instr(lower(sortName), ?) > 0")
                filter.args.add(sortShape)
            }
            filter.sql.append(")")
            filter.args.addAll(listOf(clean, clean, clean, "$clean ", limit))
            val pks = index.dao.selectPks(
                SimpleSQLiteQuery(
                    "SELECT pk FROM index_items WHERE ${filter.sql} ORDER BY CASE WHEN cleanName = ? THEN 0 " +
                        "WHEN substr(cleanName, 1, length(?)) = ? THEN 1 WHEN instr(cleanName, ?) > 0 THEN 2 ELSE 3 END, " +
                        "sortName, name, pk LIMIT ?",
                    filter.args.toTypedArray()
                )
            )
            val items = hydrate(pks)
            ItemsResponse(items = items, totalRecordCount = items.size)
        }
    }

    suspend fun genres(): List<JellyfinItem>? = index.read { scope ->
        val genres = index.dao.trackGenres(scope.id)
        val art = hydrateByPk(genres.map { it.itemPk }.distinct())
        genres.sortedBy { it.name.lowercase() }.map { genre ->
            val track = art[genre.itemPk]
            val tag = track?.let { it.albumPrimaryImageTag ?: it.primaryImageTag }
            JellyfinItem(
                id = "genre:${genre.name}",
                name = genre.name,
                type = "MusicGenre",
                albumId = tag?.let { track.albumId ?: track.id },
                albumPrimaryImageTag = tag
            )
        }
    }

    suspend fun playlistItems(playlistId: String): List<JellyfinItem>? = index.read { scope ->
        val edit = index.playlistEdit(playlistId)
        if (playlistId in dirtyPlaylists) return@read null
        val entries = index.dao.entries(scope.id, playlistId).filter { it.audio }
        if (entries.isEmpty() || edit != index.playlistEdit(playlistId)) return@read null
        val tracks = entries.map { it.itemId }.distinct().chunked(LibraryIndexDao.MAX_ARGS)
            .flatMap { index.dao.loadTracks(scope.id, it) }.associate { it.item.id to it.toWire() }
        if (entries.any { it.itemId !in tracks }) return@read null
        IndexAnswer(entries.map { tracks.getValue(it.itemId).copy(playlistItemId = it.playlistItemId) })
    }

    suspend fun smartTracks(rules: SmartRules): List<JellyfinItem>? = index.read { scope ->
        val (where, args) = rules.toSql(index.now())
        hydrate(
            index.dao.selectPks(
                SimpleSQLiteQuery(
                    "SELECT pk FROM index_items WHERE scopeId = ? AND kind = 'Audio' AND ($where) " +
                        "ORDER BY ${rules.sort.order} LIMIT ?",
                    arrayOf(scope.id, *args.toTypedArray(), rules.limit)
                )
            )
        )
    }

    suspend fun smartCovers(playlist: SmartPlaylist): List<Artwork>? = index.read { scope ->
        val rules = playlist.rules
        val (where, args) = rules.toSql(index.now())
        val order = if (rules.sort == SmartSort.RANDOM) {
            "(pk * 7919 + ${playlist.id.hashCode().mod(10_007)}) % 10007, pk"
        } else rules.sort.order
        hydrate(
            index.dao.selectPks(
                SimpleSQLiteQuery(
                    "SELECT pk FROM index_items WHERE scopeId = ? AND kind = 'Audio' AND ($where) ORDER BY $order LIMIT ?",
                    arrayOf(scope.id, *args.toTypedArray(), rules.limit.coerceAtMost(100))
                )
            )
        ).toTracks()
            .distinctBy { it.albumId ?: it.id }
            .mapNotNull { track -> track.albumArtwork?.takeIf { it.tag != null } }
            .distinctBy { it.tag }
            .take(4)
    }

    suspend fun smartMatches(rules: SmartRules): Int? = index.read { scope ->
        val (where, args) = rules.toSql(index.now())
        index.dao.selectCount(
            SimpleSQLiteQuery(
                "SELECT COUNT(*) FROM index_items WHERE scopeId = ? AND kind = 'Audio' AND ($where)",
                arrayOf(scope.id, *args.toTypedArray())
            )
        )
    }

    suspend fun genreNames(): List<String>? = index.read { scope ->
        index.dao.trackGenres(scope.id).map { it.name }.sortedBy(LibraryIndex::cleanValue)
    }

    suspend fun artistNames(): List<String>? = index.read { scope -> index.dao.trackArtistNames(scope.id) }

    private suspend fun page(
        kind: String,
        sortBy: String,
        desc: Boolean,
        startIndex: Int,
        limit: Int,
        favoritesFirst: Boolean = false,
        maxAgeMs: Long? = null,
        where: Filter.() -> Unit
    ): ItemsResponse? {
        val random = sortBy == "Random"
        val column = SORT_COLUMNS[sortBy]
        if (column == null && !random) return null
        return index.read(maxAgeMs) { scope ->
            val filter = Filter(scope.id).apply {
                sql.append("FROM index_items WHERE scopeId = ? AND kind = ?")
                args.addAll(listOf(scope.id, kind))
                where()
            }
            val args = filter.args.toTypedArray()
            if (random) {
                val shape = "${filter.sql}${filter.args}"
                val order = randomOrders[shape]?.takeIf { startIndex > 0 }
                    ?: index.dao.selectPks(SimpleSQLiteQuery("SELECT pk ${filter.sql}", args)).shuffled()
                        .also { randomOrders[shape] = it }
                return@read ItemsResponse(hydrate(order.drop(startIndex).take(limit)), order.size, startIndex)
            }
            val dir = if (desc) "DESC" else "ASC"
            val order = (if (favoritesFirst) "favorite DESC, " else "") +
                if (sortBy == "SortName") "sortName $dir, name $dir, pk $dir" else "$column $dir, sortName, pk"
            val pks = index.dao.selectPks(
                SimpleSQLiteQuery(
                    "SELECT pk ${filter.sql} ORDER BY $order LIMIT ? OFFSET ?",
                    arrayOf(*args, limit, startIndex)
                )
            )
            val total = index.dao.selectCount(SimpleSQLiteQuery("SELECT COUNT(*) ${filter.sql}", args))
            ItemsResponse(items = hydrate(pks), totalRecordCount = total, startIndex = startIndex)
        }
    }

    private fun hydrateByPk(pks: List<Long>): Map<Long, JellyfinItem> =
        pks.chunked(LibraryIndexDao.MAX_ARGS).flatMap { index.dao.load(it) }.associate { it.item.pk to it.toWire() }

    private fun hydrate(pks: List<Long>): List<JellyfinItem> {
        val rows = hydrateByPk(pks)
        return IndexAnswer(pks.mapNotNull { rows[it] })
    }

    companion object {
        private val SERVED_TYPES = setOf(IndexKind.TRACK, IndexKind.ALBUM, IndexKind.ARTIST, IndexKind.PLAYLIST)

        private val SORT_COLUMNS = mapOf(
            "SortName" to "sortName", "Album" to "album", "AlbumArtist" to "albumArtist",
            "DateCreated" to "dateCreatedMs", "Runtime" to "runTimeTicks", "PlayCount" to "playCount"
        )
    }
}
