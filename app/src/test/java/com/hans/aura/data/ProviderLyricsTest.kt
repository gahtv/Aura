package com.hans.aura.data

import android.content.Context
import com.hans.aura.model.Track as MediaTrack
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class ProviderLyricsTest {
    private val searchPath = "/Audio/song/RemoteSearch/Lyrics"
    private val savePath = "$searchPath/LrcLib:42="
    private val latestLyrics = """{"Lyrics":[{"Start":12340000,"Text":"Saved line"}]}"""
    private val server = MockWebServer()
    private lateinit var client: JellyfinClient
    private lateinit var source: JellyfinSource

    @Before
    fun startServer() {
        server.start()
        client = JellyfinClient(ApplicationProvider.getApplicationContext<Context>())
        client.auth.save(Session(server.url("/").toString(), "user", "test", "token", "device"))
        source = JellyfinSource(client, MediaRepository(client, { client.auth.session }))
    }

    @After
    fun stopServer() {
        Prefs.lyricsWebFallback = false
        MusicSources.reset()
        server.shutdown()
    }

    @Test
    fun `absent lyrics are cached across pane calls and reentry`() = runTest {
        assertAbsenceCached(404)
    }

    @Test
    fun `successful response without lines is cached`() = runTest {
        assertAbsenceCached(200)
    }

    private suspend fun assertAbsenceCached(status: Int) {
        Prefs.lyricsWebFallback = false
        MusicSources.install(source)
        repeat(4) { reply(status) }
        repeat(2) {
            assertEquals(null, source.lyricsTimed("song"))
            assertEquals(emptyList<LyricLine>(), LyricsStore.fetchPreferred(
                client.api, "song"
            ))
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `server and authorization errors are retried`() = runTest {
        for (status in listOf(500, 401, 403)) {
            reply(status)
            reply(200, latestLyrics)
            assertEquals(emptyList<LyricLine>(), source.jellyfinLyrics("song$status"))
            assertEquals("Saved line", source.jellyfinLyrics("song$status").single().text)
        }
        assertEquals(6, server.requestCount)
    }

    @Test
    fun `network errors are not cacheable and injected failures retry`() = runTest {
        val api = object : JellyfinApi by FakeJellyfinApi() {
            override suspend fun getLyrics(itemId: String): LyricsResponse = throw IOException("offline")
        }
        var calls = 0
        val retrying = JellyfinSource(client, MediaRepository(client, { client.auth.session }),
            fetchLyrics = {
                calls++
                LyricsStore.fetchCacheable(api, it)
            })
        repeat(2) { assertEquals(emptyList<LyricLine>(), retrying.jellyfinLyrics("song")) }
        assertEquals(2, calls)
    }

    @Test
    fun `saving lyrics replaces cached absence`() = runTest {
        reply(404)
        assertEquals(emptyList<LyricLine>(), source.jellyfinLyrics("song"))
        reply(200, latestLyrics)
        assertEquals(ProviderLyricsResult.Success(Unit), source.saveProviderLyrics("song", "LrcLib:42="))
        assertEquals("Saved line", source.jellyfinLyrics("song").single().text)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `saving spatial lyrics seeds both stereo and spatial caches without refetch`() = runTest {
        val ttml = """<tt xmlns="http://www.w3.org/ns/ttml" xmlns:itunes="http://music.apple.com/lyric-ttml-internal"><head><metadata><iTunesMetadata><audio lyricOffset="-1.300" role="spatial"/></iTunesMetadata></metadata></head><body><div><p begin="2s" end="4s">Lead</p></div></body></tt>"""
        reply(200, """{"LyricText":"${ttml.replace("\"", "\\\"")}"}""")
        assertEquals(ProviderLyricsResult.Success(Unit), source.saveProviderLyrics("song", "LrcLib:42="))
        assertRequest("POST", savePath)

        val spatial = source.lyricsTimed("song", isSpatial = true)?.single()
        assertEquals(700L, spatial?.startMs)
        assertEquals(2700L, spatial?.endMs)
        val stereo = source.lyricsTimed("song", isSpatial = false)?.single()
        assertEquals(2000L, stereo?.startMs)
        assertEquals(4000L, stereo?.endMs)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `cached web lyrics skip the track metadata fetch`() = runTest {
        Prefs.init(ApplicationProvider.getApplicationContext<Context>())
        Prefs.lyricsWebFallback = true
        var webCache: List<LyricLine>? = null
        var lookups = 0
        val fallback = JellyfinSource(client, MediaRepository(client, { client.auth.session }),
            lookupLyrics = {
                lookups++
                listOf(LyricLine(1234L, "Web line", true)).also { webCache = it }
            },
            cachedWebLyrics = { webCache })
        reply(404)
        reply(200, """{"Id":"song","Name":"Song"}""")
        repeat(3) {
            assertEquals("Web line", fallback.lyricsTimed("song")?.single()?.text)
            assertEquals(true, fallback.cachedWebLyricsFound("song"))
        }
        assertEquals(1, lookups)
        assertEquals(2, server.requestCount)
        assertRequest("GET", "/Audio/song/lyrics")
        assertRequest("GET", "/Items/song?userId=user")
    }

    @Test
    fun `cached absence still allows web fallback`() = runTest {
        Prefs.init(ApplicationProvider.getApplicationContext<Context>())
        Prefs.lyricsWebFallback = true
        var lookups = 0
        val fallback = JellyfinSource(client, MediaRepository(client, { client.auth.session }),
            lookupLyrics = {
                lookups++
                listOf(LyricLine(1234L, "Web line", true))
            })
        reply(404)
        repeat(2) { reply(200, """{"Id":"song","Name":"Song"}""") }
        repeat(2) {
            assertEquals("Web line", fallback.lyricsTimed("song")?.single()?.text)
            assertEquals(true, fallback.cachedWebLyricsFound("song"))
        }
        assertEquals(2, lookups)
        assertRequest("GET", "/Audio/song/lyrics")
        repeat(2) { assertRequest("GET", "/Items/song?userId=user") }
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `search previews candidates without saving and selection replaces cached lyrics`() = runTest {
        reply(200, """{"Lyrics":[{"Text":"Existing line"}]}""")
        reply(200, """
            [
              {"Id":"LrcLib:42=","ProviderName":"LrcLib","Lyrics":$latestLyrics},
              {"Id":"plain","ProviderName":"Other provider","Lyrics":{"Lyrics":[{"Text":"Plain line"}]}}
            ]
        """.trimIndent())

        assertEquals("Existing line", source.jellyfinLyrics("song").single().text)
        assertRequest("GET", "/Audio/song/lyrics")
        assertEquals(
            ProviderLyricsResult.Success(
                listOf(
                    ProviderLyricMatch("LrcLib:42=", "LrcLib", true, listOf("Saved line")),
                    ProviderLyricMatch("plain", "Other provider", false, listOf("Plain line"))
                )
            ),
            source.searchProviderLyrics("song")
        )
        assertRequest("GET", searchPath)
        assertEquals(2, server.requestCount)

        reply(200, latestLyrics)
        assertEquals(ProviderLyricsResult.Success(Unit), source.saveProviderLyrics("song", "LrcLib:42="))
        assertEquals(LyricLine(1234L, "Saved line", true), source.jellyfinLyrics("song").single())
        assertRequest("POST", savePath)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `empty results forbidden accounts and missing endpoints are distinct`() = runTest {
        reply(200, "[]")
        assertEquals(ProviderLyricsResult.Success(emptyList<ProviderLyricMatch>()), source.searchProviderLyrics("song"))
        reply(403)
        assertEquals(ProviderLyricsResult.Forbidden, source.searchProviderLyrics("song"))
        reply(404)
        assertEquals(ProviderLyricsResult.Unavailable, source.searchProviderLyrics("song"))
        reply(500)
        assertEquals(ProviderLyricsResult.Failed, source.searchProviderLyrics("song"))
    }

    @Test
    fun `empty provider search asks LRCLIB only when allowed and saves the pick through upload`() = runTest {
        var searched: MediaTrack? = null
        val fallback = JellyfinSource(client, MediaRepository(client, { client.auth.session }),
            searchWebLyrics = {
                searched = it
                listOf(Lrclib.Candidate(7, "Song", "Hits", 180.0, "[00:01.23]Web line"))
            })
        reply(200, "[]")
        assertEquals(ProviderLyricsResult.Success(emptyList<ProviderLyricMatch>()), fallback.searchProviderLyrics("song"))
        assertNull(searched)
        assertRequest("GET", searchPath)

        reply(200, "[]")
        reply(200, """{"Id":"song","Name":"Song","Type":"Audio"}""")
        assertEquals(
            ProviderLyricsResult.Success(
                listOf(ProviderLyricMatch("lrclib:7", "LRCLIB", true, listOf("Web line"), "Hits", 180_000L, "Song"))
            ),
            fallback.searchProviderLyrics("song", searchWeb = true)
        )
        assertEquals("Song", searched?.name)
        assertRequest("GET", searchPath)
        assertRequest("GET", "/Items/song?userId=user")

        reply(200, """{"Lyrics":[{"Start":12300000,"Text":"Web line"}]}""")
        assertEquals(ProviderLyricsResult.Success(Unit), fallback.saveProviderLyrics("song", "lrclib:7"))
        val upload = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
        assertEquals("POST", upload.method)
        assertEquals("/Audio/song/Lyrics?fileName=lyrics.lrc", upload.path)
        assertEquals("text/plain; charset=utf-8", upload.getHeader("Content-Type"))
        assertEquals("[00:01.23]Web line", upload.body.readUtf8())
        assertEquals(LyricLine(1230L, "Web line", true), fallback.jellyfinLyrics("song").single())
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `web fallback returns failed instead of throwing when item lookup fails`() = runTest {
        var searched: MediaTrack? = null
        val fallback = JellyfinSource(client, MediaRepository(client, { client.auth.session }),
            searchWebLyrics = {
                searched = it
                emptyList()
            })
        reply(200, "[]")
        reply(500)

        assertEquals(
            ProviderLyricsResult.Failed,
            fallback.searchProviderLyrics("song", searchWeb = true)
        )
        assertNull(searched)
        assertRequest("GET", searchPath)
        assertRequest("GET", "/Items/song?userId=user")
    }

    @Test
    fun `save rejection leaves cached lyrics alone`() = runTest {
        reply(200, """{"Lyrics":[{"Text":"Existing line"}]}""")
        reply(403)

        val previous = source.jellyfinLyrics("song")
        assertEquals(ProviderLyricsResult.Forbidden, source.saveProviderLyrics("song", "LrcLib:42="))
        assertEquals(previous, source.jellyfinLyrics("song"))
        assertRequest("GET", "/Audio/song/lyrics")
        assertRequest("POST", savePath)
        assertEquals(2, server.requestCount)
    }

    private fun reply(status: Int, body: String = "{}") {
        server.enqueue(MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body))
    }

    private fun assertRequest(method: String, path: String) {
        val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
        assertEquals(method, request.method)
        assertEquals(path, request.path)
    }
}
