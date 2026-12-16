package com.hans.aura.data

import com.hans.aura.model.Track as MediaTrack
import android.util.Log
import com.hans.aura.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * LRCLIB (https://lrclib.net) lyrics fallback.
 *
 * Jellyfin only returns lyrics for tracks whose library has them. When the
 * server has nothing AND the user switched on Settings > "Look up lyrics
 * online", the lyrics pane asks LRCLIB instead. Everything here is
 * best-effort: no exception escapes, a timeout or 5xx is logged and treated as
 * "no lyrics", and playback is never touched.
 *
 * Requests (plain HTTPS GET, no key in the query string):
 *   /api/get?artist_name=&track_name=&album_name=&duration=
 *   /api/search?track_name=&artist_name=        (when /api/get has no match)
 *
 * Headers: `Lrclib-App-Id` (BuildConfig.LRCLIB_APP_ID, omitted when a build has
 * no .env) and `Lrclib-Client: Aura <version> (https://github.com/gahtv/Aura)`.
 */
class Lrclib {

    /** Per-track in-process cache, including instrumental matches and authoritative misses. */
    private val cache = ConcurrentHashMap<String, LyricsResult>()

    /** Number of cached track lookup outcomes (logged when a session ends). */
    val size: Int get() = cache.size

    /** Drops all cached track lookup outcomes (called on session end / profile switch). */
    fun clear() = cache.clear()

    @Serializable
    private data class Track(
        val id: Long = 0,
        val trackName: String? = null,
        val artistName: String? = null,
        val albumName: String? = null,
        val duration: Double? = null,
        val instrumental: Boolean = false,
        val plainLyrics: String? = null,
        val syncedLyrics: String? = null
    )

    /** Last known result for [itemId], or null when nothing has been looked up yet. */
    fun cached(itemId: String): LyricsResult? = cache[itemId]

    /**
     * Compatibility view for consumers that only need lyric lines.
     */
    suspend fun lookup(item: MediaTrack): List<LyricLine> = lookupResult(item).lines

    suspend fun lookup(item: JellyfinItem): List<LyricLine> =
        (item.toDomainItem() as? MediaTrack)?.let { lookup(it) }.orEmpty()

    /** Look [item] up without losing authoritative instrumental matches. Never throws. */
    suspend fun lookupResult(item: MediaTrack): LyricsResult = cachedLookup(item) {
        withContext(Dispatchers.IO) {
            val targetSec = (item.durationMs / 1000.0).roundToLong()
            val artist = primaryArtist(item)
            val track = item.name.trim()
            if (track.isBlank()) return@withContext LyricsResult.NotFound
            fetchGet(artist, track, item.album.orEmpty(), targetSec)
                ?: toResult(pick(fetchSearch(artist, track), targetSec))
        }
    }

    /** One recording the user can pick in Find lyrics; [lrc] is the text uploaded to the server. */
    data class Candidate(val id: Long, val title: String?, val album: String?, val durationSec: Double?, val lrc: String)

    /** Every LRCLIB recording of [item] with lyrics, best match first. Empty on any failure. */
    suspend fun search(item: MediaTrack): List<Candidate> = withContext(Dispatchers.IO) {
        val track = item.name.trim()
        if (track.isBlank()) return@withContext emptyList()
        try {
            candidates(fetchSearch(primaryArtist(item), track), (item.durationMs / 1000.0).roundToLong())
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            Log.w(TAG, "AURA_LRCLIB search item=${item.id} ${e.javaClass.simpleName}: ${e.message}")
            emptyList()
        }
    }

    internal fun parseCandidates(body: String, targetSec: Long): List<Candidate> =
        candidates(json.decodeFromString(trackListSerializer, body), targetSec)

    private fun candidates(tracks: List<Track>, targetSec: Long): List<Candidate> =
        tracks.filterNot { it.instrumental }
            .sortedBy { rank(it, targetSec) }
            .mapNotNull { t ->
                val lrc = t.syncedLyrics?.takeIf { it.isNotBlank() } ?: t.plainLyrics?.takeIf { it.isNotBlank() }
                lrc?.let { Candidate(t.id, t.trackName, t.albumName, t.duration, it) }
            }
            .distinctBy { it.lrc }

    internal suspend fun cachedLookup(item: MediaTrack, load: suspend () -> LyricsResult): LyricsResult {
        cache[item.id]?.let { return logAndReturn(item, it, "cached") }
        val parsed = try {
            load()
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            // Never cache an error: a transient network failure should be
            // retryable the next time this track is opened.
            Log.w(TAG, "AURA_LRCLIB item=${item.id} result=error dur=${item.durationMs / 1000} ${t.javaClass.simpleName}: ${t.message}")
            return LyricsResult.NotFound
        }

        cache[item.id] = parsed
        return logAndReturn(item, parsed, when (parsed) {
            LyricsResult.Instrumental -> "instrumental"
            LyricsResult.NotFound -> "miss"
            is LyricsResult.Lyrics -> "hit"
        })
    }

    private fun logAndReturn(item: MediaTrack, lyrics: LyricsResult, result: String): LyricsResult {
        Log.i(TAG, "AURA_LRCLIB item=${item.id} result=$result dur=${item.durationMs / 1000} lines=${lyrics.lines.size}")
        return lyrics
    }

    /** LRCLIB matches on ONE artist: prefer the album artist, then the first credited artist. */
    private fun primaryArtist(item: MediaTrack): String {
        item.albumArtists.firstOrNull()?.name?.takeIf { it.isNotBlank() }?.let { return it }
        item.artists.firstOrNull()?.name?.takeIf { it.isNotBlank() }?.let { return it }
        return item.artistNames.substringBefore(',').trim()
    }

    /** GET /api/get — one exact recording. Null on 404 / no body. */
    private fun fetchGet(artist: String, track: String, album: String, durationSec: Long): LyricsResult? {
        val url = "https://$HOST/api/get".toHttpUrl().newBuilder()
            .addQueryParameter("artist_name", artist)
            .addQueryParameter("track_name", track)
            .apply { if (album.isNotBlank()) addQueryParameter("album_name", album) }
            .apply { if (durationSec > 0) addQueryParameter("duration", durationSec.toString()) }
            .build()
        client.newCall(request(url)).execute().use { resp ->
            if (!resp.isSuccessful) {
                Log.d(TAG, "get ${resp.code} artist=\"$artist\" track=\"$track\"")
                return null
            }
            val body = resp.body?.string().orEmpty()
            if (body.isBlank()) return null
            // Best-effort third-party JSON parse: malformed LRCLIB body falls back to search/no-lyrics.
            return runCatching { parseResponse(body) }.getOrNull()
        }
    }

    /** GET /api/search — candidates by track + artist. Empty on any failure. */
    private fun fetchSearch(artist: String, track: String): List<Track> {
        val url = "https://$HOST/api/search".toHttpUrl().newBuilder()
            .addQueryParameter("track_name", track)
            .addQueryParameter("artist_name", artist)
            .build()
        client.newCall(request(url)).execute().use { resp ->
            if (!resp.isSuccessful) {
                Log.d(TAG, "search ${resp.code} artist=\"$artist\" track=\"$track\"")
                return emptyList()
            }
            val body = resp.body?.string().orEmpty()
            if (body.isBlank()) return emptyList()
            // Best-effort third-party JSON parse: malformed LRCLIB search response treats track as unfound.
            return runCatching { json.decodeFromString(trackListSerializer, body) }.getOrDefault(emptyList())
        }
    }

    private fun request(url: okhttp3.HttpUrl): Request =
        Request.Builder()
            .url(url)
            .get()
            // A blank app id (a checkout with no .env) simply omits the header.
            .apply { if (APP_ID.isNotBlank()) header("Lrclib-App-Id", APP_ID) }
            .header("Lrclib-Client", CLIENT)
            .build()

    /**
     * Choose the recording that is most likely the one playing:
     * synced + duration within 2 s  >  synced  >  duration match  >  first.
     * Entries without lyrics or an instrumental marker are skipped.
     */
    private fun pick(candidates: List<Track>, targetSec: Long): Track? =
        candidates.filter {
            it.instrumental || !it.syncedLyrics.isNullOrBlank() || !it.plainLyrics.isNullOrBlank()
        }.minByOrNull { rank(it, targetSec) }

    private fun rank(t: Track, targetSec: Long): Int {
        val close = t.duration != null && abs(t.duration - targetSec.toDouble()) <= DURATION_TOLERANCE_S
        val synced = !t.syncedLyrics.isNullOrBlank()
        return when {
            close && synced -> 0
            synced -> 1
            close -> 2
            else -> 3
        }
    }

    internal fun parseResponse(body: String): LyricsResult =
        toResult(json.decodeFromString(Track.serializer(), body))

    private fun toResult(track: Track?): LyricsResult {
        if (track == null) return LyricsResult.NotFound
        if (track.instrumental) return LyricsResult.Instrumental
        val lines = toLines(track)
        return if (lines.isEmpty()) LyricsResult.NotFound else LyricsResult.Lyrics(lines)
    }

    /** LRC text through the SAME parser the Jellyfin path uses; plain text as untimed lines. */
    private fun toLines(t: Track): List<LyricLine> {
        t.syncedLyrics?.takeIf { it.isNotBlank() }?.let { raw ->
            val parsed = LyricsStore.parseLyricsText(raw)
            if (parsed.any { it.isSynced }) return parsed
        }
        t.plainLyrics?.takeIf { it.isNotBlank() }?.let { raw ->
            return LyricsStore.parseLyricsText(raw)
        }
        return emptyList()
    }

    companion object {
        private const val TAG = "AURA_LRCLIB"
        private const val HOST = "lrclib.net"
        private const val CLIENT = "Aura ${BuildConfig.VERSION_NAME} (https://github.com/gahtv/Aura)"
        private const val APP_ID = BuildConfig.LRCLIB_APP_ID

        /** Result selection: a candidate may miss by this much before it is treated as a different recording. */
        private const val DURATION_TOLERANCE_S = 2.0

        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
        }

        private val client = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()

        private val trackListSerializer = ListSerializer(Track.serializer())
    }
}
