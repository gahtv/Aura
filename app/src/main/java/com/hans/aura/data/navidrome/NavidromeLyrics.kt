package com.hans.aura.data.navidrome

import android.util.Log
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.Lrclib
import com.hans.aura.data.LyricLine
import com.hans.aura.data.LyricsStore
import com.hans.aura.data.Prefs
import com.hans.aura.data.TimedLyricLine
import com.hans.aura.data.toTimedLyricLine
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves lyrics for Navidrome / OpenSubsonic tracks:
 *  1. OpenSubsonic `getLyricsBySongId.view` (structured synced or unsynced).
 *  2. Legacy Subsonic `getLyrics.view` (by artist + title).
 *  3. Optional LRCLIB web fallback when [Prefs.lyricsWebFallback] is enabled.
 */
internal class NavidromeLyrics(
    private val client: NavidromeClient,
    private val lrclib: Lrclib,
    private val resolveItem: suspend (String) -> JellyfinItem?,
    private val lookupWebLyrics: suspend (JellyfinItem) -> List<LyricLine> = { lrclib.lookup(it) },
    private val cachedWebLyrics: (String) -> List<LyricLine>? = { lrclib.cached(it)?.lines }
) {
    private data class CachedServerLyrics(
        val timed: List<TimedLyricLine>?,
        val plain: String?
    )

    private val serverCache = ConcurrentHashMap<String, CachedServerLyrics>()
    private val webLyricsFound = ConcurrentHashMap<String, Boolean>()

    fun cachedWebFound(itemId: String): Boolean? = webLyricsFound[itemId]

    fun clear() {
        serverCache.clear()
        webLyricsFound.clear()
    }

    suspend fun lyrics(itemId: String): String? {
        val server = fetchServer(itemId)
        server.plain?.takeIf { it.isNotBlank() }?.let { return it }
        if (!Prefs.lyricsWebFallback) return null
        val web = lookupWeb(itemId)
        return web.takeIf { it.isNotEmpty() }?.joinToString("\n") { it.text }
    }

    suspend fun lyricsTimed(itemId: String): List<TimedLyricLine>? {
        webLyricsFound.remove(itemId)
        val server = fetchServer(itemId)
        if (!server.timed.isNullOrEmpty()) return server.timed
        if (!server.plain.isNullOrBlank()) {
            val parsed = LyricsStore.parseLyricsText(server.plain)
            val synced = parsed.filter { it.isSynced }.map { it.toTimedLyricLine() }
            if (synced.isNotEmpty()) return synced
            // Server already supplied unsynced lyrics; skip web fallback so lyrics() can show them.
            return null
        }
        if (!Prefs.lyricsWebFallback) return null
        val web = lookupWeb(itemId)
        return web.filter { it.isSynced }.map { it.toTimedLyricLine() }.takeIf { it.isNotEmpty() }
    }

    private suspend fun lookupWeb(itemId: String): List<LyricLine> {
        val cached = cachedWebLyrics(itemId)
        if (cached != null) {
            webLyricsFound[itemId] = cached.isNotEmpty()
            return cached
        }
        val item = resolveItem(itemId) ?: return emptyList()
        return lookupWebLyrics(item).also { webLyricsFound[itemId] = it.isNotEmpty() }
    }

    private suspend fun fetchServer(itemId: String): CachedServerLyrics {
        serverCache[itemId]?.let { return it }
        val resolved = fetchStructured(itemId) ?: fetchLegacy(itemId) ?: CachedServerLyrics(null, null)
        serverCache[itemId] = resolved
        return resolved
    }

    private suspend fun fetchStructured(itemId: String): CachedServerLyrics? {
        val response = try {
            val env = client.api.getLyricsBySongId(itemId)
            if (!env.response.isOk) return null
            env.response
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            // OpenSubsonic getLyricsBySongId is optional; fall back to legacy getLyrics.view.
            Log.w("AURA_LYRICS", "navidrome getLyricsBySongId failed for item=$itemId: ${e.message}")
            return null
        }
        val list = response.lyricsList?.structuredLyrics.orEmpty()
        if (list.isEmpty()) return null
        val synced = list.firstOrNull { it.synced && it.line.isNotEmpty() }
        if (synced != null) {
            val offset = synced.offset ?: 0L
            val timed = synced.line
                .mapNotNull { line ->
                    val start = line.start ?: return@mapNotNull null
                    val text = line.value.trim()
                    if (text.isEmpty()) return@mapNotNull null
                    TimedLyricLine(startMs = (start - offset).coerceAtLeast(0L), text = text)
                }
                .sortedBy { it.startMs }
            if (timed.isNotEmpty()) {
                val plain = timed.joinToString("\n") { it.text }
                return CachedServerLyrics(timed = timed, plain = plain)
            }
        }
        val unsynced = list.firstOrNull { it.line.isNotEmpty() } ?: return null
        val plain = unsynced.line.mapNotNull { it.value.trim().takeIf(String::isNotEmpty) }.joinToString("\n")
        return plain.takeIf { it.isNotBlank() }?.let { CachedServerLyrics(timed = null, plain = it) }
    }

    private suspend fun fetchLegacy(itemId: String): CachedServerLyrics? {
        val item = resolveItem(itemId) ?: return null
        val title = item.name.takeIf { it.isNotBlank() } ?: return null
        val artist = item.artists?.firstOrNull()?.takeIf { it.isNotBlank() } ?: item.albumArtist
        val response = try {
            val env = client.api.getLyrics(artist = artist, title = title)
            if (!env.response.isOk) return null
            env.response
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            // Legacy getLyrics is best-effort; fall through to LRCLIB when available.
            Log.w("AURA_LYRICS", "navidrome getLyrics failed for item=$itemId: ${e.message}")
            return null
        }
        val text = response.lyrics?.value?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return CachedServerLyrics(timed = null, plain = text)
    }
}
