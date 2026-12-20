package com.hans.aura.data.plex

import android.util.Log
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.LyricsStore
import com.hans.aura.data.Prefs
import com.hans.aura.data.TimedLyricLine
import com.hans.aura.data.toTimedLyricLine
import com.hans.aura.model.Playlist
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import retrofit2.HttpException

internal suspend fun PlexSource.playlistItemsImpl(playlistId: String): List<JellyfinItem> =
    withContext(ioDispatcher) {
        val container = client.api.playlistItems(playlistId).mediaContainer
        recordAndMap(container.metadata)
    }

internal suspend fun PlexSource.createPlaylistImpl(name: String, trackIds: List<String>): Playlist =
    withContext(ioDispatcher) {
        val uri = if (trackIds.isEmpty()) {
            null
        } else {
            val machineId = client.ensureMachineIdentifier()
            plexItemsUri(machineId, trackIds)
        }
        val created = client.api.createPlaylist(title = name, uri = uri)
            .mediaContainer.metadata.firstOrNull()
        val id = created?.ratingKey?.takeIf { it.isNotBlank() }
            ?: error("Plex createPlaylist returned no ratingKey")
        Playlist(id = id, name = created.title.ifBlank { name }, childCount = created.leafCount)
    }

internal suspend fun PlexSource.addToPlaylistImpl(playlistId: String, trackIds: List<String>) =
    withContext(ioDispatcher) {
        if (trackIds.isEmpty()) return@withContext
        val machineId = client.ensureMachineIdentifier()
        val response = client.api.addToPlaylist(playlistId, plexItemsUri(machineId, trackIds))
        if (!response.isSuccessful) throw HttpException(response)
    }

internal suspend fun PlexSource.removeFromPlaylistImpl(
    playlistId: String,
    itemId: String,
    occurrence: Int
) = withContext(ioDispatcher) {
    require(itemId.isNotBlank()) { "Missing playlist item id" }
    require(occurrence >= 0) { "Invalid playlist occurrence" }
    val items = client.api.playlistItems(playlistId).mediaContainer.metadata
    val matches = items.filter { it.ratingKey == itemId }
    val target = matches.getOrNull(occurrence)
        ?: throw IllegalStateException("Playlist entry no longer exists")
    val playlistItemId = target.playlistItemID?.content?.takeIf { it.isNotBlank() }
        ?: throw IllegalStateException("Missing Plex playlistItemID")
    val response = client.api.removeFromPlaylist(playlistId, playlistItemId)
    if (!response.isSuccessful) throw HttpException(response)
}

internal suspend fun PlexSource.movePlaylistItemImpl(
    playlistId: String,
    itemId: String,
    visibleIndex: Int
) = withContext(ioDispatcher) {
    require(itemId.isNotBlank()) { "Missing playlist item id" }
    require(visibleIndex >= 0) { "Invalid playlist row" }
    val items = client.api.playlistItems(playlistId).mediaContainer.metadata
    val target = items.firstOrNull {
        it.playlistItemID?.content == itemId || it.ratingKey == itemId
    } ?: throw IllegalStateException("Playlist item not found")
    val playlistItemId = target.playlistItemID?.content?.takeIf { it.isNotBlank() }
        ?: throw IllegalStateException("Missing Plex playlistItemID")
    val others = items.filterNot { it.playlistItemID?.content == playlistItemId }
    val clampedIndex = visibleIndex.coerceIn(0, others.size)
    val afterId = if (clampedIndex == 0) {
        null
    } else {
        others[clampedIndex - 1].playlistItemID?.content?.takeIf { it.isNotBlank() }
    }
    val response = client.api.movePlaylistItem(playlistId, playlistItemId, after = afterId)
    if (!response.isSuccessful) throw HttpException(response)
}

internal suspend fun PlexSource.instantMixImpl(seedId: String, limit: Int): List<JellyfinItem> =
    withContext(ioDispatcher) {
        if (limit <= 0) return@withContext emptyList()
        fetchStationTracks(seedId, limit)?.takeIf { it.isNotEmpty() }?.let { return@withContext it }
        fetchSimilarTracks(seedId, limit)?.takeIf { it.isNotEmpty() }?.let { return@withContext it }
        val seedMeta = try {
            fetchMetadataRaw(seedId)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            // Seed metadata lookup is best-effort before falling back to random section tracks.
            Log.d("AURA_PLEX", "instantMix seed metadata failed seed=$seedId: ${e.message}")
            null
        }
        val firstGenre = seedMeta?.genre?.firstOrNull()?.tag?.takeIf { it.isNotBlank() }
        if (firstGenre != null) {
            val genreTracks = genreInstantMixImpl(firstGenre, limit)
            if (genreTracks.isNotEmpty()) return@withContext genreTracks
        }
        randomSectionTracks(limit)
    }

internal suspend fun PlexSource.artistInstantMixImpl(artistId: String, limit: Int): List<JellyfinItem> =
    withContext(ioDispatcher) {
        if (limit <= 0) return@withContext emptyList()
        fetchStationTracks(artistId, limit)?.takeIf { it.isNotEmpty() }?.let { return@withContext it }
        val top = try {
            artistTopTracks(artistId, limit)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            // Fall through to random tracks if artist top tracks query fails.
            Log.d("AURA_PLEX", "artistInstantMix top tracks failed artist=$artistId: ${e.message}")
            emptyList()
        }
        if (top.size >= limit) return@withContext top.take(limit)
        val combined = (top + randomSectionTracks(limit)).distinctBy { it.id }
        combined.take(limit)
    }

internal suspend fun PlexSource.genreInstantMixImpl(genreName: String, limit: Int): List<JellyfinItem> =
    withContext(ioDispatcher) {
        if (limit <= 0) return@withContext emptyList()
        val sections = activeMusicSections()
        if (sections.isEmpty()) return@withContext emptyList()
        val genreParam = resolveGenreParam(genreName)
        sections.flatMap { section ->
            recordAndMap(
                client.api.sectionAll(
                    sectionId = section.id,
                    type = PLEX_TYPE_TRACK,
                    genre = genreParam,
                    sort = "random",
                    start = 0,
                    size = limit
                ).mediaContainer.metadata
            )
        }.distinctBy { it.id }.take(limit)
    }

internal suspend fun PlexSource.lyricsImpl(itemId: String): String? = withContext(ioDispatcher) {
    sidecarLyricsCache[itemId]?.let { return@withContext it.takeIf { s -> s.isNotBlank() } }
    val meta = try {
        fetchMetadataRaw(itemId)
    } catch (c: CancellationException) {
        throw c
    } catch (e: Exception) {
        // Sidecar lyrics metadata lookup is best-effort; caller falls back to LRCLIB when enabled.
        Log.d("AURA_PLEX", "sidecar lyrics metadata failed item=$itemId: ${e.message}")
        null
    } ?: return@withContext null
    val stream = meta.sidecarLyricsStream() ?: return@withContext null
    val serverUrl = client.auth.session?.serverUrl
    val streamPath = safeRelativePlexPath(stream.key, serverUrl)
        ?: stream.id?.let { safeRelativePlexPath("/library/streams/$it", serverUrl) }
        ?: return@withContext null
    val text = try {
        val resp = client.api.fetchStreamText(streamPath.trimStart('/'))
        if (resp.isSuccessful) resp.body()?.string()?.takeIf { it.isNotBlank() } else null
    } catch (c: CancellationException) {
        throw c
    } catch (e: Exception) {
        // Sidecar lyric stream download is best-effort; caller falls back to LRCLIB when enabled.
        Log.d("AURA_PLEX", "sidecar lyrics stream failed item=$itemId: ${e.message}")
        null
    }
    if (text != null) sidecarLyricsCache[itemId] = text
    text
}

internal fun safeRelativePlexPath(raw: String?, serverUrl: String? = null): String? {
    val trimmed = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
    if (!trimmed.startsWith("/") || trimmed.startsWith("//") || '\\' in trimmed || "://" in trimmed) {
        return null
    }
    if (!serverUrl.isNullOrBlank()) {
        val base = serverUrl.toHttpUrlOrNull() ?: return null
        val resolved = base.resolve(trimmed) ?: return null
        if (!resolved.host.equals(base.host, ignoreCase = true) || resolved.port != base.port) {
            return null
        }
    }
    return trimmed
}

internal suspend fun PlexSource.lyricsTimedImpl(
    itemId: String,
    isSpatial: Boolean
): List<TimedLyricLine>? = withContext(ioDispatcher) {
    webLyricsFound.remove(itemId)
    val rawSidecar = lyricsImpl(itemId)
    if (!rawSidecar.isNullOrBlank()) {
        val parsed = LyricsStore.parseLyricsText(rawSidecar, isSpatial)
        val synced = parsed.filter { it.isSynced }.map { it.toTimedLyricLine() }
        if (synced.isNotEmpty()) return@withContext synced
        // Sidecar exists as plain unsynced text: let LyricsState render it via lyrics() rather than overriding with LRCLIB.
        return@withContext null
    }
    if (!Prefs.lyricsWebFallback) return@withContext null
    val webLines = lrclib.cached(itemId)?.lines ?: run {
        val trackItem = item(itemId) ?: return@withContext null
        lrclib.lookup(trackItem)
    }
    webLyricsFound[itemId] = webLines.isNotEmpty()
    webLines.filter { it.isSynced }.map { it.toTimedLyricLine() }.takeIf { it.isNotEmpty() }
}

private suspend fun PlexSource.fetchStationTracks(seedId: String, limit: Int): List<JellyfinItem>? = try {
    val container = client.api.station(seedId).mediaContainer
    recordAndMap(container.metadata).filter { it.type == "Audio" }.take(limit)
} catch (c: CancellationException) {
    throw c
} catch (e: Exception) {
    // /station is optional on older or non-Plex-Pass servers; caller falls back to similar/genre/random.
    Log.d("AURA_PLEX", "station failed seed=$seedId: ${e.message}")
    null
}

private suspend fun PlexSource.fetchSimilarTracks(seedId: String, limit: Int): List<JellyfinItem>? = try {
    val container = client.api.similar(seedId, size = limit).mediaContainer
    recordAndMap(container.metadata).filter { it.type == "Audio" }.take(limit)
} catch (c: CancellationException) {
    throw c
} catch (e: Exception) {
    // /similar is optional when Sonic Analysis is unavailable; caller falls back to genre/random.
    Log.d("AURA_PLEX", "similar failed seed=$seedId: ${e.message}")
    null
}

private suspend fun PlexSource.randomSectionTracks(limit: Int): List<JellyfinItem> {
    val sections = activeMusicSections()
    if (sections.isEmpty()) return emptyList()
    return sections.flatMap { section ->
        recordAndMap(
            client.api.sectionAll(
                sectionId = section.id,
                type = PLEX_TYPE_TRACK,
                sort = "random",
                start = 0,
                size = limit
            ).mediaContainer.metadata
        )
    }.distinctBy { it.id }.take(limit)
}

internal fun plexItemsUri(machineId: String, trackIds: List<String>): String =
    "server://$machineId/$PLEX_LIBRARY_IDENTIFIER/library/metadata/${trackIds.joinToString(",")}"
