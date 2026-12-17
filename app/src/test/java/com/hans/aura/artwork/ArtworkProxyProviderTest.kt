package com.hans.aura.artwork

import android.app.SearchManager
import android.content.Context
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.data.AuthStore
import com.hans.aura.data.JellyfinClient
import com.hans.aura.data.MediaRepository
import com.hans.aura.data.MusicSources
import com.hans.aura.data.PlaylistWrites
import com.hans.aura.data.Prefs
import com.hans.aura.data.ServerBackend
import com.hans.aura.data.Session
import com.hans.aura.data.navidrome.NavidromeClient
import com.hans.aura.data.navidrome.NavidromeSource
import com.hans.aura.di.SessionScope
import com.hans.aura.model.Album
import com.hans.aura.model.Artwork
import com.hans.aura.search.AuraSearchProvider
import com.hans.aura.tvchannel.HomeChannelPublisher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import java.io.FileNotFoundException

@RunWith(RobolectricTestRunner::class)
class ArtworkProxyProviderTest {

    private lateinit var context: Context
    private lateinit var server: MockWebServer
    private lateinit var auth: AuthStore
    private lateinit var source: NavidromeSource
    private lateinit var provider: ArtworkProxyProvider

    @Before
    fun setUp() {
        MusicSources.reset()
        context = ApplicationProvider.getApplicationContext()
        Prefs.init(context)
        server = MockWebServer().apply { start() }
        val baseUrl = server.url("").toString().trimEnd('/')
        auth = AuthStore(context).apply {
            clear()
            save(
                Session(
                    serverUrl = baseUrl,
                    userId = "alice",
                    userName = "alice",
                    accessToken = NavidromeClient.encodeCredentials("secret_md5_token", "secret_salt"),
                    deviceId = "dev-1",
                    backend = ServerBackend.NAVIDROME.id
                )
            )
        }
        val client = NavidromeClient(auth, deviceId = "dev-1")
        val jellyfin = JellyfinClient(context)
        val media = MediaRepository(jellyfin, { auth.session }, PlaylistWrites(), null, SessionScope())
        source = NavidromeSource(client = client, media = media)
        MusicSources.install(source)

        val info = ProviderInfo().apply { authority = ArtworkProxyProvider.AUTHORITY }
        provider = Robolectric.buildContentProvider(ArtworkProxyProvider::class.java)
            .create(info)
            .get()
    }

    @After
    fun tearDown() {
        server.shutdown()
        MusicSources.reset()
    }

    @Test
    fun `launcher search and home channel emit proxy URI without Subsonic credentials`() {
        val album = Album(
            id = "al-42",
            name = "Kind of Blue",
            albumArtist = "Miles Davis",
            artwork = Artwork(itemId = "al-42", tag = "cov-42")
        )
        val baseUrl = auth.session!!.serverUrl

        val cursor = AuraSearchProvider.buildCursor(context.resources, listOf(album), baseUrl)
        assertTrue(cursor.moveToFirst())
        val searchArt = cursor.getString(cursor.getColumnIndexOrThrow(SearchManager.SUGGEST_COLUMN_RESULT_CARD_IMAGE))
        assertNotNull(searchArt)
        assertTrue(searchArt.startsWith("content://com.hans.aura.artwork/cover/al-42"))
        assertFalse(searchArt.contains("secret_md5_token"))
        assertFalse(searchArt.contains("secret_salt"))
        assertFalse(searchArt.contains("alice"))
        assertFalse(searchArt.contains(baseUrl))
        cursor.close()

        val values = HomeChannelPublisher.buildProgramValues(channelId = 7L, item = album, serverUrl = baseUrl, weight = 10)
        val posterUri = values.getAsString("poster_art_uri")
        assertNotNull(posterUri)
        assertTrue(posterUri.startsWith("content://com.hans.aura.artwork/cover/al-42"))
        assertFalse(posterUri.contains("secret_md5_token"))
        assertFalse(posterUri.contains("secret_salt"))
        assertFalse(posterUri.contains("alice"))
        assertFalse(posterUri.contains(baseUrl))
    }

    @Test
    fun `launcherArtworkUrl preserves Jellyfin image URL when source does not serve artwork`() {
        MusicSources.reset()
        val url = ArtworkProxyProvider.launcherArtworkUrl(
            serverUrl = "http://jellyfin.local:8096",
            itemId = "jf-1",
            tag = "tag-9",
            maxWidth = 480
        )
        assertEquals("http://jellyfin.local:8096/Items/jf-1/Images/Primary?maxWidth=480&tag=tag-9", url)
    }

    @Test
    fun `openFile streams authenticated Navidrome cover art and cleans up temp file`() {
        val fakePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01, 0x02)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "image/png")
                .setBody(Buffer().write(fakePng))
        )

        val uri = ArtworkProxyProvider.proxyUri(itemId = "al-42", tag = "cov-42", maxWidth = 300)
        assertEquals("image/*", provider.getType(uri))

        val pfd = provider.openFile(uri, "r")
        val bytes = ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
        assertArrayEquals(fakePng, bytes)

        // Upstream request carried Subsonic auth internally.
        val req = server.takeRequest().requestUrl!!
        assertEquals("/rest/getCoverArt.view", req.encodedPath)
        assertEquals("cov-42", req.queryParameter("id"))
        assertEquals("300", req.queryParameter("size"))
        assertEquals("alice", req.queryParameter("u"))
        assertEquals("secret_md5_token", req.queryParameter("t"))
        assertEquals("secret_salt", req.queryParameter("s"))

        // Temp file was unlinked immediately.
        val leftover = context.cacheDir.listFiles { f -> f.name.startsWith("aura_art_") }.orEmpty()
        assertTrue(leftover.isEmpty())
    }

    @Test(expected = SecurityException::class)
    fun `openFile rejects write mode`() {
        val uri = ArtworkProxyProvider.proxyUri(itemId = "al-42", tag = "cov-42", maxWidth = 300)
        provider.openFile(uri, "w")
    }

    @Test(expected = FileNotFoundException::class)
    fun `openFile rejects invalid path`() {
        provider.openFile(Uri.parse("content://com.hans.aura.artwork/other/al-42"), "r")
    }

    @Test(expected = FileNotFoundException::class)
    fun `openFile fails when upstream returns HTTP 404`() {
        server.enqueue(MockResponse().setResponseCode(404))
        val uri = ArtworkProxyProvider.proxyUri(itemId = "missing", tag = null, maxWidth = 300)
        provider.openFile(uri, "r")
    }

    @Test(expected = FileNotFoundException::class)
    fun `openFile fails when no artwork-serving source is active`() {
        MusicSources.reset()
        val uri = ArtworkProxyProvider.proxyUri(itemId = "al-42", tag = "cov-42", maxWidth = 300)
        provider.openFile(uri, "r")
    }

    @Test
    fun `getType returns null for invalid URI`() {
        assertNull(provider.getType(Uri.parse("content://com.hans.aura.artwork/bad")))
    }
}
