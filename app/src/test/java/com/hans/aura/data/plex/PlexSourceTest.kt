package com.hans.aura.data.plex

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.data.AuthStore
import com.hans.aura.data.LibraryCache
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.PagedLibrary
import com.hans.aura.data.Prefs
import com.hans.aura.data.ServerBackend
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
class PlexSourceTest {

    private lateinit var context: Context
    private lateinit var auth: AuthStore
    private lateinit var server: MockWebServer
    private lateinit var client: PlexClient
    private lateinit var source: PlexSource

    private val recordedRequests = mutableListOf<RecordedRequest>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Prefs.init(context)
        Prefs.hiddenLibraries = emptySet()
        Prefs.knownLibraries = emptyList()
        auth = AuthStore(context)
        auth.clear()
        server = MockWebServer()
        server.start()
        client = PlexClient(auth = auth, deviceId = "device-plex-1")
        source = PlexSource(
            client = client,
            libraryCache = LibraryCache(),
            pagedLibrary = PagedLibrary()
        )
        recordedRequests.clear()
    }

    @After
    fun tearDown() {
        source.clearCaches()
        auth.clear()
        server.shutdown()
    }

    @Test
    fun signInVerifiesTokenHeadersAndDiscoversMusicSections() = runTest {
        server.dispatcher = plexDispatcher()
        val baseUrl = server.url("").toString().trimEnd('/')

        val session = client.signIn(baseUrl, "secret-plex-token")

        assertEquals(baseUrl, session.serverUrl)
        assertEquals("machine-abc:hans", session.userId)
        assertEquals("hans", session.userName)
        assertEquals("secret-plex-token", session.accessToken)
        assertEquals(ServerBackend.PLEX.id, session.backend)

        val firstReq = recordedRequests.first()
        assertEquals("application/json", firstReq.getHeader("Accept"))
        assertEquals("secret-plex-token", firstReq.getHeader("X-Plex-Token"))
        assertEquals("device-plex-1", firstReq.getHeader("X-Plex-Client-Identifier"))
        assertEquals("Aura", firstReq.getHeader("X-Plex-Product"))
        assertEquals("Android TV", firstReq.getHeader("X-Plex-Platform"))
        assertNotNull(firstReq.getHeader("X-Plex-Version"))

        val libs = source.refreshLibraryList()
        assertEquals(1, libs.size)
        assertEquals("7", libs.first().id)
        assertEquals("Music", libs.first().name)
        assertEquals(libs, source.knownLibraries())

        val snapshot = source.sessionSnapshot()
        assertNotNull(snapshot)
        assertEquals(ServerBackend.PLEX.id, snapshot?.backend)
        assertEquals("secret-plex-token", snapshot?.accessToken)
        assertTrue(source.ownsSessionData)
        assertTrue(source.servesArtwork)
        assertTrue(source.supportsFavorites)
        assertTrue(source.supportsInstantMix)
        assertFalse(source.reportsPlayState)
        assertTrue(source.hasPlayHistory)
        assertFalse(source.supportsLocalIndex)
        assertFalse(source.usesRepositoryBrowse)
    }

    @Test
    fun browseAlbumsArtistsTracksSearchGenresLikedAndPaging() = runTest {
        server.dispatcher = plexDispatcher()
        val baseUrl = server.url("").toString().trimEnd('/')
        client.signIn(baseUrl, "tok-1")

        val albums = source.browse(
            LibraryFilter.ItemsQuery(
                includeItemTypes = "MusicAlbum",
                sortBy = "DateCreated",
                sortOrder = "Descending",
                startIndex = 10,
                limit = 20
            )
        )
        assertEquals(1, albums.items.size)
        assertEquals(42, albums.totalRecordCount)
        assertEquals("Album One", albums.items.first().name)
        val albumReq = recordedRequests.last().path.orEmpty()
        assertTrue(albumReq.contains("/library/sections/7/all"))
        assertTrue(albumReq.contains("type=9"))
        assertTrue(albumReq.contains("sort=addedAt%3Adesc") || albumReq.contains("sort=addedAt:desc"))
        assertTrue(albumReq.contains("X-Plex-Container-Start=10"))
        assertTrue(albumReq.contains("X-Plex-Container-Size=20"))

        val artists = source.artists(sortBy = "SortName", sortOrder = "Ascending", limit = 15, startIndex = 0)
        assertEquals(1, artists.items.size)
        assertEquals("Artist One", artists.items.first().name)
        assertTrue(recordedRequests.last().path.orEmpty().contains("type=8"))

        val albumTracks = source.browse(LibraryFilter.ItemsQuery(parentId = "200", includeItemTypes = "Audio"))
        assertEquals(1, albumTracks.items.size)
        assertEquals("Track One", albumTracks.items.first().name)
        assertEquals(240_000L, albumTracks.items.first().durationMs)
        assertTrue(albumTracks.items.first().userData?.isFavorite == true)

        val artistAlbums = source.artistAlbums("100")
        assertEquals(1, artistAlbums.size)
        assertEquals("Album One", artistAlbums.first().name)

        val topTracks = source.artistTopTracks("100", limit = 5)
        assertEquals(1, topTracks.size)
        assertTrue(recordedRequests.last().path.orEmpty().contains("artist.id=100"))
        assertTrue(recordedRequests.last().path.orEmpty().contains("viewCount"))

        val similar = source.similarArtists("100")
        assertTrue(similar.isEmpty())

        val search = source.search("One", limit = 10)
        assertEquals(2, search.items.size)
        assertTrue(recordedRequests.last().path.orEmpty().contains("/hubs/search"))

        val genres = source.genres()
        assertEquals(listOf("Electronic", "Jazz"), genres.map { it.name })

        val liked = source.browseLiked(sortBy = "SortName", sortOrder = "Ascending", startIndex = 0, limit = 30)
        assertEquals(1, liked.items.size)
        val likedReq = recordedRequests.last()
        assertEquals("8", likedReq.requestUrl?.queryParameter("userRating>>"))

        val page = source.libraryPage(
            key = "lib_albums:u1:SortName:asc",
            kind = "Albums",
            sortBy = "SortName",
            desc = false,
            likedOnly = false,
            atmos = false,
            letter = null,
            startIndex = 0,
            limit = 20,
            replace = true
        )
        assertEquals(1, page.items.size)
        assertNotNull(source.cachedPage("lib_albums:u1:SortName:asc"))
    }

    @Test
    fun streamTargetResolvesPartKeyAndDynamicHeadersAndArtworkUrl() = runTest {
        server.dispatcher = plexDispatcher()
        val baseUrl = server.url("").toString().trimEnd('/')
        client.signIn(baseUrl, "tok-first")

        val target = source.streamTarget("300")
        assertEquals("$baseUrl/library/parts/9001/1700000/file.flac", target.url)
        assertEquals("tok-first", target.headers["X-Plex-Token"])
        assertEquals("device-plex-1", target.headers["X-Plex-Client-Identifier"])
        assertEquals("Aura", target.headers["X-Plex-Product"])
        assertEquals("Android TV", target.headers["X-Plex-Platform"])

        // Cached part key is used synchronously by streamUri().
        assertEquals("$baseUrl/library/parts/9001/1700000/file.flac", source.streamUri("300"))

        // Re-signing in with a new token updates streamHeaders() live on the next call.
        client.signIn(baseUrl, "tok-second")
        assertEquals("tok-second", source.streamHeaders()["X-Plex-Token"])

        val art = source.artworkUrl("200", "/library/metadata/200/thumb/1700", maxWidth = 600)
        assertNotNull(art)
        assertTrue(art!!.startsWith("$baseUrl/photo/:/transcode?width=600&height=600&minSize=1&upscale=1"))
        assertTrue(art.contains("url=%2Flibrary%2Fmetadata%2F200%2Fthumb%2F1700"))
        assertTrue(art.contains("X-Plex-Token=tok-second"))

        auth.clearSession()
        assertNull(source.artworkUrl("200", "/library/metadata/200/thumb/1700", 600))
    }

    @Test
    fun cachedItemsHydratePartKeysAfterRestart() = runTest {
        server.dispatcher = plexDispatcher()
        val baseUrl = server.url("").toString().trimEnd('/')
        client.signIn(baseUrl, "tok-restart")

        val sharedCache = LibraryCache()
        val firstSource = PlexSource(client = client, libraryCache = sharedCache, pagedLibrary = PagedLibrary())
        firstSource.browse(LibraryFilter.ItemsQuery(parentId = "200", includeItemTypes = "Audio"), cachePrefix = "col:200")

        // Simulate a fresh PlexSource after app restart with empty in-memory partKeys but populated LibraryCache.
        val restartedSource = PlexSource(client = client, libraryCache = sharedCache, pagedLibrary = PagedLibrary())
        val cached = restartedSource.cached("col:200")
        assertNotNull(cached)
        assertEquals("$baseUrl/library/parts/9001/1700000/file.flac", restartedSource.streamUri("300"))
    }

    @Test
    fun secondPlexAccountOnSameServerPreservesFirstSavedProfile() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val tok = request.getHeader("X-Plex-Token")
                return when (request.path) {
                    "/" -> jsonResponse(
                        if (tok == "tok-user-a") {
                            """{"MediaContainer":{"machineIdentifier":"machine-abc","friendlyName":"Home Plex","myPlexUsername":"alice"}}"""
                        } else {
                            """{"MediaContainer":{"machineIdentifier":"machine-abc","friendlyName":"Home Plex","myPlexUsername":"bob"}}"""
                        }
                    )
                    "/library/sections" -> jsonResponse(
                        """{"MediaContainer":{"Directory":[{"key":"7","title":"Music","type":"artist"}]}}"""
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val baseUrl = server.url("").toString().trimEnd('/')
        client.signIn(baseUrl, "tok-user-a")
        client.signIn(baseUrl, "tok-user-b")

        val profiles = auth.profilesForServer(baseUrl, ServerBackend.PLEX)
        assertEquals(listOf("alice", "bob"), profiles.map { it.userName })
        assertEquals(2, profiles.map { it.userId }.distinct().size)
    }

    @Test
    fun randomLibraryPagesDeduplicateOverlappingIds() = runTest {
        server.dispatcher = plexDispatcher()
        val baseUrl = server.url("").toString().trimEnd('/')
        client.signIn(baseUrl, "tok-random")

        // First page returns album 200; appending a second random page that also returns album 200 must deduplicate.
        val first = source.libraryPage(
            key = "albums:random",
            kind = "Albums",
            sortBy = "Random",
            desc = false,
            likedOnly = false,
            atmos = false,
            letter = null,
            startIndex = 0,
            limit = 20,
            replace = true,
            valid = { true }
        )
        val second = source.libraryPage(
            key = "albums:random",
            kind = "Albums",
            sortBy = "Random",
            desc = false,
            likedOnly = false,
            atmos = false,
            letter = null,
            startIndex = 1,
            limit = 20,
            replace = false,
            valid = { true }
        )
        assertEquals(1, first.items.size)
        assertEquals(listOf("200"), second.items.map { it.id })
        assertEquals(1, second.total)
    }

    @Test
    fun atmosFilterReturnsPlexAlbumsAndTracksWithAtmosStreams() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                return when (url.encodedPath) {
                    "/" -> jsonResponse("""{"MediaContainer":{"machineIdentifier":"machine-abc","friendlyName":"Home Plex","myPlexUsername":"hans"}}""")
                    "/library/sections" -> jsonResponse("""{"MediaContainer":{"Directory":[{"key":"7","title":"Music","type":"artist"}]}}""")
                    "/library/metadata/200" -> jsonResponse(
                        """{"MediaContainer":{"Metadata":[{"ratingKey":"200","type":"album","title":"Atmos Album","parentRatingKey":"100","parentTitle":"Artist"}]}}"""
                    )
                    "/library/metadata/300,302" -> jsonResponse(
                        """{"MediaContainer":{"Metadata":[
                            {"ratingKey":"300","type":"track","title":"Short Atmos","duration":120000,"parentRatingKey":"200","parentTitle":"Atmos Album","Media":[{"audioCodec":"eac3","audioChannels":6,"Part":[{"key":"/library/parts/300/file.m4a","Stream":[{"id":"1","streamType":2,"codec":"eac3","profile":"Dolby Digital Plus + Dolby Atmos","channels":6}]}]}]},
                            {"ratingKey":"302","type":"track","title":"Long Atmos","duration":360000,"parentRatingKey":"200","parentTitle":"Atmos Album","Media":[{"audioCodec":"eac3","audioChannels":6,"Part":[{"key":"/library/parts/302/file.m4a","Stream":[{"id":"3","streamType":2,"codec":"eac3","profile":"Dolby Digital Plus + Dolby Atmos","channels":6}]}]}]}
                        ]}}"""
                    )
                    "/library/sections/7/all" -> when (url.queryParameter("type")) {
                        "10" -> jsonResponse(
                            """{"MediaContainer":{"totalSize":3,"Metadata":[
                                {"ratingKey":"300","type":"track","title":"Short Atmos","duration":120000,"parentRatingKey":"200","parentTitle":"Atmos Album","Media":[{"audioCodec":"eac3","audioChannels":6,"Part":[{"key":"/library/parts/300/file.m4a","Stream":[{"id":"1","streamType":2,"codec":"eac3","profile":"Dolby Digital Plus + Dolby Atmos","channels":6}]}]}]},
                                {"ratingKey":"302","type":"track","title":"Long Atmos","duration":360000,"parentRatingKey":"200","parentTitle":"Atmos Album","Media":[{"audioCodec":"eac3","audioChannels":6,"Part":[{"key":"/library/parts/302/file.m4a","Stream":[{"id":"3","streamType":2,"codec":"eac3","profile":"Dolby Digital Plus + Dolby Atmos","channels":6}]}]}]},
                                {"ratingKey":"301","type":"track","title":"Stereo Track","duration":200000,"parentRatingKey":"201","parentTitle":"Stereo Album","Media":[{"audioCodec":"flac","audioChannels":2,"Part":[{"key":"/library/parts/301/file.flac","Stream":[{"id":"2","streamType":2,"codec":"flac","channels":2}]}]}]}
                            ]}}"""
                        )
                        else -> jsonResponse("""{"MediaContainer":{"Metadata":[]}}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val baseUrl = server.url("").toString().trimEnd('/')
        client.signIn(baseUrl, "tok-atmos")

        val catalog = source.atmosCatalog()
        assertEquals(setOf("200"), catalog.albumIds)
        assertEquals(setOf("300", "302"), catalog.trackIds)

        val atmosAlbumsPage = source.libraryPage(
            key = "albums:atmos",
            kind = "Albums",
            sortBy = "SortName",
            desc = false,
            likedOnly = false,
            atmos = true,
            letter = null,
            startIndex = 0,
            limit = 20,
            replace = true,
            valid = { true }
        )
        assertEquals(listOf("200"), atmosAlbumsPage.items.map { it.id })

        val atmosTracksPage = source.libraryPage(
            key = "tracks:atmos:len",
            kind = "Tracks",
            sortBy = "Runtime",
            desc = true,
            likedOnly = false,
            atmos = true,
            letter = null,
            startIndex = 0,
            limit = 20,
            replace = true,
            valid = { true }
        )
        assertEquals(listOf("302", "300"), atmosTracksPage.items.map { it.id })
    }

    private fun plexDispatcher(): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            recordedRequests += request
            val path = request.path.orEmpty()
            return when {
                path == "/" -> jsonResponse(
                    """{"MediaContainer":{"machineIdentifier":"machine-abc","friendlyName":"Home Plex","myPlexUsername":"hans"}}"""
                )
                path == "/library/sections" -> jsonResponse(
                    """{"MediaContainer":{"Directory":[{"key":"1","title":"Movies","type":"movie"},{"key":"7","title":"Music","type":"artist"}]}}"""
                )
                path.startsWith("/library/sections/7/genre") -> jsonResponse(
                    """{"MediaContainer":{"Directory":[{"key":"55","title":"Jazz"},{"key":"56","title":"Electronic"}]}}"""
                )
                path.startsWith("/library/sections/7/all") && path.contains("type=8") -> jsonResponse(
                    """{"MediaContainer":{"totalSize":1,"Metadata":[{"ratingKey":"100","type":"artist","title":"Artist One","thumb":"/library/metadata/100/thumb/1"}]}}"""
                )
                path.startsWith("/library/sections/7/all") && path.contains("type=9") -> jsonResponse(
                    """{"MediaContainer":{"totalSize":42,"Metadata":[{"ratingKey":"200","type":"album","title":"Album One","parentRatingKey":"100","parentTitle":"Artist One","year":2024,"thumb":"/library/metadata/200/thumb/1"}]}}"""
                )
                path.startsWith("/library/sections/7/all") && path.contains("type=10") -> jsonResponse(
                    """{"MediaContainer":{"totalSize":1,"Metadata":[${sampleTrackJson()}]}}"""
                )
                path.startsWith("/library/metadata/200/children") -> jsonResponse(
                    """{"MediaContainer":{"totalSize":1,"Metadata":[${sampleTrackJson()}]}}"""
                )
                path.startsWith("/library/metadata/100/children") -> jsonResponse(
                    """{"MediaContainer":{"totalSize":1,"Metadata":[{"ratingKey":"200","type":"album","title":"Album One","parentRatingKey":"100","parentTitle":"Artist One"}]}}"""
                )
                path.startsWith("/library/metadata/100/similar") -> MockResponse().setResponseCode(404)
                path.startsWith("/library/metadata/300") -> jsonResponse(
                    """{"MediaContainer":{"Metadata":[${sampleTrackJson()}]}}"""
                )
                path.startsWith("/hubs/search") -> jsonResponse(
                    """{"MediaContainer":{"Hub":[{"type":"artist","Metadata":[{"ratingKey":"100","type":"artist","title":"Artist One"}]},{"type":"track","Metadata":[${sampleTrackJson()}]},{"type":"movie","Metadata":[{"ratingKey":"999","type":"movie","title":"Ignored Movie"}]}]}}"""
                )
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    private fun sampleTrackJson(): String =
        """{"ratingKey":"300","type":"track","title":"Track One","parentRatingKey":"200","parentTitle":"Album One","grandparentRatingKey":"100","grandparentTitle":"Artist One","index":1,"parentIndex":1,"duration":240000,"viewCount":5,"lastViewedAt":1700000000,"userRating":10.0,"thumb":"/library/metadata/300/thumb/1","Media":[{"id":50,"container":"flac","audioCodec":"flac","audioChannels":2,"Part":[{"id":9001,"key":"/library/parts/9001/1700000/file.flac","container":"flac","Stream":[{"id":1,"streamType":2,"codec":"flac","channels":2,"gain":"-5.5"}]}]}]}"""

    private fun jsonResponse(body: String): MockResponse =
        MockResponse().setResponseCode(200).addHeader("Content-Type", "application/json").setBody(body)
}
