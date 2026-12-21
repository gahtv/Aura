package com.hans.aura.data

import androidx.core.text.HtmlCompat
import com.hans.aura.model.MediaItem
import com.hans.aura.model.MediaPage
import com.hans.aura.model.Track as MediaTrack
import kotlinx.coroutines.flow.Flow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap

/**
 * The server-backed [MusicSource]: a thin adapter over the existing
 * [JellyfinClient] / [MediaRepository], with no logic of its own.
 *
 * Every browse call forwards straight to [media]; the streaming side keeps the
 * two rules the player already relied on:
 *
 *  - the direct-play URL is `…/Audio/{id}/stream.{container}?static=true`, so
 *    the original bitstream (FLAC, E-AC-3 JOC) is served untouched, and
 *  - the Authorization header is built per request from the CURRENT session, so
 *    a re-sign-in or a server change can never stream with a stale token.
 */
class JellyfinSource(
    private val client: JellyfinClient,
    private val media: MediaRepository,
    private val lrclib: Lrclib = media.sessionScope.lrclib,
    private val fetchLyrics: (suspend (String) -> List<LyricLine>?)? = null,
    private val lookupLyrics: suspend (JellyfinItem) -> List<LyricLine> = { lrclib.lookup(it) },
    private val cachedWebLyrics: (String) -> List<LyricLine>? = { lrclib.cached(it)?.lines },
    private val searchWebLyrics: suspend (MediaTrack) -> List<Lrclib.Candidate> = { lrclib.search(it) }
) : MusicSource {

    override val id: String = "jellyfin"

    override val displayName: String = "Jellyfin"
    override val supportsLocalIndex: Boolean get() = true
    override val usesRepositoryBrowse: Boolean get() = true

    override val hasPlayHistory: Boolean = true
    override val playHistoryItemType: String = "Audio"
    override val supportsInstantMix: Boolean = true
    override val supportsFavorites: Boolean = true
    override val servesMotionArtwork: Boolean = true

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

    override suspend fun instantMix(seedId: String, userId: String, limit: Int): List<JellyfinItem> =
        client.api.instantMix(
            itemId = seedId,
            userId = userId,
            limit = limit,
            fields = "PrimaryImageAspectRatio,MediaSources,UserData",
            enableUserData = true
        ).items

    private val bios = ConcurrentHashMap<String, String>()
    private val primaryImageIsGif = ConcurrentHashMap<String, Boolean>()
    private val serverLyrics = ConcurrentHashMap<Pair<String, Boolean>, List<LyricLine>>()
    private val webLyricsFound = ConcurrentHashMap<String, Boolean>()
    private val webLyricMatches = ConcurrentHashMap<String, WebLyricMatch>()

    private class WebLyricMatch(val text: String, val fileName: String)

    override suspend fun artistBio(artistId: String): String? = bio(artistId)

    override suspend fun albumBio(itemId: String): String? = bio(itemId)

    private suspend fun bio(itemId: String): String? {
        if (!bios.containsKey(itemId)) {
            try {
                item(itemId)
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (e: Exception) {
                // Best-effort editorial bio fetch: fall back to no bio on server/network failure.
                android.util.Log.w("AURA_DETAIL", "bio fetch failed for item=$itemId: ${e.message}")
                return null
            }
        }
        return bios[itemId]?.takeIf { it.isNotBlank() }
    }

    internal suspend fun jellyfinLyrics(itemId: String, isSpatial: Boolean = false): List<LyricLine> {
        val key = itemId to isSpatial
        return serverLyrics[key] ?: run {
            val fetched = if (fetchLyrics != null) fetchLyrics.invoke(itemId)
                else LyricsStore.fetchCacheable(client.api, itemId, isSpatial)
            if (fetched == null) serverLyrics[key].orEmpty()
            else serverLyrics.putIfAbsent(key, fetched) ?: fetched
        }
    }

    override fun cachedWebLyricsFound(itemId: String): Boolean? = webLyricsFound[itemId]

    override val supportsProviderLyrics: Boolean = true

    override suspend fun searchProviderLyrics(
        itemId: String,
        searchWeb: Boolean
    ): ProviderLyricsResult<List<ProviderLyricMatch>> {
        val server = providerLyricsRequest {
            client.api.searchRemoteLyrics(itemId).mapNotNull { result ->
                providerMatch(result.id, result.providerName, LyricsStore.parseResponseOffMain(result.lyrics))
            }
        }
        // Server lyric providers are optional plugins (and LrcLib's is often rate limited),
        // so an empty search can ask LRCLIB directly and upload the pick instead.
        if (!searchWeb || (server as? ProviderLyricsResult.Success)?.value?.isEmpty() != true) return server
        return providerLyricsRequest {
            val track = item(itemId)?.toDomainItem() as? MediaTrack ?: return@providerLyricsRequest emptyList()
            searchWebLyrics(track).mapNotNull { candidate ->
                val lines = LyricsStore.parseLyricsText(candidate.lrc)
                val synced = lines.any { it.isSynced }
                val id = "lrclib:${candidate.id}"
                webLyricMatches[id] = WebLyricMatch(candidate.lrc, if (synced) "lyrics.lrc" else "lyrics.txt")
                providerMatch(
                    id, "LRCLIB", lines, candidate.album, candidate.durationSec?.let { (it * 1000).toLong() }, candidate.title
                )
            }
        }
    }

    private fun providerMatch(
        id: String,
        providerName: String,
        lines: List<LyricLine>,
        album: String? = null,
        durationMs: Long? = null,
        title: String? = null
    ): ProviderLyricMatch? {
        val preview = lines.asSequence().map { it.text }.filter { it.isNotBlank() }.take(4).toList()
        return if (preview.isEmpty()) null
        else ProviderLyricMatch(id, providerName, lines.any { it.isSynced }, preview, album, durationMs, title)
    }

    override suspend fun saveProviderLyrics(itemId: String, matchId: String): ProviderLyricsResult<Unit> =
        providerLyricsRequest {
            val web = webLyricMatches[matchId]
            val response = if (web == null) client.api.downloadRemoteLyrics(itemId, matchId)
            else client.api.uploadLyrics(itemId, web.fileName, web.text.toRequestBody(PLAIN_TEXT))
            val stereoLines = LyricsStore.parseResponseOffMain(response, isSpatial = false)
            val spatialLines = LyricsStore.parseResponseOffMain(response, isSpatial = true)
            // Jellyfin queues a metadata refresh after saving. Seed both timing modes now.
            serverLyrics.keys.removeIf { it.first == itemId }
            if (stereoLines.isNotEmpty()) serverLyrics[itemId to false] = stereoLines
            if (spatialLines.isNotEmpty()) serverLyrics[itemId to true] = spatialLines
            webLyricsFound.remove(itemId)
            Unit
        }

    override suspend fun lyricsTimed(itemId: String): List<TimedLyricLine>? =
        lyricsTimed(itemId, isSpatial = false)

    override suspend fun lyricsTimed(itemId: String, isSpatial: Boolean): List<TimedLyricLine>? {
        webLyricsFound.remove(itemId)
        val local = jellyfinLyrics(itemId, isSpatial)
        val lines = if (local.isNotEmpty() || !Prefs.lyricsWebFallback) local else {
            // A cached web result needs no track metadata: skip the item fetch.
            val web = cachedWebLyrics(itemId) ?: lookupLyrics(item(itemId) ?: return null)
            web.also { webLyricsFound[itemId] = it.isNotEmpty() }
        }
        return lines.filter { it.isSynced }.map { it.toTimedLyricLine() }
            .takeIf { it.isNotEmpty() }
    }

    override suspend fun motionArtworkTarget(itemId: String): MotionArtworkTarget? {
        if (itemId.isBlank()) return null
        val serverUrl = client.auth.session?.serverUrl?.trimEnd('/')?.takeIf { it.isNotBlank() }
            ?: return null
        val cacheKey = "$serverUrl|$itemId"
        val isGif = primaryImageIsGif[cacheKey] ?: probePrimaryImageIsGif(itemId)?.also {
            primaryImageIsGif[cacheKey] = it
        }
        if (isGif != true) return null
        // Omit maxWidth/format so Jellyfin serves the original animated GIF bytes untouched.
        return MotionArtworkTarget(
            url = "$serverUrl/Items/$itemId/Images/Primary",
            type = MotionArtworkType.AnimatedImage
        )
    }

    private suspend fun probePrimaryImageIsGif(itemId: String): Boolean? = try {
        val response = client.api.headPrimaryImage(itemId)
        when {
            response.isSuccessful -> {
                val mime = response.headers()["Content-Type"]
                    ?.substringBefore(';')
                    ?.trim()
                mime.equals(GIF_MIME_TYPE, ignoreCase = true)
            }
            response.code() in 400..499 -> false
            else -> null
        }
    } catch (c: kotlinx.coroutines.CancellationException) {
        throw c
    } catch (e: Exception) {
        android.util.Log.d("AURA_DETAIL", "primary image probe failed item=$itemId: ${e.message}", e)
        null
    }

    // ---- Streaming ---------------------------------------------------------

    override fun streamUri(itemId: String, container: String?, serverUrl: String?): String {
        val host = serverUrl ?: client.auth.session?.serverUrl ?: ""
        return AuthStore.audioStreamUrl(host, itemId, container)
    }

    override fun streamHeaders(): Map<String, String> = mapOf(
        HEADER_AUTHORIZATION to client.auth.authHeader(
            client.auth.session,
            client.deviceId,
            APP_NAME,
            APP_VERSION
        )
    )

    override suspend fun streamTarget(
        itemId: String,
        container: String?,
        serverUrl: String?
    ): PlaybackTarget = PlaybackTarget(
        url = streamUri(itemId, container, serverUrl),
        // Read the session per call: the token that belongs to the session in
        // effect right now, not the one present when the queue was built.
        headers = streamHeaders()
    )

    // ---- Browse ------------------------------------------------------------

    override suspend fun cached(prefix: String): List<JellyfinItem>? = media.rawCached(prefix)

    override fun cache(prefix: String, items: List<JellyfinItem>) = media.rawCache(prefix, items)

    override suspend fun browse(query: LibraryFilter.ItemsQuery, cachePrefix: String?): ItemsResponse =
        media.rawBrowse(query, cachePrefix)

    override suspend fun playlistItems(playlistId: String): List<JellyfinItem> =
        media.rawPlaylistItems(playlistId)

    override suspend fun removeFromPlaylist(playlistId: String, itemId: String, occurrence: Int) =
        media.removeFromPlaylist(playlistId, itemId, occurrence)

    override suspend fun recentlyPlayed(limit: Int): List<JellyfinItem> = media.rawRecentlyPlayed(limit)

    override suspend fun recentArtists(limit: Int): List<JellyfinItem> = media.rawRecentArtists(limit)

    override suspend fun artists(
        sortBy: String,
        sortOrder: String,
        limit: Int,
        startIndex: Int
    ): ItemsResponse = media.rawArtists(sortBy, sortOrder, limit, startIndex)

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

    override suspend fun item(itemId: String): JellyfinItem? = media.rawItem(itemId)?.also { item ->
        bios[itemId] = item.overview?.let {
            HtmlCompat.fromHtml(it, HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim()
        }.orEmpty()
    }

    override suspend fun artistAlbums(artistId: String, limit: Int): List<JellyfinItem> =
        media.rawArtistAlbums(artistId, limit)

    override suspend fun artistTopTracks(artistId: String, limit: Int): List<JellyfinItem> =
        media.rawArtistTopTracks(artistId, limit)

    override suspend fun similarArtists(artistId: String, limit: Int): List<JellyfinItem> =
        media.rawSimilarArtists(artistId, limit)

    override suspend fun search(term: String, limit: Int): ItemsResponse = media.rawSearch(term, limit)

    override suspend fun searchFresh(term: String, limit: Int): ItemsResponse = media.rawSearchFresh(term, limit)

    override suspend fun genres(): List<JellyfinItem> = media.rawGenres()

    override suspend fun atmosAlbums(
        sortBy: String,
        desc: Boolean,
        favoritesOnly: Boolean,
        startIndex: Int,
        limit: Int
    ): ItemsResponse = media.rawAtmosAlbums(sortBy, desc, favoritesOnly, startIndex, limit)

    override suspend fun atmosTracks(
        sortBy: String,
        desc: Boolean,
        favoritesOnly: Boolean,
        startIndex: Int,
        limit: Int
    ): ItemsResponse = media.rawAtmosTracks(sortBy, desc, favoritesOnly, startIndex, limit)

    override suspend fun atmosAlbumIds(): Set<String> = media.atmosAlbumIds()

    override suspend fun atmosCatalog(): AtmosCatalog.Catalog = media.atmosCatalog()

    override suspend fun refreshLibraryList(): List<LibraryRef> = media.refreshLibraryList()

    override fun knownLibraries(): List<LibraryRef> = media.knownLibraries()

    override suspend fun refreshAll() {
        clearCaches()
        media.refreshAll()
    }

    override fun clearCaches() {
        bios.clear()
        primaryImageIsGif.clear()
        serverLyrics.clear()
        webLyricsFound.clear()
        webLyricMatches.clear()
        media.clearCaches()
    }

    private companion object {
        /** Standard Authorization scheme the server expects (10.10+). */
        const val HEADER_AUTHORIZATION = "Authorization"
        const val GIF_MIME_TYPE = "image/gif"
        val PLAIN_TEXT = "text/plain; charset=utf-8".toMediaType()
    }
}
