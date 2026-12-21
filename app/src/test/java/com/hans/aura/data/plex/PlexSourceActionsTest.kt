package com.hans.aura.data.plex

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.data.AuthStore
import com.hans.aura.data.JellyfinClient
import com.hans.aura.data.LibraryCache
import com.hans.aura.data.Lrclib
import com.hans.aura.data.MediaRepository
import com.hans.aura.data.PagedLibrary
import com.hans.aura.data.Prefs
import com.hans.aura.data.ServerBackend
import com.hans.aura.di.BackendFactory
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PlexSourceActionsTest {

    private lateinit var context: Context
    private lateinit var auth: AuthStore
    private lateinit var server: MockWebServer
    private lateinit var client: PlexClient
    private lateinit var source: PlexSource
    private val requests = mutableListOf<RecordedRequest>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Prefs.init(context)
        Prefs.hiddenLibraries = emptySet()
        Prefs.knownLibraries = emptyList()
        Prefs.lyricsWebFallback = false
        auth = AuthStore(context)
        auth.clear()
        server = MockWebServer()
        server.start()
        client = PlexClient(auth = auth, deviceId = "device-plex-2")
        source = PlexSource(
            client = client,
            libraryCache = LibraryCache(),
            pagedLibrary = PagedLibrary()
        )
        requests.clear()
    }

    @After
    fun tearDown() {
        source.clearCaches()
        auth.clear()
        server.shutdown()
    }

    @Test
    fun favoritesPlaylistsCrudMixesLyricsAndScrobble() = runTest {
        server.dispatcher = actionsDispatcher()
        val baseUrl = server.url("").toString().trimEnd('/')
        client.signIn(baseUrl, "tok-actions")

        // Favorites
        assertEquals(true, source.setFavorite("300", true))
        val likeReq = requests.last()
        assertEquals("PUT", likeReq.method)
        assertTrue(likeReq.path!!.contains("/:/rate"))
        assertTrue(likeReq.path!!.contains("key=300"))
        assertTrue(likeReq.path!!.contains("rating=10"))

        assertEquals(false, source.setFavorite("300", false))
        assertTrue(requests.last().path!!.contains("rating=-1"))

        assertNull(source.setFavorite("404-item", true))

        // Playlists CRUD
        val created = source.createPlaylist("u1", "Road Trip", listOf("300", "301"))
        assertEquals("700", created.id)
        assertEquals("Road Trip", created.name)
        val createReq = requests.last()
        assertEquals("POST", createReq.method)
        assertTrue(createReq.path!!.contains("type=audio"))
        assertTrue(createReq.path!!.contains("smart=0"))
        assertTrue(createReq.path!!.contains("machine-xyz"))
        assertTrue(createReq.path!!.contains("300%2C301") || createReq.path!!.contains("300,301"))

        val plItems = source.playlistItems("700")
        assertEquals(3, plItems.size)
        assertEquals("11", plItems[0].playlistItemId)

        source.addToPlaylist("700", listOf("302"))
        val addReq = requests.last()
        assertEquals("PUT", addReq.method)
        assertTrue(addReq.path!!.startsWith("/playlists/700/items"))

        // Remove second occurrence of track 300 (playlistItemID = 13).
        source.removeFromPlaylist("700", "300", occurrence = 1)
        val removeReq = requests.last()
        assertEquals("DELETE", removeReq.method)
        assertEquals("/playlists/700/items/13", removeReq.path)

        // Move item 301 (playlistItemID = 12) to top (index 0 -> no `after` param).
        source.movePlaylistItem("700", "301", visibleIndex = 0)
        val moveTopReq = requests.last()
        assertEquals("PUT", moveTopReq.method)
        assertEquals("/playlists/700/items/12/move", moveTopReq.path)

        // Move item 300 (playlistItemID = 11) to index 1 -> after=12.
        source.movePlaylistItem("700", "300", visibleIndex = 1)
        assertEquals("/playlists/700/items/11/move?after=12", requests.last().path)

        // Instant mixes: station hit + genre mix + fallback
        val mix = source.instantMix("300", "u1", limit = 10)
        assertEquals(1, mix.size)
        assertEquals("300", mix.first().id)

        val genreMix = source.genreInstantMix("Jazz", "u1", limit = 5)
        assertEquals(1, genreMix.size)
        assertTrue(requests.last().path!!.contains("sort=random"))

        // Sidecar LRC lyrics
        val rawLyrics = source.lyrics("300")
        assertNotNull(rawLyrics)
        assertTrue(rawLyrics!!.contains("[00:12.00]Hello Plex"))
        val timed = source.lyricsTimed("300", isSpatial = false)
        assertNotNull(timed)
        assertEquals(1, timed!!.size)
        assertEquals("Hello Plex", timed.first().text)

        // Scrobble + recently played
        assertTrue(source.scrobbleNow("300"))
        val scrobbleReq = requests.last()
        assertEquals("GET", scrobbleReq.method)
        assertTrue(scrobbleReq.path!!.startsWith("/:/scrobble"))
        assertTrue(scrobbleReq.path!!.contains("key=300"))

        val recent = source.recentlyPlayed(10)
        assertEquals(1, recent.size)
        assertTrue(requests.last().path!!.contains("sort=lastViewedAt"))

        // Clear caches wipes cached part keys
        source.clearCaches()
        assertFalse(source.streamUri("300").contains("/library/parts/"))
    }

    @Test
    fun backendFactorySupportsAndCreatesPlexBackend() = runTest {
        server.dispatcher = actionsDispatcher()
        val baseUrl = server.url("").toString().trimEnd('/')

        assertTrue(BackendFactory.isSupported(ServerBackend.PLEX))
        assertTrue(ServerBackend.PLEX in BackendFactory.availableBackends())

        val jellyfin = JellyfinClient(context)
        val session = BackendFactory.signIn(
            backend = ServerBackend.PLEX,
            jellyfin = jellyfin,
            serverUrl = baseUrl,
            username = "",
            password = "",
            token = "factory-token"
        )
        assertEquals(ServerBackend.PLEX.id, session.backend)
        assertEquals("factory-token", session.accessToken)

        val media = MediaRepository(jellyfin)
        val created = BackendFactory.create(
            backend = ServerBackend.PLEX,
            context = context,
            jellyfin = jellyfin,
            media = media,
            lrclib = Lrclib()
        )
        assertTrue(created is PlexSource)
        assertEquals(ServerBackend.PLEX.id, created.id)
        assertFalse(created.supportsLocalIndex)
        assertFalse(created.usesRepositoryBrowse)
    }

    @Test
    fun lyricsRejectsCrossHostStreamUrlAndDoesNotLeakToken() = runTest {
        assertNull(safeRelativePlexPath("https://evil.example/lyrics.lrc", "http://plex.local:32400"))
        assertNull(safeRelativePlexPath("//evil.example/lyrics.lrc", "http://plex.local:32400"))
        assertNull(safeRelativePlexPath("/\\evil.example/lyrics.lrc", "http://plex.local:32400"))
        assertEquals("/library/streams/888", safeRelativePlexPath("/library/streams/888", "http://plex.local:32400"))

        val evilServer = MockWebServer()
        evilServer.start()
        try {
            evilServer.enqueue(MockResponse().setResponseCode(200).setBody("[00:01.00]Leaked"))
            server.dispatcher = actionsDispatcher()
            val baseUrl = server.url("").toString().trimEnd('/')
            client.signIn(baseUrl, "secret-token-never-leak")

            // Direct cross-host call through PlexApi must not receive X-Plex-Token.
            client.api.fetchStreamText(evilServer.url("/lyrics.lrc").toString())
            val evilReq = evilServer.takeRequest()
            assertNull(evilReq.getHeader("X-Plex-Token"))
        } finally {
            evilServer.shutdown()
        }
    }

    @Test
    fun browseWithPlaylistParentIdLoadsPlaylistItems() = runTest {
        server.dispatcher = actionsDispatcher()
        val baseUrl = server.url("").toString().trimEnd('/')
        client.signIn(baseUrl, "tok-pl-browse")

        // Uncached playlist parentId (e.g. Play Next / Add to Queue shortcut) falls back to /playlists/{id}/items.
        val uncached = source.browse(
            com.hans.aura.data.LibraryFilter.ItemsQuery(parentId = "700", includeItemTypes = "Audio"),
            cachePrefix = null
        )
        assertEquals(listOf("300", "301", "300"), uncached.items.map { it.id })

        // Cached playlist parentId (after browsing playlists) goes straight to /playlists/{id}/items.
        source.browse(
            com.hans.aura.data.LibraryFilter.ItemsQuery(includeItemTypes = "Playlist"),
            cachePrefix = null
        )
        requests.clear()
        val cached = source.browse(
            com.hans.aura.data.LibraryFilter.ItemsQuery(parentId = "700", includeItemTypes = "Audio"),
            cachePrefix = null
        )
        assertEquals(listOf("300", "301", "300"), cached.items.map { it.id })
        assertTrue(requests.none { it.path?.startsWith("/library/metadata/700/children") == true })
        assertTrue(requests.any { it.path == "/playlists/700/items" })
    }

    private fun actionsDispatcher(): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            requests += request
            val path = request.path.orEmpty()
            return when {
                path == "/" -> json(
                    """{"MediaContainer":{"machineIdentifier":"machine-xyz","friendlyName":"Plex Box","myPlexUsername":"tester"}}"""
                )
                path == "/library/sections" -> json(
                    """{"MediaContainer":{"Directory":[{"key":"7","title":"Music","type":"artist"}]}}"""
                )
                path.startsWith("/library/sections/7/genre") -> json(
                    """{"MediaContainer":{"Directory":[{"key":"55","title":"Jazz"}]}}"""
                )
                path.startsWith("/library/sections/7/all") -> json(
                    """{"MediaContainer":{"totalSize":1,"Metadata":[${trackWithLyricsJson()}]}}"""
                )
                path.startsWith("/:/rate") && path.contains("key=404-item") -> MockResponse().setResponseCode(404)
                path.startsWith("/:/rate") -> MockResponse().setResponseCode(200)
                path.startsWith("/:/scrobble") -> MockResponse().setResponseCode(200)
                request.method == "POST" && path.startsWith("/playlists") -> json(
                    """{"MediaContainer":{"Metadata":[{"ratingKey":"700","type":"playlist","title":"Road Trip","leafCount":2}]}}"""
                )
                request.method == "GET" && path.startsWith("/playlists?") -> json(
                    """{"MediaContainer":{"totalSize":1,"Metadata":[{"ratingKey":"700","type":"playlist","title":"Road Trip","leafCount":3}]}}"""
                )
                request.method == "GET" && path == "/playlists/700/items" -> json(
                    """{"MediaContainer":{"Metadata":[
                        {"ratingKey":"300","playlistItemID":11,"type":"track","title":"First"},
                        {"ratingKey":"301","playlistItemID":12,"type":"track","title":"Second"},
                        {"ratingKey":"300","playlistItemID":13,"type":"track","title":"First Dup"}
                    ]}}"""
                )
                request.method == "PUT" && path.startsWith("/playlists/700/items") -> MockResponse().setResponseCode(200)
                request.method == "DELETE" && path.startsWith("/playlists/700/items/") -> MockResponse().setResponseCode(200)
                path == "/library/metadata/300/station" -> json(
                    """{"MediaContainer":{"Metadata":[${trackWithLyricsJson()}]}}"""
                )
                path == "/library/metadata/300" -> json(
                    """{"MediaContainer":{"Metadata":[${trackWithLyricsJson()}]}}"""
                )
                path == "/library/streams/888" -> MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/plain")
                    .setBody("[00:12.00]Hello Plex\n")
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    private fun trackWithLyricsJson(): String =
        """{"ratingKey":"300","type":"track","title":"Track One","parentRatingKey":"200","parentTitle":"Album One","grandparentRatingKey":"100","grandparentTitle":"Artist One","duration":200000,"lastViewedAt":1700000500,"Media":[{"id":50,"container":"flac","Part":[{"id":9001,"key":"/library/parts/9001/1700000/file.flac","container":"flac","Stream":[{"id":1,"streamType":2,"codec":"flac"},{"id":888,"streamType":4,"codec":"lrc","key":"/library/streams/888"}]}]}]}"""

    private fun json(body: String): MockResponse =
        MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json").setBody(body)
}
