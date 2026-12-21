package com.hans.aura.data

import com.hans.aura.model.Album
import com.hans.aura.model.MediaItem
import com.hans.aura.model.Playlist
import com.hans.aura.model.Track

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException

/**
 * Liked songs / favourite albums.
 *
 * The server is the source of truth (POST/DELETE UserFavoriteItems returns the
 * updated UserData), but the UI must not wait for a round trip on a TV remote:
 * a toggle flips an in-process override IMMEDIATELY, then either keeps it (2xx)
 * or reverts it (throw / 4xx / 5xx) with the HTTP code in the log.
 *
 * [overrides] is Compose state, so every TrackRow/ArtworkCard that reads
 * [isFavorite] re-renders its heart on the toggle frame. It is IN-PROCESS ONLY
 * (no persistence): favourites survive restarts because they live on the server
 * and come back in every item's UserData.
 */
class Favorites(
    private val libraryCache: LibraryCache = LibraryCache(),
    private val pagedLibrary: PagedLibrary = PagedLibrary()
) {
    /** id -> isFavorite, for items toggled this session. Wins over UserData. */
    private var overrides by mutableStateOf<Map<String, Boolean>>(emptyMap())

    /** When each override was made, as a [mark]; [IN_FLIGHT] until the server has answered. */
    private val madeAt = HashMap<String, Long>()

    /** Per-item token identifying the toggle that currently owns [madeAt]. */
    private val toggleTokens = HashMap<String, Long>()
    private var lastMark = 0L
    private var nextToggleToken = 0L

    @Synchronized
    fun clear() {
        overrides = emptyMap()
        madeAt.clear()
        toggleTokens.clear()
    }

    /** A point in time that [settle] can compare toggles with. */
    @Synchronized
    internal fun mark(): Long = lastMark

    /**
     * Decides between [server], read after [since], and a toggle made here. The toggle wins while
     * it is in flight or when it is newer; otherwise another client changed the item afterwards,
     * and an override that says something else is dropped.
     */
    @Synchronized
    internal fun settle(itemId: String, server: Boolean, since: Long): Boolean {
        val own = overrides[itemId] ?: return server
        if (own == server || (madeAt[itemId] ?: 0L) > since) return own
        overrides = overrides - itemId
        madeAt.remove(itemId)
        return server
    }

    /** True when [item] is liked: session override first, then server UserData. */
    internal fun isFavoriteRaw(item: JellyfinItem): Boolean =
        overrides[item.id] ?: (item.userData?.isFavorite == true)

    fun isFavorite(item: MediaItem): Boolean =
        overrides[item.id] ?: when (item) {
            is Track -> item.isFavorite
            is Album -> item.isFavorite
            is Playlist -> item.isFavorite
            else -> false
        }

    /** Same, for code that only has the id (after a toggle it is always known). */
    fun isFavorite(itemId: String): Boolean = overrides[itemId] == true

    /** Session toggle for [itemId], or null when it was not touched this session. */
    internal fun overrideFor(itemId: String): Boolean? = overrides[itemId]

    @Synchronized
    private fun set(itemId: String, value: Boolean, inFlight: Boolean = false) {
        overrides = overrides + (itemId to value)
        madeAt[itemId] = if (inFlight) IN_FLIGHT else ++lastMark
    }

    /** Publishes an in-flight override and returns the token that owns it. */
    @Synchronized
    private fun beginToggle(itemId: String, value: Boolean): Long {
        val token = ++nextToggleToken
        toggleTokens[itemId] = token
        overrides = overrides + (itemId to value)
        madeAt[itemId] = IN_FLIGHT
        return token
    }

    /**
     * Drops an abandoned in-flight override only if it is still the one this
     * toggle published. A newer toggle has a different token and keeps its
     * own optimistic state.
     */
    @Synchronized
    private fun abandonToggle(itemId: String, value: Boolean, token: Long) {
        if (toggleTokens[itemId] != token) return
        toggleTokens.remove(itemId)
        if (overrides[itemId] == value && madeAt[itemId] == IN_FLIGHT) {
            overrides = overrides - itemId
            madeAt.remove(itemId)
        }
    }

    /**
     * Settles [token]'s override only if it still owns [itemId]. A newer toggle
     * has a different token, so a late answer must not overwrite or roll it back.
     */
    @Synchronized
    private fun settleToggle(itemId: String, value: Boolean, token: Long): Boolean {
        if (toggleTokens[itemId] != token) return false
        set(itemId, value)
        return true
    }

    /**
     * Flips the favourite state for [item] optimistically and persists it to
     * the server. Returns the NEW state on success, null when it was reverted.
     *
     * Retrofit's Response never throws on 4xx/5xx, so the code decides — and a
     * failed toggle must undo the heart rather than leave the UI lying.
     *
     * [store] runs before the cached lists are dropped, so a list read right
     * after that already finds the new state in the local index.
     */
    suspend fun toggle(
        api: JellyfinApi,
        userId: String,
        item: MediaItem,
        store: suspend (Boolean) -> Unit = {}
    ): Boolean? {
        val before = isFavorite(item)
        val now = !before
        val token = beginToggle(item.id, now)
        val resp: retrofit2.Response<UserData> = try {
            if (now) api.markFavorite(item.id, userId) else api.unmarkFavorite(item.id, userId)
        } catch (c: CancellationException) {
            // Keep structured cancellation intact; retire this toggle's unconfirmed override
            // so a later refresh trusts the server again instead of an abandoned IN_FLIGHT mark.
            abandonToggle(item.id, now, token)
            throw c
        } catch (t: Throwable) {
            if (!settleToggle(item.id, before, token)) return null
            Log.w(TAG, "item=${item.id} now=$before code=ERR error=${t.message}")
            return null
        }
        if (!resp.isSuccessful) {
            if (!settleToggle(item.id, before, token)) return null
            // Best-effort error body for logging; the status code already drives the rollback.
            val body = runCatching { resp.errorBody()?.string()?.take(200) }.getOrNull()
            Log.w(TAG, "item=${item.id} now=$before code=${resp.code()} error=$body")
            return null
        }
        // Trust the server's echoed UserData when it arrives; ignore it if a newer toggle owns the item.
        if (!settleToggle(item.id, resp.body()?.isFavorite ?: now, token)) return null
        val after = isFavorite(item.id)
        Log.d(TAG, "item=${item.id} now=$after code=${resp.code()}")
        try {
            store(after)
        } finally {
            evictCaches(userId, item)
            libraryCache.clearDiskLists()
        }
        return after
    }

    /**
     * Backend-agnostic optimistic favorite toggle for non-Jellyfin [MusicSource]s.
     * [persist] returns the confirmed favorite state, or null on failure/rejection.
     */
    suspend fun toggleWith(
        userId: String,
        item: MediaItem,
        persist: suspend (Boolean) -> Boolean?,
        store: suspend (Boolean) -> Unit = {}
    ): Boolean? {
        val before = isFavorite(item)
        val now = !before
        val token = beginToggle(item.id, now)
        val confirmed = try {
            persist(now)
        } catch (c: CancellationException) {
            abandonToggle(item.id, now, token)
            throw c
        } catch (t: Throwable) {
            if (!settleToggle(item.id, before, token)) return null
            Log.w(TAG, "item=${item.id} now=$before code=ERR error=${t.message}")
            return null
        }
        if (confirmed == null) {
            if (!settleToggle(item.id, before, token)) return null
            Log.w(TAG, "item=${item.id} now=$before rejected")
            return null
        }
        if (!settleToggle(item.id, confirmed, token)) return null
        val after = isFavorite(item.id)
        try {
            store(after)
        } finally {
            evictCaches(userId, item)
            libraryCache.clearDiskLists()
        }
        return after
    }

    /** Forces a known state (e.g. seeding from a fresh server read). */
    fun adopt(itemId: String, value: Boolean) = set(itemId, value)

    /**
     * A favourite change rewrites UserData inside cached lists. Without these
     * evictions the Home shelf and every album page keep serving the pre-toggle
     * heart for the 24h TTL.
     *
     * Keys (verified against the call sites): "home_recent:<userId>",
     * "col:<albumId>" for the album tracklist, and the library tab keys
     * for Tracks and Liked, including hydrated Atmos favorites. A playlist
     * changes the Playlists tab, which lists favorites first. Each list can
     * be cached under multiple sorts and library selections.
     */
    private fun evictCaches(userId: String, item: MediaItem) {
        libraryCache.evict("home_recent:$userId")
        (item as? Track)?.albumId?.let { libraryCache.evict("col:$it") }
        fun isLikedAtmosKey(key: String) = key.substringBefore('#').endsWith(":fav")
        fun isAffectedPage(key: String): Boolean =
            key.startsWith("lib_tracks:$userId:") || key.startsWith("lib_liked:$userId:") ||
                (item is Playlist && key.startsWith(LibraryCache.tabKeyPrefix("Playlists", userId)) &&
                    // A random order does not depend on favorites and cannot be read again.
                    ":Random:" !in key) ||
                (key.startsWith("lib_atmos_tracks:$userId:") && isLikedAtmosKey(key))

        libraryCache.evictWhere { key ->
            isAffectedPage(key) ||
                (key.startsWith("atmos_audio:$userId:") && isLikedAtmosKey(key))
        }
        pagedLibrary.evictWhere(::isAffectedPage)
        Log.d(TAG, "evict item=${item.id} album=${(item as? Track)?.albumId ?: "-"} userId=$userId")
    }

    /**
     * One page of liked AUDIO, in the same 60-item shape the library tabs use.
     *
     * Nothing hidden: a single server-side query with Filters=IsFavorite (the
     * exact pass-through shape LibraryFilter itself issues in that state).
     *
     * Libraries hidden: /Items cannot exclude a library subtree, so the same
     * per-library fan-out runs and the favourite test happens here, on what
     * the fan-out returned. Slower than a server-side `Filters` query, but
     * hidden libraries can never leak into the list.
     */
    suspend fun browseLiked(
        api: JellyfinApi,
        userId: String,
        sortBy: String = "SortName",
        sortOrder: String = "Ascending",
        startIndex: Int = 0,
        limit: Int = 60
    ): ItemsResponse {
        if (!LibraryFilter.isActive()) {
            return api.getItems(
                userId = userId,
                includeItemTypes = "Audio",
                filters = "IsFavorite",
                enableUserData = true,
                recursive = true,
                sortBy = sortBy,
                sortOrder = sortOrder,
                limit = limit,
                startIndex = startIndex
            )
        }
        val liked = mutableListOf<JellyfinItem>()
        var total = 0
        var offset = 0
        while (offset < MAX_SCAN) {
            val page = LibraryFilter.queryItems(
                api, userId,
                LibraryFilter.ItemsQuery(
                    includeItemTypes = "Audio",
                    recursive = true,
                    sortBy = sortBy,
                    sortOrder = sortOrder,
                    limit = 500,
                    startIndex = offset
                )
            )
            total = page.totalRecordCount
            liked += page.items.filter { isFavoriteRaw(it) }
            offset += page.items.size
            if (page.items.isEmpty() || offset >= total) break
        }
        val all = liked.distinctBy { it.id }
        Log.d(TAG, "liked scan hidden-libs offset=$offset total=$total liked=${all.size}")
        return ItemsResponse(
            items = all.drop(startIndex).take(limit),
            totalRecordCount = all.size,
            startIndex = startIndex
        )
    }

    private companion object {
        const val TAG = "AURA_FAV"

        /** Hard ceiling on the client-side favourite scan (library selection on). */
        const val MAX_SCAN = 20_000
        const val IN_FLIGHT = Long.MAX_VALUE
    }
}
