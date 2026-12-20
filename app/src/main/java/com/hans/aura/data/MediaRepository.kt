package com.hans.aura.data

import com.hans.aura.di.SessionScope
import com.hans.aura.model.Album
import com.hans.aura.model.Artist
import com.hans.aura.model.MediaItem
import com.hans.aura.model.MediaPage
import com.hans.aura.model.Playlist
import com.hans.aura.model.Track
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import retrofit2.HttpException

/**
 * Main-safe facade over the browse layer.
 *
 * Screens used to call `JellyfinApi` + [LibraryFilter] + [LibraryCache] +
 * [PagedLibrary] + [AtmosBrowse] directly, which meant every new screen had to
 * re-derive the caching/paging/filtering rules (and could forget one — the
 * "hidden library still shows albums" class of bug). ViewModels/state holders
 * now talk to this single object instead:
 *
 *  - server calls run on `Dispatchers.IO`, so callers never block the main
 *    thread on a server round-trip;
 *  - cached reads are memory-only and cheap ([cachedPage], [cachedGenres]);
 *  - browse queries still go through [LibraryFilter], so library selection and
 *    the Atmos preference keep their exact existing semantics.
 *
 * This is a facade, NOT a new cache: [LibraryCache] (24h TTL) and [PagedLibrary]
 * (session-scoped pages) remain the stores, and the key grammar is unchanged.
 */
class MediaRepository(
    private val jellyfin: JellyfinClient,
    internal val sessionProvider: () -> Session? = { jellyfin.auth.session },
    /**
     * Per-playlist write gate. The container passes the single app-wide
     * instance so every caller (detail screen, add dialogs, context menus)
     * serializes against the same lock; the default keeps independent
     * constructions (tests, detached repositories) working.
     */
    private val playlistWrites: PlaylistWrites = PlaylistWrites(),
    /** Local copy of the library; null or not ready means every query goes to the server. */
    private val index: LibraryIndex? = null,
    internal val sessionScope: SessionScope = index?.sessionScope ?: SessionScope(),
    /** Rule-based playlists kept on the device; their ids never reach the server. */
    private val smartPlaylists: SmartPlaylists? = null
) {
    internal val libraryCache: LibraryCache get() = sessionScope.libraryCache
    internal val pagedLibrary: PagedLibrary get() = sessionScope.pagedLibrary
    internal val atmosCatalog: AtmosCatalog get() = sessionScope.atmosCatalog
    internal val favorites: Favorites get() = sessionScope.favorites
    internal val atmosBrowse: AtmosBrowse = AtmosBrowse(libraryCache, atmosCatalog, favorites)
    private val _playlistRevisions = MutableStateFlow<Map<String, Long>>(emptyMap())
    internal val playlistRevisions = _playlistRevisions.asStateFlow()

    /** Bumped when an index sync changed the library lists. */
    internal val libraryRevisions: StateFlow<Long> = index?.revision ?: MutableStateFlow(0L)

    /** Launcher search foreground network budget before falling back to a ready index. */
    internal var launcherSearchTimeoutMs: Long = DEFAULT_LAUNCHER_SEARCH_TIMEOUT_MS

    internal fun api(): JellyfinApi = jellyfin.api

    /** The index mirrors the Jellyfin library only; another backend never reads it. */
    internal fun index(): LibraryIndex? = index?.takeIf { MusicSources.current?.supportsLocalIndex ?: true }

    suspend fun removeFromPlaylist(playlistId: String, itemId: String, occurrence: Int) = withContext(Dispatchers.IO) {
        // The read and the write are one critical section: an add or a move
        // committing in between would be erased by the full-list rewrite.
        // Only Aura's writes are covered (see [PlaylistWrites]); the server
        // has no conditional update to guard against external clients.
        playlistWrites.withPlaylist(playlistId) {
            // Everything up to `write` is a read or a local check. If any of it
            // fails, no request that can change the server was sent, so the
            // visible list is still valid: classify it FAILED explicitly
            // instead of letting the UI guess from the exception type.
            val write: suspend () -> retrofit2.Response<Unit> = try {
                require(itemId.isNotBlank()) { "Missing playlist item id" }
                require(occurrence >= 0) { "Invalid playlist occurrence" }
                val items = api().getPlaylistItems(playlistId, checkNotNull(userId()) { "Not signed in" }).items
                checkShownOrder(playlistId, items)
                val matches = items.indices.filter { items[it].id == itemId }
                val index = matches.getOrNull(occurrence) ?: throw PlaylistEditRefused(
                    PlaylistEditRefused.Reason.ENTRY_GONE, "Playlist entry no longer exists"
                )
                if (matches.size == 1) {
                    val entryId = checkNotNull(items[index].playlistItemId?.takeIf { it.isNotBlank() }) {
                        "Missing playlist entry id"
                    }
                    suspend { api().removeFromPlaylist(playlistId, entryId) }
                } else {
                    if (api().getPlaylist(playlistId).itemIds.size > items.size) {
                        throw PlaylistEditRefused(
                            PlaylistEditRefused.Reason.HIDDEN_TRACKS,
                            "This playlist has tracks you can't see, so one copy can't be removed safely"
                        )
                    }
                    val ids = items.filterIndexed { i, _ -> i != index }.map { it.id }
                    suspend { api().updatePlaylist(playlistId, PlaylistItemsUpdate(ids = ids)) }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (e: PlaylistEditException) {
                throw e
            } catch (t: Throwable) {
                throw PlaylistEditException(PlaylistEditOutcome.FAILED, t)
            }
            // Once the write is attempted the outcome is no longer knowable
            // from an exception: a lost response may hide a committed edit.
            // Evict before rethrowing so the next read reconciles with the
            // server instead of serving the pre-edit list.
            val response = try {
                write()
            } catch (c: CancellationException) {
                evictPlaylistLists(playlistId)
                throw c
            } catch (t: Throwable) {
                evictPlaylistLists(playlistId)
                throw PlaylistEditException(PlaylistEditOutcome.UNKNOWN, t)
            }
            evictPlaylistLists(playlistId)
            if (!response.isSuccessful) {
                // A 4xx did not commit; a 5xx may have.
                val outcome = if (response.code() in 400..499) {
                    PlaylistEditOutcome.FAILED
                } else {
                    PlaylistEditOutcome.UNKNOWN
                }
                throw PlaylistEditException(outcome, HttpException(response))
            }
        }
    }

    /**
     * Row orders the index answered with. They can be older than the server's, and an edit
     * names its row by position: [checkShownOrder] keeps it from hitting another one.
     */
    internal val indexedOrders = ConcurrentHashMap<String, List<String>>()

    /** Call inside the write gate with a fresh server read; a refused edit makes the screen read again. */
    internal fun checkShownOrder(playlistId: String, items: List<JellyfinItem>) {
        val shown = indexedOrders[playlistId] ?: return
        if (shown == items.filter { it.type == "Audio" }.map { it.id }) return
        evictPlaylistLists(playlistId)
        // UNKNOWN although nothing was written: it is the outcome that reloads the list.
        throw PlaylistEditException(
            PlaylistEditOutcome.UNKNOWN, IllegalStateException("The playlist was changed elsewhere")
        )
    }

    internal fun evictPlaylistLists(playlistId: String) {
        indexedOrders.remove(playlistId)
        libraryCache.evict("col:$playlistId")
        libraryCache.clearDiskLists()
        index()?.playlistChanged(playlistId)
    }

    internal fun userId(): String? = sessionProvider()?.userId

    fun cachedPage(key: String): MediaPage<MediaItem>? = cachedPageImpl(key)

    fun cachedPageRequiresRefresh(key: String): Boolean = cachedPageRequiresRefreshImpl(key)

    fun hasCachedPage(key: String): Boolean = hasCachedPageImpl(key)

    suspend fun cachedLibraryPage(key: String, sortBy: String): MediaPage<MediaItem>? =
        cachedLibraryPageImpl(key, sortBy)

    suspend fun libraryPage(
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
    ): MediaPage<MediaItem> = libraryPageImpl(
        key, kind, sortBy, desc, likedOnly, atmos, letter, startIndex, limit, replace, valid
    )

    suspend fun createPlaylist(userId: String, name: String, trackIds: List<String>): Playlist {
        val altSource = MusicSources.current?.takeIf { it.ownsSessionData }
        val created = withContext(Dispatchers.IO) {
            if (altSource != null) {
                return@withContext altSource.createPlaylist(userId, name, trackIds)
            }
            val raw = api().createPlaylist(
                name = name,
                ids = trackIds.joinToString(","),
                userId = userId,
                body = PlaylistRequest(name = name, ids = trackIds, userId = userId)
            )
            if (userId == userId()) index()?.playlistCreated(raw.id, name, trackIds)
            raw.toDomainItem() as? Playlist ?: Playlist(id = raw.id, name = raw.name)
        }
        // Serialize invalidation with LibraryViewModel's page writes on Main.
        withContext(Dispatchers.Main.immediate) {
            libraryCache.evict("home_playlists:$userId")
            val prefix = LibraryCache.tabKeyPrefix("Playlists", userId)
            libraryCache.evictWhere { it.startsWith(prefix) }
            pagedLibrary.evictWhere { it.startsWith(prefix) }
            libraryCache.clearDiskLists()
            _playlistRevisions.update { it + (userId to ((it[userId] ?: 0L) + 1)) }
        }
        return created
    }

    /** Smart playlists exist only here: their ids must never reach the server. */
    internal suspend fun smartTracks(id: String): List<JellyfinItem> {
        val playlist = smartPlaylists?.find(id) ?: throw SmartPlaylistUnavailableException("Smart playlist not found")
        return index()?.smartTracks(playlist.rules)
            ?: throw SmartPlaylistUnavailableException("The library index is not ready")
    }

    /** The stub item of a smart playlist, or null when [id] names none of this profile's. */
    internal fun smartItem(id: String): JellyfinItem? =
        smartPlaylists?.find(id)?.let { JellyfinItem(id = it.id, name = it.name, type = "Playlist") }

    internal suspend fun rawPlaylistItems(playlistId: String): List<JellyfinItem> = withContext(Dispatchers.IO) {
        MusicSources.current?.takeIf { it.ownsSessionData }?.let { return@withContext it.playlistItems(playlistId) }
        val uid = checkNotNull(userId()) { "Not signed in" }
        if (SmartPlaylists.isSmart(playlistId)) return@withContext smartTracks(playlistId)
        index()?.playlistItems(playlistId)?.also { rows -> indexedOrders[playlistId] = rows.map { it.id } }
            ?: api().getPlaylistItems(playlistId, uid).items.also { indexedOrders.remove(playlistId) }
    }

    suspend fun playlistItems(playlistId: String): List<Track> = rawPlaylistItems(playlistId).toTracks()

    suspend fun addToPlaylist(playlistId: String, trackIds: List<String>) = withContext(Dispatchers.IO) {
        val uid = checkNotNull(userId()) { "Not signed in" }
        val altSource = MusicSources.current?.takeIf { it.ownsSessionData }
        // Queued behind a duplicate removal's read-modify-write so the rewrite
        // cannot erase this add.
        playlistWrites.withPlaylist(playlistId) {
            if (altSource != null) {
                altSource.addToPlaylist(playlistId, trackIds)
            } else {
                val resp = api().addToPlaylist(playlistId, trackIds.joinToString(","), uid)
                if (!resp.isSuccessful) throw HttpException(resp)
            }
            libraryCache.evict("col:$playlistId")
            libraryCache.evict("home_playlists:$uid")
            libraryCache.evictWhere { it.startsWith("home_pinned:$uid:") }
            libraryCache.clearDiskLists()
            index()?.playlistChanged(playlistId)
        }
    }

    /**
     * Moves [itemId] to [visibleIndex] in the playlist as the screen shows it
     * (Audio rows only).
     *
     * The destination is resolved against a fresh server read *inside* the
     * playlist write gate, not against the screen's list or the cache: a
     * duplicate removal queued before this call rewrites the whole playlist
     * and would otherwise leave the visible row pointing at a stale absolute
     * index. Jellyfin has no conditional move, so an external client can still
     * change the list between this read and the move; Aura's own writes are
     * serialized by [PlaylistWrites].
     *
     * @throws IllegalStateException when no Audio row exists at [visibleIndex]
     * (the playlist changed while the menu was open).
     * @throws HttpException when the server rejects the move.
     */
    suspend fun movePlaylistItemToVisibleIndex(
        playlistId: String,
        itemId: String,
        visibleIndex: Int
    ) = withContext(Dispatchers.IO) {
        val altSource = MusicSources.current?.takeIf { it.ownsSessionData }
        playlistWrites.withPlaylist(playlistId) {
            require(itemId.isNotBlank()) { "Missing playlist item id" }
            require(visibleIndex >= 0) { "Invalid playlist row" }
            if (altSource != null) {
                try {
                    altSource.movePlaylistItem(playlistId, itemId, visibleIndex)
                } finally {
                    evictPlaylistLists(playlistId)
                }
                return@withPlaylist
            }
            val items = api().getPlaylistItems(playlistId, checkNotNull(userId()) { "Not signed in" }).items
            checkShownOrder(playlistId, items)
            val serverIndex = checkNotNull(
                items.withIndex().filter { it.value.type == "Audio" }.getOrNull(visibleIndex)
            ) { "Playlist row no longer exists" }.index
            // Evict on every outcome: a 5xx or a lost response may hide a
            // committed move, and a 4xx cannot have changed the order.
            val response = try {
                api().movePlaylistItem(playlistId, itemId, serverIndex)
            } catch (t: Throwable) {
                evictPlaylistLists(playlistId)
                throw t
            }
            evictPlaylistLists(playlistId)
            if (!response.isSuccessful) throw HttpException(response)
        }
    }

    /** Per-item gate so favourite writes reach Jellyfin in toggle order and the index takes the last one. */
    private val favoriteLocks = ConcurrentHashMap<String, Mutex>()

    suspend fun toggleFavorite(item: MediaItem): Boolean? = withContext(Dispatchers.IO) {
        // A smart playlist lives on the device only; the server knows no such id.
        if (SmartPlaylists.isSmart(item.id)) return@withContext null
        val uid = userId() ?: return@withContext null
        val altSource = MusicSources.current?.takeIf { it.ownsSessionData }
        favoriteLocks.getOrPut(item.id) { Mutex() }.withLock {
            if (altSource != null) {
                if (!altSource.supportsFavorites) return@withLock null
                return@withLock favorites.toggleWith(uid, item, persist = { now ->
                    altSource.setFavorite(item.id, now)
                })
            }
            suspend fun store(favorite: Boolean) { if (uid == userId()) index()?.setFavorite(item.id, favorite) }
            favorites.toggle(api(), uid, item, ::store).also {
                // A sync may have stored the optimistic value meanwhile.
                if (it == null) store(favorites.isFavorite(item))
            }
        }
    }

    suspend fun preferredLyrics(itemId: String, isSpatial: Boolean = false): List<LyricLine> = withContext(Dispatchers.IO) {
        LyricsStore.fetchPreferred(api(), itemId, isSpatial)
    }

    // ---- Mixes -------------------------------------------------------------

    internal suspend fun rawInstantMix(itemId: String, limit: Int): List<JellyfinItem> = withContext(Dispatchers.IO) {
        val uid = userId() ?: return@withContext emptyList()
        MusicSources.current?.takeIf { it.ownsSessionData }?.let {
            return@withContext it.instantMix(itemId, uid, limit)
        }
        api().instantMix(itemId, userId = uid, limit = limit).items
    }

    internal suspend fun rawArtistInstantMix(artistId: String, limit: Int): List<JellyfinItem> = withContext(Dispatchers.IO) {
        val uid = userId() ?: return@withContext emptyList()
        MusicSources.current?.takeIf { it.ownsSessionData }?.let {
            return@withContext it.artistInstantMix(artistId, uid, limit)
        }
        api().artistInstantMix(artistId, userId = uid, limit = limit).items
    }

    internal suspend fun rawGenreInstantMix(name: String, limit: Int): List<JellyfinItem> = withContext(Dispatchers.IO) {
        val uid = userId() ?: return@withContext emptyList()
        MusicSources.current?.takeIf { it.ownsSessionData }?.let {
            return@withContext it.genreInstantMix(name, uid, limit)
        }
        api().genreInstantMix(name, userId = uid, limit = limit).items
    }

    internal fun List<JellyfinItem>.mixTracks(): List<Track> =
        filter { it.type.isEmpty() || it.type == "Audio" }
            .map { if (it.type.isEmpty()) it.copy(type = "Audio") else it }
            .toTracks()

    suspend fun trackMix(track: Track, limit: Int): List<Track> = rawInstantMix(track.id, limit).mixTracks()

    suspend fun albumMix(album: Album, limit: Int): List<Track> = rawInstantMix(album.id, limit).mixTracks()

    suspend fun artistMix(artist: Artist, limit: Int): List<Track> = rawArtistInstantMix(artist.id, limit).mixTracks()

    suspend fun genreMix(name: String, limit: Int): List<Track> = rawGenreInstantMix(name, limit).mixTracks()

    // ---- Libraries / refresh ----------------------------------------------

    /** Re-reads /UserViews and remembers the list (Settings > Libraries). */
    suspend fun refreshLibraryList(): List<LibraryRef> = withContext(Dispatchers.IO) {
        MusicSources.current?.takeIf { it.ownsSessionData }?.let { return@withContext it.refreshLibraryList() }
        val uid = userId() ?: return@withContext emptyList()
        LibraryFilter.refreshLibraryList(api(), uid)
    }

    fun knownLibraries(): List<LibraryRef> = Prefs.knownLibraries

    /** Manual refresh: drops every cached list and stamps the refresh time. */
    suspend fun refreshAll() = withContext(Dispatchers.IO) {
        clearCaches()
        atmosBrowse.clear()
        libraryCache.markManualRefresh()
        index()?.refresh(force = true)
    }

    /** Library selection changed: the selection-scoped caches must go. */
    fun clearCaches() {
        LibraryFilter.clearCaches()
        libraryCache.clear()
        pagedLibrary.clear()
        atmosCatalog.clear()
        sessionScope.atmosFilter.resetCatalog()
    }
}
