package com.hans.aura.data

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LrclibTest {
    private val lrclib = Lrclib()

    @Test
    fun `instrumental response is distinct from missing lyrics`() {
        val result = lrclib.parseResponse(
            """{"id":42,"instrumental":true,"plainLyrics":null,"syncedLyrics":null}"""
        )
        assertEquals(LyricsResult.Instrumental, result)
    }

    @Test
    fun `synced and plain responses retain their lines`() {
        val synced = lrclib.parseResponse("""{"syncedLyrics":"[00:01]Hello"}""")
        assertEquals(listOf(LyricLine(1000, "Hello", isSynced = true)), synced.lines)
        val plain = lrclib.parseResponse("""{"plainLyrics":"Hello"}""")
        assertEquals("Hello", plain.lines.single().text)
        assertTrue(plain.lines.none { it.isSynced })
    }

    @Test
    fun `empty response is not instrumental`() {
        assertEquals(LyricsResult.NotFound, lrclib.parseResponse(
            """{"instrumental":false,"plainLyrics":null,"syncedLyrics":null}"""
        ))
    }

    @Test
    fun `instrumental result is cached and line-only consumers do not re-fetch`() = runTest {
        val item = JellyfinItem(id = "instrumental-cache", name = "", type = "Audio").toDomainItem() as com.hans.aura.model.Track
        val result = lrclib.cachedLookup(item) {
            lrclib.parseResponse("""{"instrumental":true,"plainLyrics":null,"syncedLyrics":null}""")
        }
        assertEquals(LyricsResult.Instrumental, result)
        assertEquals(result, lrclib.cached(item.id))
        assertEquals(result, lrclib.cachedLookup(item) { error("must not re-fetch") })
        assertEquals(result, lrclib.lookupResult(item))
        assertTrue(lrclib.lookup(item).isEmpty())
    }

    @Test
    fun `malformed response is not cached and can recover`() = runTest {
        val item = JellyfinItem(id = "instrumental-retry", name = "", type = "Audio").toDomainItem() as com.hans.aura.model.Track
        assertEquals(LyricsResult.NotFound, lrclib.cachedLookup(item) {
            lrclib.parseResponse("not json")
        })
        assertEquals(null, lrclib.cached(item.id))
        assertEquals(LyricsResult.Instrumental, lrclib.cachedLookup(item) {
            lrclib.parseResponse("""{"instrumental":true}""")
        })
    }

    @Test
    fun `find lyrics candidates rank the playing recording first and drop unusable copies`() {
        val candidates = lrclib.parseCandidates(
            """
            [
              {"id":1,"trackName":"Song (Live)","albumName":"Live","duration":300,"plainLyrics":"Plain line"},
              {"id":2,"trackName":"Song","albumName":"Hits","duration":180,"syncedLyrics":"[00:01.00]Close"},
              {"id":3,"instrumental":true},
              {"id":4,"albumName":"Copy","duration":180,"syncedLyrics":"[00:01.00]Close"},
              {"id":5,"albumName":"Remaster","duration":240,"syncedLyrics":"[00:02.00]Far"},
              {"id":6,"albumName":"Empty","duration":180}
            ]
            """.trimIndent(),
            targetSec = 180
        )
        assertEquals(
            listOf(
                Lrclib.Candidate(2, "Song", "Hits", 180.0, "[00:01.00]Close"),
                Lrclib.Candidate(5, null, "Remaster", 240.0, "[00:02.00]Far"),
                Lrclib.Candidate(1, "Song (Live)", "Live", 300.0, "Plain line")
            ),
            candidates
        )
    }
}
