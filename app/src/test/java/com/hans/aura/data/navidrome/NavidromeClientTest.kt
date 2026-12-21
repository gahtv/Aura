package com.hans.aura.data.navidrome

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.data.AuthStore
import com.hans.aura.data.JellyfinClient
import com.hans.aura.data.Lrclib
import com.hans.aura.data.MediaRepository
import com.hans.aura.data.MusicSources
import com.hans.aura.data.PlaylistWrites
import com.hans.aura.data.Prefs
import com.hans.aura.data.ServerBackend
import com.hans.aura.di.BackendFactory
import com.hans.aura.di.SessionScope
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NavidromeClientTest {

    private lateinit var context: Context
    private lateinit var server: MockWebServer
    private lateinit var auth: AuthStore
    private lateinit var client: NavidromeClient

    @Before
    fun setUp() {
        MusicSources.reset()
        context = ApplicationProvider.getApplicationContext()
        Prefs.init(context)
        auth = AuthStore(context).apply { clear() }
        server = MockWebServer().apply { start() }
        client = NavidromeClient(auth, deviceId = "dev-nav-1")
    }

    @After
    fun tearDown() {
        server.shutdown()
        MusicSources.reset()
    }

    @Test
    fun `signIn verifies ping with salted md5 token and saves navidrome session`() = runBlocking {
        server.enqueue(jsonResponse("""{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true}}"""))
        val baseUrl = server.url("").toString().trimEnd('/')

        val session = client.signIn(baseUrl, "alice", "s3cr3t")

        val req = server.takeRequest()
        val url = req.requestUrl!!
        assertEquals("/rest/ping.view", url.encodedPath)
        assertEquals("alice", url.queryParameter("u"))
        assertEquals("1.16.1", url.queryParameter("v"))
        assertEquals("Aura", url.queryParameter("c"))
        assertEquals("json", url.queryParameter("f"))
        val salt = url.queryParameter("s")!!
        val token = url.queryParameter("t")!!
        assertEquals(NavidromeClient.md5Hex("s3cr3t$salt"), token)

        assertEquals(ServerBackend.NAVIDROME.id, session.backend)
        assertEquals("alice", session.userName)
        assertEquals("alice", session.userId)
        assertFalse("plaintext password must not be stored", session.accessToken.contains("s3cr3t"))
        assertEquals(session, auth.session)
    }

    @Test
    fun `signIn maps subsonic auth failure code 40 to 401 error`() = runBlocking {
        server.enqueue(
            jsonResponse(
                """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":40,"message":"Wrong username or password"}}}"""
            )
        )
        val baseUrl = server.url("").toString().trimEnd('/')

        val error = runCatching { client.signIn(baseUrl, "alice", "wrong") }.exceptionOrNull()
        assertNotNull(error)
        assertTrue("expected 401 in message: ${error?.message}", error?.message?.contains("401") == true)
    }

    @Test
    fun `streamUrl and coverArtUrl build direct-play and artwork urls with live auth params`() = runBlocking {
        server.enqueue(jsonResponse("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""))
        val baseUrl = server.url("").toString().trimEnd('/')
        client.signIn(baseUrl, "alice", "pw")

        val stream = client.streamUrl("song-42")
        assertTrue(stream.contains("/rest/stream.view?"))
        assertTrue(stream.contains("id=song-42"))
        assertTrue(stream.contains("raw=true"))
        assertTrue(stream.contains("format=raw"))
        assertTrue(stream.contains("u=alice"))
        assertTrue(stream.contains("v=1.16.1"))
        assertTrue(stream.contains("c=Aura"))

        val art = client.coverArtUrl("al-9", maxWidth = 600)!!
        assertTrue(art.contains("/rest/getCoverArt.view?"))
        assertTrue(art.contains("id=al-9"))
        assertTrue(art.contains("size=600"))
        assertTrue(art.contains("u=alice"))
    }

    @Test
    fun `BackendFactory exposes navidrome and creates NavidromeSource`() = runBlocking {
        assertTrue(ServerBackend.NAVIDROME in BackendFactory.availableBackends())
        assertTrue(BackendFactory.isSupported(ServerBackend.NAVIDROME))

        val jellyfin = JellyfinClient(context)
        jellyfin.auth.clear()
        server.enqueue(jsonResponse("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""))
        val baseUrl = server.url("").toString().trimEnd('/')

        val session = BackendFactory.signIn(
            backend = ServerBackend.NAVIDROME,
            jellyfin = jellyfin,
            serverUrl = baseUrl,
            username = "bob",
            password = "pw"
        )
        assertEquals(ServerBackend.NAVIDROME.id, session.backend)

        val scope = SessionScope()
        val media = MediaRepository(jellyfin, { jellyfin.auth.session }, PlaylistWrites(), null, scope)
        val source = BackendFactory.create(ServerBackend.NAVIDROME, context, jellyfin, media, Lrclib())
        assertTrue(source is NavidromeSource)
        assertEquals(ServerBackend.NAVIDROME.id, source.id)
        assertTrue(source.ownsSessionData)
        assertTrue(source.servesArtwork)
        assertTrue(source.supportsFavorites)
        assertTrue(source.supportsInstantMix)
        assertFalse(source.reportsPlayState)
        assertTrue(source.hasPlayHistory)
        assertFalse(source.supportsLocalIndex)
        assertFalse(source.usesRepositoryBrowse)
    }

    private fun jsonResponse(body: String) = MockResponse()
        .setResponseCode(200)
        .addHeader("Content-Type", "application/json")
        .setBody(body)
}
