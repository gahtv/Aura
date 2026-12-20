package com.hans.aura.data.navidrome

import android.util.Log
import com.hans.aura.data.AtmosCatalog
import com.hans.aura.data.ItemsResponse
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.LibraryRef
import com.hans.aura.data.Lrclib
import com.hans.aura.data.LyricLine
import com.hans.aura.data.MediaRepository
import com.hans.aura.data.MusicSource
import com.hans.aura.data.PagedLibrary
import com.hans.aura.data.Prefs
import com.hans.aura.data.ServerBackend
import com.hans.aura.data.SourceSessionSnapshot
import com.hans.aura.data.TimedLyricLine
import com.hans.aura.data.UserData
import com.hans.aura.data.rawCache
import com.hans.aura.data.rawCached
import com.hans.aura.data.rawCachedPage
import com.hans.aura.data.rawStorePage
import com.hans.aura.model.MediaItem
import com.hans.aura.model.MediaPage
import com.hans.aura.model.Playlist
import com.hans.aura.util.runCatchingCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

internal enum class NavidromeItemKind { SONG, ALBUM, ARTIST, PLAYLIST }

/** [MusicSource] implementation backed by Navidrome / OpenSubsonic (`rest/<endpoint>.view`). */
class NavidromeSource(
    private val client: NavidromeClient,
    private val media: MediaRepository,
    private val lrclib: Lrclib = media.sessionScope.lrclib,
    private val scrobbleScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    lookupWebLyrics: suspend (JellyfinItem) -> List<LyricLine> = { lrclib.lookup(it) },
    cachedWebLyrics: (String) -> List<LyricLine>? = { lrclib.cached(it)?.lines }
) : MusicSource {

    override val id: String = ServerBackend.NAVIDROME.id
    override val displayName: String = ServerBackend.NAVIDROME.displayName
    override val ownsSessionData: Boolean = true
    override val servesArtwork: Boolean = true
    override val proxyLauncherArtwork: Boolean = true
    override val supportsFavorites: Boolean = true
    override val supportsInstantMix: Boolean = true
    override val reportsPlayState: Boolean = false
    override val hasPlayHistory: Boolean = true
    override val playHistoryItemType: String = "MusicAlbum"

    private val itemsCache = ConcurrentHashMap<String, JellyfinItem>()
    private val kindCache = ConcurrentHashMap<String, NavidromeItemKind>()
    @Volatile private var librariesCache: List<LibraryRef> = emptyList()

    private val playlistsHelper = NavidromePlaylists(
        client = client,
        rememberSong = { remember(it, NavidromeItemKind.SONG) },
        rememberPlaylist = { remember(it, NavidromeItemKind.PLAYLIST) }
    )

    private val browseHelper = NavidromeBrowse(
        client = client,
        playlists = playlistsHelper,
        itemsCache = itemsCache,
        remember = ::remember,
        resolveItem = ::item,
        browseLiked = ::browseLiked
    )

    private val lyricsHelper = NavidromeLyrics(
        client = client,
        lrclib = lrclib,
        resolveItem = ::item,
        lookupWebLyrics = lookupWebLyrics,
        cachedWebLyrics = cachedWebLyrics
    )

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

    // ---- Streaming & Artwork -----------------------------------------------

    override fun streamUri(itemId: String, container: String?, serverUrl: String?): String =
        client.streamUrl(itemId, serverUrl)

    override fun streamHeaders(): Map<String, String> = emptyMap()

    override fun artworkUrl(itemId: String, tag: String?, maxWidth: Int): String? =
        client.coverArtUrl(tag?.takeIf { it.isNotBlank() } ?: itemId, maxWidth)

    // ---- Browse & Paging ---------------------------------------------------

    override suspend fun cached(prefix: String): List<JellyfinItem>? = media.rawCached(prefix)
    override fun cache(prefix: String, items: List<JellyfinItem>) = media.rawCache(prefix, items)
    override fun cachedPage(key: String): PagedLibrary.Page? = media.rawCachedPage(key)
    override fun storePage(key: String, items: List<JellyfinItem>, total: Int, requiresRefresh: Boolean) =
        media.rawStorePage(key, items, total, requiresRefresh)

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
    ): MediaPage<MediaItem> = media.libraryPage(
        key, kind, sortBy, desc, likedOnly, atmos, letter, startIndex, limit, replace, valid
    )

    override suspend fun cachedLibraryPage(key: String, sortBy: String): MediaPage<MediaItem>? =
        media.cachedLibraryPage(key, sortBy)

    override fun libraryRevision(): Long = media.libraryRevisions.value
    override fun libraryRevisions(): Flow<Long> = media.libraryRevisions
    override fun playlistRevision(userId: String): Long = media.playlistRevisions.value[userId] ?: 0L
    override fun playlistRevisions(): Flow<Map<String, Long>> = media.playlistRevisions

    override suspend fun browse(query: LibraryFilter.ItemsQuery, cachePrefix: String?): ItemsResponse =
        withContext(Dispatchers.IO) {
            browseHelper.browse(query).also { result ->
                if (cachePrefix != null && result.items.isNotEmpty()) cache(cachePrefix, result.items)
            }
        }

    override suspend fun artists(sortBy: String, sortOrder: String, limit: Int, startIndex: Int): ItemsResponse =
        withContext(Dispatchers.IO) { browseHelper.artists(sortBy, sortOrder, limit, startIndex) }

    override suspend fun item(itemId: String): JellyfinItem? = withContext(Dispatchers.IO) {
        itemsCache[itemId]?.let { return@withContext it }
        // Subsonic IDs are opaque across song/album/artist/playlist; probe each endpoint until one matches.
        var firstFailure: Throwable? = null
        runCatchingCancellable { client.api.getSong(itemId).response }
            .onFailure { if (firstFailure == null) firstFailure = it }
            .getOrNull()
            ?.takeIf { it.isOk && it.song != null }?.song?.let { return@withContext remember(it.toJellyfinItem(), NavidromeItemKind.SONG) }
        runCatchingCancellable { client.api.getAlbum(itemId).response }
            .onFailure { if (firstFailure == null) firstFailure = it }
            .getOrNull()
            ?.takeIf { it.isOk && it.album != null }?.album?.let { return@withContext remember(it.toJellyfinItem(), NavidromeItemKind.ALBUM) }
        runCatchingCancellable { client.api.getArtist(itemId).response }
            .onFailure { if (firstFailure == null) firstFailure = it }
            .getOrNull()
            ?.takeIf { it.isOk && it.artist != null }?.artist?.let { return@withContext remember(it.toJellyfinItem(), NavidromeItemKind.ARTIST) }
        runCatchingCancellable { client.api.getPlaylist(itemId).response }
            .onFailure { if (firstFailure == null) firstFailure = it }
            .getOrNull()
            ?.takeIf { it.isOk && it.playlist != null }?.playlist?.let { return@withContext remember(it.toJellyfinItem(), NavidromeItemKind.PLAYLIST) }
        firstFailure?.let {
            Log.w(
                "AURA_NAV",
                "navidrome item lookup failed for id=$itemId across song/album/artist/playlist: ${it.message}",
                it
            )
        }
        null
    }

    override suspend fun artistBio(artistId: String): String? =
        withContext(Dispatchers.IO) { browseHelper.artistBio(artistId) }

    override suspend fun artistAlbums(artistId: String, limit: Int): List<JellyfinItem> =
        withContext(Dispatchers.IO) { browseHelper.artistAlbums(artistId, limit) }

    override suspend fun artistTopTracks(artistId: String, limit: Int): List<JellyfinItem> =
        withContext(Dispatchers.IO) { browseHelper.artistTopTracks(artistId, limit) }

    override suspend fun similarArtists(artistId: String, limit: Int): List<JellyfinItem> =
        withContext(Dispatchers.IO) { browseHelper.similarArtists(artistId, limit) }

    override suspend fun search(term: String, limit: Int): ItemsResponse =
        withContext(Dispatchers.IO) { browseHelper.search(term, limit) }

    override suspend fun searchFresh(term: String, limit: Int): ItemsResponse = search(term, limit)

    override suspend fun genres(): List<JellyfinItem> =
        withContext(Dispatchers.IO) { browseHelper.genres() }

    // ---- Favorites, Playlists & Mixes --------------------------------------

    override suspend fun setFavorite(itemId: String, favorite: Boolean): Boolean? = withContext(Dispatchers.IO) {
        val kind = kindCache[itemId] ?: item(itemId)?.let { kindCache[itemId] } ?: NavidromeItemKind.SONG
        try {
            val env = if (favorite) {
                client.api.star(
                    id = itemId.takeIf { kind == NavidromeItemKind.SONG },
                    albumId = itemId.takeIf { kind == NavidromeItemKind.ALBUM },
                    artistId = itemId.takeIf { kind == NavidromeItemKind.ARTIST }
                )
            } else {
                client.api.unstar(
                    id = itemId.takeIf { kind == NavidromeItemKind.SONG },
                    albumId = itemId.takeIf { kind == NavidromeItemKind.ALBUM },
                    artistId = itemId.takeIf { kind == NavidromeItemKind.ARTIST }
                )
            }
            NavidromeClient.requireOk(env)
            itemsCache[itemId]?.let { cached ->
                itemsCache[itemId] = cached.copy(userData = (cached.userData ?: UserData()).copy(isFavorite = favorite))
            }
            favorite
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            // Propagate failure as null per MusicSource.setFavorite contract so Favorites rolls back.
            Log.w("AURA_FAV", "navidrome setFavorite failed for item=$itemId: ${e.message}")
            null
        }
    }

    override suspend fun browseLiked(sortBy: String, sortOrder: String, startIndex: Int, limit: Int): ItemsResponse =
        withContext(Dispatchers.IO) {
            val songs = NavidromeBrowse.forVisibleFolders("Audio") { folderId ->
                NavidromeClient.requireOk(client.api.getStarred2(musicFolderId = folderId)).starred2?.song.orEmpty()
                    .map { remember(it.toJellyfinItem(), NavidromeItemKind.SONG) }
            }
            NavidromeBrowse.slicePage(NavidromeBrowse.sortItems(songs, sortBy, sortOrder), startIndex, limit)
        }

    override suspend fun playlistItems(playlistId: String): List<JellyfinItem> =
        withContext(Dispatchers.IO) { playlistsHelper.items(playlistId) }

    override suspend fun createPlaylist(userId: String, name: String, trackIds: List<String>): Playlist =
        withContext(Dispatchers.IO) { playlistsHelper.create(name, trackIds) }

    override suspend fun addToPlaylist(playlistId: String, trackIds: List<String>) {
        withContext(Dispatchers.IO) { playlistsHelper.add(playlistId, trackIds) }
    }

    override suspend fun removeFromPlaylist(playlistId: String, itemId: String, occurrence: Int) {
        withContext(Dispatchers.IO) { playlistsHelper.remove(playlistId, itemId, occurrence) }
    }

    override suspend fun movePlaylistItem(playlistId: String, itemId: String, visibleIndex: Int) {
        withContext(Dispatchers.IO) { playlistsHelper.move(playlistId, itemId, visibleIndex) }
    }

    override suspend fun instantMix(seedId: String, userId: String, limit: Int): List<JellyfinItem> =
        withContext(Dispatchers.IO) {
            val similar = try {
                NavidromeClient.requireOk(client.api.getSimilarSongs2(id = seedId, count = limit))
                    .similarSongs2?.song.orEmpty().map { remember(it.toJellyfinItem(), NavidromeItemKind.SONG) }
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                // getSimilarSongs2 can fail when Last.fm/metadata isn't configured; fall back to random songs.
                Log.w("AURA_MIX", "navidrome getSimilarSongs2 failed for seed=$seedId: ${e.message}")
                emptyList()
            }
            if (similar.isNotEmpty()) return@withContext similar
            NavidromeBrowse.forVisibleFolders("Audio") { folderId ->
                NavidromeClient.requireOk(client.api.getRandomSongs(size = limit, musicFolderId = folderId))
                    .randomSongs?.song.orEmpty().map { remember(it.toJellyfinItem(), NavidromeItemKind.SONG) }
            }.take(limit)
        }

    override suspend fun artistInstantMix(artistId: String, userId: String, limit: Int): List<JellyfinItem> =
        instantMix(artistId, userId, limit)

    override suspend fun genreInstantMix(genreName: String, userId: String, limit: Int): List<JellyfinItem> =
        withContext(Dispatchers.IO) {
            NavidromeBrowse.forVisibleFolders("Audio") { folderId ->
                NavidromeClient.requireOk(client.api.getRandomSongs(size = limit, genre = genreName, musicFolderId = folderId))
                    .randomSongs?.song.orEmpty().map { remember(it.toJellyfinItem(), NavidromeItemKind.SONG) }
            }.take(limit)
        }

    // ---- Lyrics, Play History, Atmos & Libraries ---------------------------

    override fun cachedWebLyricsFound(itemId: String): Boolean? = lyricsHelper.cachedWebFound(itemId)
    override suspend fun lyrics(itemId: String): String? = withContext(Dispatchers.IO) { lyricsHelper.lyrics(itemId) }
    override suspend fun lyricsTimed(itemId: String): List<TimedLyricLine>? = withContext(Dispatchers.IO) { lyricsHelper.lyricsTimed(itemId) }

    override fun recordPlay(itemId: String) {
        if (itemId.isBlank()) return
        val originSession = client.auth.session ?: return
        scrobbleScope.launch {
            if (client.auth.session != originSession) return@launch
            try {
                NavidromeClient.requireOk(client.api.scrobble(id = itemId, submission = true))
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                // Scrobbling is best-effort background telemetry; playback must never fail on it.
                Log.w("AURA_REPORT", "navidrome scrobble failed for item=$itemId: ${e.message}")
            }
        }
    }

    override suspend fun recentlyPlayed(limit: Int): List<JellyfinItem> = withContext(Dispatchers.IO) {
        if (limit <= 0) return@withContext emptyList()
        NavidromeBrowse.interleaveVisibleFolders("MusicAlbum", limit) { folderId ->
            NavidromeClient.requireOk(client.api.getAlbumList2(type = "recent", size = limit, musicFolderId = folderId))
                .albumList2?.album.orEmpty().map { remember(it.toJellyfinItem(), NavidromeItemKind.ALBUM) }
        }
    }

    override suspend fun atmosAlbums(sortBy: String, desc: Boolean, favoritesOnly: Boolean, startIndex: Int, limit: Int) = ItemsResponse()
    override suspend fun atmosTracks(sortBy: String, desc: Boolean, favoritesOnly: Boolean, startIndex: Int, limit: Int) = ItemsResponse()
    override suspend fun atmosAlbumIds(): Set<String> = emptySet()
    override suspend fun atmosCatalog(): AtmosCatalog.Catalog = AtmosCatalog.Catalog()

    override suspend fun refreshLibraryList(): List<LibraryRef> = withContext(Dispatchers.IO) {
        val libs = NavidromeClient.requireOk(client.api.getMusicFolders()).musicFolders?.musicFolder.orEmpty()
            .filter { it.idString.isNotBlank() }
            .map { LibraryRef(id = it.idString, name = it.name, collectionType = "music") }
        librariesCache = libs
        Prefs.knownLibraries = libs
        val liveIds = libs.map { it.id }.toSet()
        val hidden = Prefs.hiddenLibraries
        if (hidden.any { it !in liveIds }) Prefs.hiddenLibraries = hidden.filter { it in liveIds }.toSet()
        libs
    }

    override fun knownLibraries(): List<LibraryRef> = librariesCache

    override suspend fun refreshAll() {
        clearCaches()
        media.refreshAll()
    }

    override fun clearCaches() {
        scrobbleScope.coroutineContext.cancelChildren()
        itemsCache.clear()
        kindCache.clear()
        browseHelper.clear()
        playlistsHelper.clear()
        librariesCache = emptyList()
        lyricsHelper.clear()
        media.clearCaches()
    }

    private fun remember(item: JellyfinItem, kind: NavidromeItemKind): JellyfinItem {
        if (item.id.isNotBlank()) {
            itemsCache[item.id] = item
            kindCache[item.id] = kind
        }
        return item
    }
}
