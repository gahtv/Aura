package com.hans.aura.data

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val LIBS_TAG = "AURA_LIBS"

/** Per-library page cap: one library may have to answer a deep page. */
internal const val MAX_FETCH_PER_LIBRARY = 5000
private const val MAX_CURSOR_SHAPES = 4
// Only SortName browses reproduce server ordering; other sorts and search retain prefix merging.
internal val INCREMENTAL_CURSOR_SORTS = setOf("SortName")

internal class ApiIdentity(val api: JellyfinApi) {
    override fun equals(other: Any?): Boolean = other is ApiIdentity && api === other.api
    override fun hashCode(): Int = System.identityHashCode(api)
}

internal data class CursorKey(
    val api: ApiIdentity,
    val userId: String,
    val query: LibraryFilter.ItemsQuery,
    val libraries: List<LibraryRef>,
    val suffix: String,
    val artists: Boolean
)

internal class SourceState {
    val buffer = ArrayDeque<JellyfinItem>()
    var fetched = 0
    var total = 0
    var exhausted = false
}

internal class CursorState(sourceCount: Int) {
    val mutex = Mutex()
    var sources = List(sourceCount) { SourceState() }
        private set
    val merged = mutableListOf<JellyfinItem>()
    val seen = HashSet<String>()

    fun reset() {
        sources = List(sources.size) { SourceState() }
        merged.clear()
        seen.clear()
    }

    fun response(q: LibraryFilter.ItemsQuery, failed: Set<Int>): ItemsResponse = ItemsResponse(
        items = merged.drop(q.startIndex).take(q.limit),
        totalRecordCount = sources.filterIndexed { index, _ -> index !in failed }.sumOf { it.total },
        startIndex = q.startIndex
    )

    fun nextItem(comparator: Comparator<JellyfinItem>, failed: Set<Int>): JellyfinItem? {
        var smallest: Int? = null
        for ((index, source) in sources.withIndex()) {
            if (index in failed || source.buffer.isEmpty()) continue
            val previous = smallest
            if (previous == null || comparator.compare(source.buffer.first(),
                    sources[previous].buffer.first()) < 0) smallest = index
        }
        return smallest?.let { sources[it].buffer.removeFirst() }
    }
}

internal class LibraryCursorStore {
    private val cursorCacheLock = Any()
    private var cursors = newCursorCache()

    /** Throttle: log the strategy once per distinct request shape, not per page. */
    @Volatile
    private var lastLogSignature: String? = null

    private fun newCursorCache() = LinkedHashMap<CursorKey, CursorState>(MAX_CURSOR_SHAPES, 0.75f, true)

    suspend fun cursorPage(
        api: JellyfinApi,
        userId: String,
        q: LibraryFilter.ItemsQuery,
        libs: List<LibraryRef>,
        artists: Boolean = false,
        sourceCount: Int = libs.size,
        fetch: suspend (source: Int, offset: Int, limit: Int) -> ItemsResponse
    ): ItemsResponse {
        val key = CursorKey(ApiIdentity(api), userId, q.copy(startIndex = 0, limit = 0),
            libs.toList(), LibraryFilter.cacheSuffix(), artists)
        val state = synchronized(cursorCacheLock) {
            cursors.getOrPut(key) { CursorState(sourceCount) }.also {
                while (cursors.size > MAX_CURSOR_SHAPES) cursors.remove(cursors.keys.first())
            }
        }
        return state.mutex.withLock {
            try {
                if (q.startIndex == 0) state.reset()
                val failed = mutableMapOf<Int, Throwable>()
                mergeForward(state, q, failed, fetch)
                state.response(q, failed.keys).also {
                    if (failed.isNotEmpty()) discardCursor(key, state)
                }
            } catch (e: Throwable) {
                discardCursor(key, state)
                throw e
            }
        }
    }

    val size: Int get() = synchronized(cursorCacheLock) { cursors.size }

    fun resetCursors() {
        synchronized(cursorCacheLock) { cursors = newCursorCache() }
    }

    private fun discardCursor(key: CursorKey, state: CursorState) {
        synchronized(cursorCacheLock) {
            if (cursors[key] === state) cursors.remove(key)
        }
        state.reset()
    }

    private suspend fun mergeForward(
        state: CursorState,
        q: LibraryFilter.ItemsQuery,
        failed: MutableMap<Int, Throwable>,
        fetch: suspend (source: Int, offset: Int, limit: Int) -> ItemsResponse
    ) {
        val comparator = requireNotNull(comparatorFor(q.sortBy, q.sortOrder))
        while (state.merged.size.toLong() < q.startIndex.toLong() + q.limit) {
            val restart = fillSources(state, q.limit, comparator, failed, fetch)
            if (failed.size == state.sources.size) throw failed.values.first()
            if (restart) {
                // Rebuild the page without failed sources; never retain a partial cursor.
                state.reset()
                continue
            }
            val item = state.nextItem(comparator, failed.keys) ?: break
            // Duplicate ids refer to the same item and carry identical comparator fields.
            if (state.seen.add(item.id)) state.merged.add(item)
        }
    }

    private suspend fun fillSources(
        state: CursorState,
        limit: Int,
        comparator: Comparator<JellyfinItem>,
        failed: MutableMap<Int, Throwable>,
        fetch: suspend (source: Int, offset: Int, limit: Int) -> ItemsResponse
    ): Boolean {
        var restart = false
        for ((index, source) in state.sources.withIndex()) {
            if (index in failed || source.exhausted || source.buffer.isNotEmpty()) continue
            val count = limit.coerceAtMost(MAX_FETCH_PER_LIBRARY - source.fetched)
            try {
                val response = fetch(index, source.fetched, count)
                val rows = response.items.take(count).sortedWith(comparator)
                source.buffer.addAll(rows)
                source.fetched += rows.size
                source.total = response.totalRecordCount
                source.exhausted = rows.isEmpty() || source.fetched >= source.total ||
                    source.fetched >= MAX_FETCH_PER_LIBRARY
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(LIBS_TAG, "paging source $index query failed: ${e.message}")
                failed[index] = e
                restart = true
            }
        }
        return restart
    }

    /** One AURA_LIBS line per distinct query shape, listing ids + strategy. */
    fun logStrategy(itemTypes: String?, libs: List<LibraryRef>) {
        val signature = "$itemTypes|${libs.joinToString(",") { it.id }}"
        if (signature == lastLogSignature) return
        lastLogSignature = signature
        Log.i(
            LIBS_TAG,
            "strategy=per-library types=${itemTypes ?: "*"} visible=[${libs.joinToString(",") { it.id }}]" +
                " hidden=[${LibraryFilter.hidden().sorted().joinToString(",")}]"
        )
    }
}

internal fun successfulResponses(results: List<Result<ItemsResponse>>): List<ItemsResponse> {
    // An unreadable library must not kill the whole screen. Keep any answered
    // page (including playlists); only a total failure must remain retryable.
    val responses = results.mapNotNull { it.getOrNull() }
    if (responses.isEmpty()) results.firstOrNull()?.getOrThrow()
    return responses
}

/** Jellyfin omits DateCreated unless requested; the merge comparator needs it. */
internal fun fieldsForMerge(fields: String, sortBy: String): String {
    if (!sortBy.contains("DateCreated", ignoreCase = true) ||
        fields.split(',').any { it.trim().equals("DateCreated", ignoreCase = true) }
    ) return fields
    return if (fields.isBlank()) "DateCreated" else "$fields,DateCreated"
}

/** Merge per-library pages: honour the requested sort, then the page window. */
internal fun merge(responses: List<ItemsResponse>, q: LibraryFilter.ItemsQuery): ItemsResponse {
    if (responses.isEmpty()) return ItemsResponse()
    val all = responses.flatMap { it.items }.distinctBy { it.id }
    val total = responses.sumOf { it.totalRecordCount }
    val ordered = comparatorFor(q.sortBy, q.sortOrder)?.let { all.sortedWith(it) } ?: all
    val page = ordered.drop(q.startIndex).take(q.limit)
    return ItemsResponse(items = page, totalRecordCount = total, startIndex = q.startIndex)
}

internal fun withSortName(fields: String): String =
    if (fields.split(',').any { it.trim().equals("SortName", ignoreCase = true) }) fields
    else listOf(fields, "SortName").filter { it.isNotBlank() }.joinToString(",")

/**
 * Re-creates the server's ordering for the sort the caller asked for. Each
 * per-library response is already sorted, so this only has to interleave
 * them — i.e. compare on the same field the server sorted on. Sort fields
 * we cannot reproduce (Random) return null and keep the server order.
 */
internal fun comparatorFor(sortBy: String, sortOrder: String): Comparator<JellyfinItem>? {
    val desc = sortOrder.equals("Descending", ignoreCase = true)
    val selectors: Array<(JellyfinItem) -> Comparable<*>?> = when {
        sortBy.contains("Random", ignoreCase = true) -> return null
        sortBy.contains("DatePlayed", ignoreCase = true) -> arrayOf({ it.userData?.lastPlayedDate }, { it.name.lowercase() })
        sortBy.contains("DateCreated", ignoreCase = true) -> arrayOf({ it.dateCreated }, { it.name.lowercase() })
        sortBy.contains("Runtime", ignoreCase = true) -> arrayOf({ it.runTimeTicks }, { it.name.lowercase() })
        sortBy.contains("PlayCount", ignoreCase = true) -> arrayOf({ it.userData?.playCount }, { it.name.lowercase() })
        sortBy.contains("AlbumArtist", ignoreCase = true) -> arrayOf({ it.albumArtist?.lowercase() ?: it.name.lowercase() }, { it.name.lowercase() })
        sortBy.contains("Album", ignoreCase = true) -> arrayOf({ it.album?.lowercase() ?: it.name.lowercase() }, { it.name.lowercase() })
        else -> arrayOf({ it.sortName?.lowercase() ?: it.name.lowercase() })
    }
    val cmp = Comparator<JellyfinItem> { a, b -> compareValuesBy(a, b, *selectors) }
    return if (desc) cmp.reversed() else cmp
}
