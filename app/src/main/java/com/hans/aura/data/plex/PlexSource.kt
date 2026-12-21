package com.hans.aura.data.plex

import com.hans.aura.data.AtmosCatalog
import com.hans.aura.data.AtmosFilter
import com.hans.aura.data.ItemsResponse
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.LibraryCache
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.LibraryRef
import com.hans.aura.data.Lrclib
import com.hans.aura.data.MusicSource
import com.hans.aura.data.PagedLibrary
import com.hans.aura.data.PlaybackTarget
import com.hans.aura.data.Prefs
import com.hans.aura.data.ServerBackend
import com.hans.aura.data.SourceSessionSnapshot
import com.hans.aura.data.TimedLyricLine
import com.hans.aura.model.MediaItem
import com.hans.aura.model.MediaPage
import com.hans.aura.model.Playlist
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Standalone Plex Media Server [MusicSource] implementation.
 *
 * Uses direct-play part keys (`/library/parts/...`) with live `X-Plex-Token`
 * headers so lossless and spatial bitstreams pass through untouched.
 */
class PlexSource(
    internal val client: PlexClient,
    internal val libraryCache: LibraryCache = LibraryCache(),
    internal val pagedLibrary: PagedLibrary = PagedLibrary(),
    internal val lrclib: Lrclib = Lrclib(),
    internal val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    internal val atmosFilter: AtmosFilter = AtmosFilter()
) : MusicSource {

    override val id: String = ServerBackend.PLEX.id
    override val displayName: String = ServerBackend.PLEX.displayName
    override val ownsSessionData: Boolean = true
    override val servesArtwork: Boolean = true
    override val supportsFavorites: Boolean = true
    override val supportsInstantMix: Boolean = true
    override val reportsPlayState: Boolean = false
    override val hasPlayHistory: Boolean = true

    internal val partKeys = ConcurrentHashMap<String, String>()
    internal val metadataCache = ConcurrentHashMap<String, PlexMetadata>()
    internal val sidecarLyricsCache = ConcurrentHashMap<String, String>()
    internal val webLyricsFound = ConcurrentHashMap<String, Boolean>()
    internal val genreIdsByName = ConcurrentHashMap<String, String>()

    @Volatile
    private var musicSections: List<LibraryRef> = emptyList()

    internal val cachedAtmosCatalogs = ConcurrentHashMap<String, AtmosCatalog.Catalog>()

    private val backgroundScope = CoroutineScope(SupervisorJob() + ioDispatcher)

    override fun sessionSnapshot(): SourceSessionSnapshot? {
        val s = client.auth.session ?: return null
        return SourceSessionSnapshot(
            serverUrl = s.serverUrl,
            userId = s.userId,
            accessToken = s.accessToken,
            deviceId = client.deviceId,
            userName = s.userName,
            backend = s.backend
        )
    }

    override fun cachedWebLyricsFound(itemId: String): Boolean? = webLyricsFound[itemId]

    // ---- Streaming & Artwork -----------------------------------------------

    override fun streamUri(itemId: String, container: String?, serverUrl: String?): String {
        val host = (serverUrl ?: client.auth.session?.serverUrl).orEmpty().trimEnd('/')
        val partKey = partKeys[itemId]
        return if (!partKey.isNullOrBlank()) "$host$partKey" else "$host/library/metadata/$itemId"
    }

    override fun streamHeaders(): Map<String, String> = client.plexHeaders()

    override suspend fun streamTarget(
        itemId: String,
        container: String?,
        serverUrl: String?
    ): PlaybackTarget = withContext(ioDispatcher) {
        val host = (serverUrl ?: client.auth.session?.serverUrl).orEmpty().trimEnd('/')
        val partKey = partKeys[itemId] ?: fetchMetadataRaw(itemId)?.firstPartKey()
        val url = if (!partKey.isNullOrBlank()) "$host$partKey" else "$host/library/metadata/$itemId"
        PlaybackTarget(url = url, headers = streamHeaders())
    }

    override fun artworkUrl(itemId: String, tag: String?, maxWidth: Int): String? {
        val session = client.auth.session ?: return null
        val serverUrl = session.serverUrl.trimEnd('/')
        val token = session.accessToken
        if (serverUrl.isBlank() || token.isBlank()) return null
        val thumbPath = tag?.takeIf { it.startsWith("/") } ?: "/library/metadata/$itemId/thumb"
        val encodedPath = URLEncoder.encode(thumbPath, StandardCharsets.UTF_8.name())
        val encodedToken = URLEncoder.encode(token, StandardCharsets.UTF_8.name())
        return "$serverUrl/photo/:/transcode?width=$maxWidth&height=$maxWidth&minSize=1&upscale=1" +
            "&url=$encodedPath&X-Plex-Token=$encodedToken"
    }

    // ---- Browsing & Metadata -----------------------------------------------

    override suspend fun cached(prefix: String): List<JellyfinItem>? =
        libraryCache.get(prefix)?.also(::hydratePartKeys)

    override fun cache(prefix: String, items: List<JellyfinItem>) {
        hydratePartKeys(items)
        libraryCache.put(prefix, items)
    }

    override fun cachedPage(key: String): PagedLibrary.Page? =
        pagedLibrary.get(key)?.also { hydratePartKeys(it.items) }

    override fun storePage(key: String, items: List<JellyfinItem>, total: Int, requiresRefresh: Boolean) {
        hydratePartKeys(items)
        pagedLibrary.put(key, items, total, requiresRefresh)
    }

    private fun hydratePartKeys(items: List<JellyfinItem>) {
        for (item in items) {
            if (item.id.isBlank()) continue
            val partKey = item.mediaSources?.firstOrNull()?.path?.takeIf { it.startsWith("/") } ?: continue
            partKeys.putIfAbsent(item.id, partKey)
        }
    }

    override suspend fun browse(query: LibraryFilter.ItemsQuery, cachePrefix: String?): ItemsResponse =
        browseImpl(query, cachePrefix)

    override suspend fun libraryPage(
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
    ): MediaPage<MediaItem> = libraryPageImpl(
        key, kind, sortBy, desc, likedOnly, atmos, letter, startIndex, limit, replace, valid
    )

    override suspend fun artists(
        sortBy: String,
        sortOrder: String,
        limit: Int,
        startIndex: Int
    ): ItemsResponse = browse(
        LibraryFilter.ItemsQuery(
            includeItemTypes = "MusicArtist",
            sortBy = sortBy,
            sortOrder = sortOrder,
            limit = limit,
            startIndex = startIndex
        )
    )

    override suspend fun item(itemId: String): JellyfinItem? = withContext(ioDispatcher) {
        fetchMetadataRaw(itemId)?.toJellyfinItem()
    }

    override suspend fun artistAlbums(artistId: String, limit: Int): List<JellyfinItem> =
        withContext(ioDispatcher) {
            val container = client.api.metadataChildren(
                ratingKey = artistId,
                start = 0,
                size = limit
            ).mediaContainer
            recordAndMap(container.metadata).filter { it.type == "MusicAlbum" }
        }

    override suspend fun artistTopTracks(artistId: String, limit: Int): List<JellyfinItem> =
        withContext(ioDispatcher) {
            val sections = activeMusicSections()
            if (sections.isEmpty()) return@withContext emptyList()
            val tracks = mutableListOf<JellyfinItem>()
            for (section in sections) {
                val container = client.api.sectionAll(
                    sectionId = section.id,
                    type = PLEX_TYPE_TRACK,
                    artistId = artistId,
                    sort = "viewCount:desc",
                    start = 0,
                    size = limit
                ).mediaContainer
                tracks += recordAndMap(container.metadata)
            }
            tracks.sortedByDescending { it.userData?.playCount ?: 0 }.take(limit)
        }

    override suspend fun similarArtists(artistId: String, limit: Int): List<JellyfinItem> =
        withContext(ioDispatcher) {
            try {
                val container = client.api.similar(artistId, size = limit).mediaContainer
                recordAndMap(container.metadata).filter { it.type == "MusicArtist" }.take(limit)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                // Plex servers without Sonic Analysis or metadata match may return 404 for /similar.
                android.util.Log.w("AURA_PLEX", "similarArtists unavailable for id=$artistId: ${e::class.java.simpleName}")
                emptyList()
            }
        }

    override suspend fun search(term: String, limit: Int): ItemsResponse = searchImpl(term, limit)

    override suspend fun genres(): List<JellyfinItem> = genresImpl()

    override suspend fun setFavorite(itemId: String, favorite: Boolean): Boolean? =
        withContext(ioDispatcher) {
            val rating = if (favorite) FAVORITE_RATING else UNRATED_RATING
            val response = client.api.rate(ratingKey = itemId, rating = rating)
            if (response.isSuccessful) {
                metadataCache.remove(itemId)
                favorite
            } else {
                null
            }
        }

    override suspend fun browseLiked(
        sortBy: String,
        sortOrder: String,
        startIndex: Int,
        limit: Int
    ): ItemsResponse = browseLikedImpl(sortBy, sortOrder, startIndex, limit)

    override suspend fun recentlyPlayed(limit: Int): List<JellyfinItem> = recentlyPlayedImpl(limit)

    override fun recordPlay(itemId: String) {
        if (itemId.isBlank()) return
        backgroundScope.launch {
            try {
                scrobbleNow(itemId)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                // Play scrobble is fire-and-forget; playback must never fail if scrobble fails.
                android.util.Log.w("AURA_PLEX", "scrobble failed id=$itemId: ${e::class.java.simpleName}")
            }
        }
    }

    internal suspend fun scrobbleNow(itemId: String): Boolean = withContext(ioDispatcher) {
        val ok = client.api.scrobble(ratingKey = itemId).isSuccessful
        if (ok) metadataCache.remove(itemId)
        ok
    }

    // ---- Playlists, Mixes, Lyrics (delegated to PlexSourceExtras.kt) -------

    override suspend fun playlistItems(playlistId: String): List<JellyfinItem> =
        playlistItemsImpl(playlistId)

    override suspend fun createPlaylist(userId: String, name: String, trackIds: List<String>): Playlist =
        createPlaylistImpl(name, trackIds)

    override suspend fun addToPlaylist(playlistId: String, trackIds: List<String>) =
        addToPlaylistImpl(playlistId, trackIds)

    override suspend fun removeFromPlaylist(playlistId: String, itemId: String, occurrence: Int) =
        removeFromPlaylistImpl(playlistId, itemId, occurrence)

    override suspend fun movePlaylistItem(playlistId: String, itemId: String, visibleIndex: Int) =
        movePlaylistItemImpl(playlistId, itemId, visibleIndex)

    override suspend fun instantMix(seedId: String, userId: String, limit: Int): List<JellyfinItem> =
        instantMixImpl(seedId, limit)

    override suspend fun artistInstantMix(artistId: String, userId: String, limit: Int): List<JellyfinItem> =
        artistInstantMixImpl(artistId, limit)

    override suspend fun genreInstantMix(genreName: String, userId: String, limit: Int): List<JellyfinItem> =
        genreInstantMixImpl(genreName, limit)

    override suspend fun lyrics(itemId: String): String? = lyricsImpl(itemId)

    override suspend fun lyricsTimed(itemId: String): List<TimedLyricLine>? =
        lyricsTimedImpl(itemId, isSpatial = false)

    override suspend fun lyricsTimed(itemId: String, isSpatial: Boolean): List<TimedLyricLine>? =
        lyricsTimedImpl(itemId, isSpatial)

    // ---- Atmos -------------------------------------------------------------

    override suspend fun atmosAlbums(
        sortBy: String,
        desc: Boolean,
        favoritesOnly: Boolean,
        startIndex: Int,
        limit: Int
    ): ItemsResponse = atmosAlbumsImpl(sortBy, desc, favoritesOnly, startIndex, limit)

    override suspend fun atmosTracks(
        sortBy: String,
        desc: Boolean,
        favoritesOnly: Boolean,
        startIndex: Int,
        limit: Int
    ): ItemsResponse = atmosTracksImpl(sortBy, desc, favoritesOnly, startIndex, limit)

    override suspend fun atmosAlbumIds(): Set<String> = atmosCatalogImpl().albumIds

    override suspend fun atmosCatalog(): AtmosCatalog.Catalog = atmosCatalogImpl()

    // ---- Libraries & Caches ------------------------------------------------

    override suspend fun refreshLibraryList(): List<LibraryRef> = withContext(ioDispatcher) {
        val discovered = client.api.sections().mediaContainer.directory
            .mapNotNull { it.toMusicLibraryRef() }
        musicSections = discovered
        if (discovered.isNotEmpty()) {
            Prefs.knownLibraries = discovered
        }
        discovered
    }

    override fun knownLibraries(): List<LibraryRef> =
        musicSections.ifEmpty { Prefs.knownLibraries }

    override suspend fun refreshAll() {
        clearCaches()
        libraryCache.markManualRefresh()
    }

    override fun clearCaches() {
        backgroundScope.coroutineContext.cancelChildren()
        partKeys.clear()
        metadataCache.clear()
        sidecarLyricsCache.clear()
        webLyricsFound.clear()
        genreIdsByName.clear()
        musicSections = emptyList()
        cachedAtmosCatalogs.clear()
        client.clearSessionState()
        libraryCache.clear()
        pagedLibrary.clear()
    }

    // ---- Internal helpers --------------------------------------------------

    internal suspend fun activeMusicSections(): List<LibraryRef> {
        val all = musicSections.ifEmpty { refreshLibraryList() }
        val hidden = Prefs.hiddenLibraries
        return if (hidden.isEmpty()) all else all.filterNot { it.id in hidden }
    }

    internal suspend fun fetchMetadataRaw(ratingKey: String): PlexMetadata? {
        metadataCache[ratingKey]?.let { return it }
        val meta = client.api.metadata(ratingKey).mediaContainer.metadata.firstOrNull() ?: return null
        recordMetadata(meta)
        return meta
    }

    internal fun recordMetadata(meta: PlexMetadata) {
        if (meta.ratingKey.isBlank()) return
        metadataCache[meta.ratingKey] = meta
        meta.firstPartKey()?.let { partKeys[meta.ratingKey] = it }
    }

    internal fun recordAndMap(list: List<PlexMetadata>): List<JellyfinItem> =
        list.mapNotNull { meta ->
            recordMetadata(meta)
            meta.toJellyfinItem()
        }

    internal fun toItemsResponse(container: PlexMediaContainer, startIndex: Int): ItemsResponse {
        val mapped = recordAndMap(container.metadata)
        val total = container.totalSize ?: (startIndex + mapped.size)
        return ItemsResponse(items = mapped, totalRecordCount = total, startIndex = startIndex)
    }

    companion object {
        private const val FAVORITE_RATING = 10
        private const val UNRATED_RATING = -1
    }
}
