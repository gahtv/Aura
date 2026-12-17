package com.hans.aura.data

import android.util.Log
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Library selection enforcement, at the DATA layer.
 *
 * Jellyfin's /Items has no "exclude this library subtree" filter — `excludeItemIds`
 * (per the OpenAPI spec) drops the listed ids themselves, not their descendants,
 * so it cannot express "hide this library". The supported filter that does is
 * `parentId`, which localises a query to one folder. So when the user has hidden
 * libraries we issue one recursive query per VISIBLE library and merge the
 * results here: hidden libraries are never queried, therefore nothing from them
 * can reach LibraryCache / PagedLibrary / AtmosCatalog.
 *
 * With no hidden libraries every call goes through the original single-query
 * path, so users who hide nothing see byte-identical behaviour and cost.
 *
 * EXEMPT (never filtered): direct item lookups (getItem, /Items?Ids=, playlist
 * items by id) and anything the remote "Play On" path fetches. Filtering those
 * empties detail screens and breaks remote control.
 */
object LibraryFilter {
    internal val cursorStore = LibraryCursorStore()
    private val libraryListRefreshMutex = Mutex()
    private val libraryListCommitLock = Any()
    private var sessionGeneration: Long = 0L
    @Volatile private var lastLibraryListApi: JellyfinApi? = null
    @Volatile private var lastLibraryListUserId: String? = null
    @Volatile private var lastLibraryListRefreshedAtMs: Long = 0L
    internal var now: () -> Long = System::currentTimeMillis

    /** All parameters of a browse query, in the shape JellyfinApi.getItems takes. */
    data class ItemsQuery(
        val includeItemTypes: String? = null,
        val excludeItemTypes: String? = null,
        val genres: String? = null,
        /**
         * Server-side item filter (`IsFavorite`, `IsPlayed`, …). Passed through
         * to every query of a per-library fan-out, so a filtered browse still
         * never reads a hidden library.
         */
        val filters: String? = null,
        val recursive: Boolean = true,
        val parentId: String? = null,
        val artistIds: String? = null,
        val albumArtistIds: String? = null,
        val searchTerm: String? = null,
        /**
         * Hydrates a known id set (the Atmos browse path: ids come from the
         * whole-library scan, metadata is fetched in chunks). A direct lookup:
         * never fanned out per library, like [parentId].
         */
        val ids: String? = null,
        val sortBy: String = "SortName",
        val sortOrder: String = "Ascending",
        val limit: Int = 100,
        val startIndex: Int = 0,
        val fields: String = DEFAULT_FIELDS,
        val imageTypeLimit: Int = 1,
        val nameStartsWithOrGreater: String? = null,
        val enableUserData: Boolean = true
    ) {
        companion object {
            const val DEFAULT_FIELDS = "PrimaryImageAspectRatio,MediaSources,ChildCount,Path,UserData"
        }
    }

    /** Hidden library ids (empty = nothing hidden). */
    fun hidden(): Set<String> = Prefs.hiddenLibraries

    /** Libraries the user kept: the stored /UserViews list minus the hidden ids. */
    fun visibleLibraries(): List<LibraryRef> {
        val hiddenIds = Prefs.hiddenLibraries
        return Prefs.knownLibraries.filterNot { it.id in hiddenIds }
    }

    /** True when browse queries have to be split per visible library. */
    fun isActive(): Boolean = Prefs.hiddenLibraries.isNotEmpty() && Prefs.knownLibraries.isNotEmpty()

    /** Item types that can only live in a music library. */
    private val MUSIC_TYPES = setOf("audio", "musicalbum", "musicartist", "audiobook")

    /**
     * The libraries a query should fan out to.
     *
     * A music query must not be pointed at a movies/tvshows/playlists library:
     * those roots do hold stray items of the requested type (a playlist's
     * albums, for instance), so asking them for MusicAlbum makes albums appear
     * on the Albums tab even when every music library is switched off — seen on
     * the emulator. Unknown/absent collectionType is always included, because a
     * mixed-content library can legitimately hold music.
     */
    internal fun librariesFor(includeItemTypes: String?): List<LibraryRef> {
        val libs = visibleLibraries()
        val wanted = includeItemTypes
            ?.split(',')?.map { it.trim().lowercase() }?.filter { it.isNotEmpty() }
            .orEmpty()
        if (wanted.none { it in MUSIC_TYPES }) return libs
        return libs.filter {
            it.collectionType == null || it.collectionType.equals("music", ignoreCase = true)
        }
    }

    /**
     * Parents the local index reads music from: the whole server (null) when
     * nothing is hidden, otherwise only the visible libraries. Same rule as
     * [queryItems], so a hidden library is never read into the index either.
     */
    internal fun musicParents(): List<String?> =
        if (isActive()) librariesFor("Audio").map { it.id } else listOf(null)

    /**
     * Suffix appended to every cache key (LibraryCache + PagedLibrary) so data
     * fetched under one selection can never be served under another. Empty when
     * nothing is hidden, i.e. the historical key = the cache key.
     */
    fun cacheSuffix(): String {
        val hiddenIds = Prefs.hiddenLibraries
        if (hiddenIds.isEmpty()) return ""
        return "#h=" + hiddenIds.sorted().joinToString(",")
    }

    /** Pulls the user's library list and remembers it (and the hidden set stays). */
    suspend fun refreshLibraryList(
        api: JellyfinApi,
        userId: String,
        shouldCommit: () -> Boolean = { true }
    ): List<LibraryRef> {
        val generation = synchronized(libraryListCommitLock) { sessionGeneration }
        val views = api.getUserViews(userId = userId)
        val libs = views.items.mapNotNull { item ->
            item.id.takeIf { it.isNotBlank() }?.let {
                LibraryRef(id = it, name = item.name, collectionType = item.collectionType)
            }
        }
        val committed = synchronized(libraryListCommitLock) {
            if (sessionGeneration != generation || !shouldCommit()) return@synchronized false
            Prefs.knownLibraries = libs
            // Ids that no longer exist on the server must not linger in the hidden
            // set — they would silently filter nothing and confuse the log line.
            val liveIds = libs.map { it.id }.toSet()
            val hidden = Prefs.hiddenLibraries
            if (hidden.any { it !in liveIds }) Prefs.hiddenLibraries = hidden.filter { it in liveIds }.toSet()
            lastLibraryListApi = api
            lastLibraryListUserId = userId
            lastLibraryListRefreshedAtMs = now()
            true
        }
        if (!committed) return Prefs.knownLibraries
        logState()
        return libs
    }

    private fun isLibraryListFresh(api: JellyfinApi, userId: String, maxAgeMs: Long): Boolean {
        if (Prefs.knownLibraries.isEmpty()) return false
        if (lastLibraryListApi !== api || lastLibraryListUserId != userId) return false
        val refreshedAt = lastLibraryListRefreshedAtMs
        return refreshedAt > 0L && now() - refreshedAt in 0 until maxAgeMs
    }

    /**
     * Re-reads /UserViews only when this process has not refreshed the list for
     * [api]/[userId] within [maxAgeMs]. Serialized so concurrent launcher queries
     * share one refresh.
     */
    suspend fun refreshLibraryListIfStale(
        api: JellyfinApi,
        userId: String,
        maxAgeMs: Long = LibraryIndexSync.MIN_INTERVAL_MS,
        shouldCommit: () -> Boolean = { true }
    ): List<LibraryRef> {
        if (isLibraryListFresh(api, userId, maxAgeMs)) return Prefs.knownLibraries
        return libraryListRefreshMutex.withLock {
            if (isLibraryListFresh(api, userId, maxAgeMs)) return@withLock Prefs.knownLibraries
            if (!shouldCommit()) return@withLock Prefs.knownLibraries
            refreshLibraryList(api, userId, shouldCommit)
        }
    }

    internal val sessionGenerationSnapshot: Long
        get() = synchronized(libraryListCommitLock) { sessionGeneration }

    /** Invalidates any in-flight library-list refresh started under an earlier session. */
    fun onSessionChanged() {
        synchronized(libraryListCommitLock) {
            sessionGeneration++
            lastLibraryListApi = null
            lastLibraryListUserId = null
            lastLibraryListRefreshedAtMs = 0L
        }
        cursorStore.resetCursors()
    }

    /**
     * Browse query (shelves, library tabs, search): honours the hidden set.
     * A query already scoped to a parent (album tracklist, playlist tracks) or
     * to a known id set (Atmos hydration) is passed through untouched — that is
     * a direct item lookup, not a browse.
     */
    suspend fun queryItems(api: JellyfinApi, userId: String, q: ItemsQuery): ItemsResponse =
        queryItemsImpl(api, userId, q)

    /**
     * Bounded variant of [queryItems] for latency-sensitive callers such as the TV
     * launcher. Fans out visible-library and playlist requests concurrently under
     * [timeoutMs], returning merged results from whichever requests completed if
     * the deadline expires, or `null` if the deadline elapsed without matches.
     */
    internal suspend fun queryItemsBounded(
        api: JellyfinApi,
        userId: String,
        q: ItemsQuery,
        timeoutMs: Long
    ): ItemsResponse? = queryItemsBoundedImpl(api, userId, q, timeoutMs)

    /** Same treatment for the album-artist endpoint (Artists tab + Home shelf). */
    suspend fun queryAlbumArtists(
        api: JellyfinApi,
        userId: String,
        sortBy: String = "SortName",
        sortOrder: String = "Ascending",
        limit: Int = 200,
        startIndex: Int = 0,
        fields: String = "PrimaryImageAspectRatio",
        imageTypeLimit: Int = 1,
        nameStartsWithOrGreater: String? = null
    ): ItemsResponse = queryAlbumArtistsImpl(
        api, userId, sortBy, sortOrder, limit, startIndex, fields, imageTypeLimit, nameStartsWithOrGreater
    )

    /** Startup / settings-time breadcrumb: who is visible and who is hidden. */
    fun logState() {
        val libs = Prefs.knownLibraries
        val hiddenIds = hidden()
        Log.i(
            LIBS_TAG,
            if (hiddenIds.isEmpty()) {
                "strategy=single (no hidden libraries) known=[${libs.joinToString(",") { it.id }}]"
            } else {
                "known=[${libs.joinToString(",") { "${it.id}:${it.name}" }}]" +
                    " visible=[${libs.filterNot { it.id in hiddenIds }.joinToString(",") { it.id }}]" +
                    " hidden=[${hiddenIds.sorted().joinToString(",")}] strategy=per-library"
            }
        )
    }

    /** Call after any change of the hidden set / library list. */
    fun clearCaches() {
        cursorStore.resetCursors()
        synchronized(libraryListCommitLock) {
            lastLibraryListApi = null
            lastLibraryListUserId = null
            lastLibraryListRefreshedAtMs = 0L
        }
    }
}
