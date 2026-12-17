package com.hans.aura.data.navidrome

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.data.AuthStore
import com.hans.aura.data.JellyfinClient
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.LibraryRef
import com.hans.aura.data.Lrclib
import com.hans.aura.data.LyricLine
import com.hans.aura.data.MediaRepository
import com.hans.aura.data.MusicSources
import com.hans.aura.data.PlaylistWrites
import com.hans.aura.data.Prefs
import com.hans.aura.data.ServerBackend
import com.hans.aura.data.Session
import com.hans.aura.di.SessionScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class NavidromeSourceTest {

    private lateinit var context: Context
    private lateinit var server: MockWebServer
    private lateinit var auth: AuthStore
    private lateinit var client: NavidromeClient
    private lateinit var media: MediaRepository
    private lateinit var source: NavidromeSource

    @Before
    fun setUp() {
        MusicSources.reset()
        context = ApplicationProvider.getApplicationContext()
        Prefs.init(context)
        Prefs.lyricsWebFallback = false
        server = MockWebServer().apply { start() }
        val baseUrl = server.url("").toString().trimEnd('/')
        auth = AuthStore(context).apply {
            clear()
            save(
                Session(
                    serverUrl = baseUrl,
                    userId = "alice",
                    userName = "alice",
                    accessToken = NavidromeClient.encodeCredentials("deadbeef", "salt123"),
                    deviceId = "dev-1",
                    backend = ServerBackend.NAVIDROME.id
                )
            )
        }
        client = NavidromeClient(auth, deviceId = "dev-1")
        val jellyfin = JellyfinClient(context)
        media = MediaRepository(jellyfin, { auth.session }, PlaylistWrites(), null, SessionScope())
        source = NavidromeSource(
            client = client,
            media = media,
            lrclib = Lrclib(),
            scrobbleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            lookupWebLyrics = { listOf(LyricLine(startMs = 1000L, text = "Web lyric line", isSynced = true)) }
        )
        MusicSources.install(source)
    }

    @After
    fun tearDown() {
        Prefs.hiddenLibraries = emptySet()
        Prefs.knownLibraries = emptyList()
        server.shutdown()
        MusicSources.reset()
    }

    @Test
    fun `browse albums maps sort modes to getAlbumList2 types`() = runBlocking {
        val sortCases = listOf(
            LibraryFilter.ItemsQuery(includeItemTypes = "MusicAlbum", sortBy = "DateCreated", limit = 10) to "newest",
            LibraryFilter.ItemsQuery(includeItemTypes = "MusicAlbum", sortBy = "DatePlayed", limit = 10) to "recent",
            LibraryFilter.ItemsQuery(includeItemTypes = "MusicAlbum", sortBy = "PlayCount", limit = 10) to "frequent",
            LibraryFilter.ItemsQuery(includeItemTypes = "MusicAlbum", sortBy = "Random", limit = 10) to "random",
            LibraryFilter.ItemsQuery(includeItemTypes = "MusicAlbum", sortBy = "SortName", limit = 10) to "alphabeticalByName",
            LibraryFilter.ItemsQuery(includeItemTypes = "MusicAlbum", filters = "IsFavorite", limit = 10) to "starred",
            LibraryFilter.ItemsQuery(includeItemTypes = "MusicAlbum", genres = "Jazz", limit = 10) to "byGenre"
        )
        for ((query, expectedType) in sortCases) {
            server.enqueue(
                okJson(
                    """{"albumList2":{"album":[{"id":"al-1","name":"Kind of Blue","artist":"Miles Davis","artistId":"ar-1","coverArt":"al-1","songCount":5,"year":1959}]}}"""
                )
            )
            val result = source.browse(query)
            assertEquals(1, result.items.size)
            assertEquals("Kind of Blue", result.items.first().name)
            val url = server.takeRequest().requestUrl!!
            assertEquals("/rest/getAlbumList2.view", url.encodedPath)
            assertEquals(expectedType, url.queryParameter("type"))
            if (expectedType == "byGenre") assertEquals("Jazz", url.queryParameter("genre"))
        }
    }

    @Test
    fun `artists, artistAlbums, artistTopTracks, similarArtists, and artistBio map subsonic responses`() = runBlocking {
        server.enqueue(okJson("""{"artists":{"index":[{"name":"M","artist":[{"id":"ar-1","name":"Miles Davis","coverArt":"ar-1","albumCount":3}]}]}}"""))
        val artists = source.artists()
        assertEquals(1, artists.items.size)
        assertEquals("Miles Davis", artists.items.first().name)
        assertEquals("/rest/getArtists.view", server.takeRequest().requestUrl!!.encodedPath)

        server.enqueue(okJson("""{"artist":{"id":"ar-1","name":"Miles Davis","album":[{"id":"al-1","name":"Kind of Blue","artist":"Miles Davis","artistId":"ar-1"}]}}"""))
        val albums = source.artistAlbums("ar-1")
        assertEquals(listOf("Kind of Blue"), albums.map { it.name })
        assertEquals("/rest/getArtist.view", server.takeRequest().requestUrl!!.encodedPath)

        server.enqueue(okJson("""{"topSongs":{"song":[{"id":"tr-1","title":"So What","artist":"Miles Davis","album":"Kind of Blue","albumId":"al-1","duration":562,"suffix":"flac"}]}}"""))
        val top = source.artistTopTracks("ar-1", limit = 5)
        assertEquals(listOf("So What"), top.map { it.name })
        val topUrl = server.takeRequest().requestUrl!!
        assertEquals("/rest/getTopSongs.view", topUrl.encodedPath)
        assertEquals("Miles Davis", topUrl.queryParameter("artist"))

        server.enqueue(okJson("""{"artistInfo2":{"biography":"<b>Legendary</b> trumpeter","similarArtist":[{"id":"ar-2","name":"John Coltrane"}]}}"""))
        val bio = source.artistBio("ar-1")
        val similar = source.similarArtists("ar-1")
        assertEquals("Legendary trumpeter", bio)
        assertEquals(listOf("John Coltrane"), similar.map { it.name })
        assertEquals("/rest/getArtistInfo2.view", server.takeRequest().requestUrl!!.encodedPath)
    }

    @Test
    fun `search, genres, browseLiked, and favorites star and unstar work end-to-end`() = runBlocking {
        server.enqueue(
            okJson(
                """{"searchResult3":{"artist":[{"id":"ar-1","name":"Miles"}],"album":[{"id":"al-1","name":"Blue"}],"song":[{"id":"tr-1","title":"So What","duration":300}]}}"""
            )
        )
        val search = source.search("blue")
        assertEquals(3, search.items.size)
        assertEquals("/rest/search3.view", server.takeRequest().requestUrl!!.encodedPath)

        server.enqueue(okJson("""{"genres":{"genre":[{"value":"Rock","songCount":12},{"value":"Ambient","songCount":4}]}}"""))
        val genres = source.genres()
        assertEquals(listOf("Ambient", "Rock"), genres.map { it.name })
        assertEquals("/rest/getGenres.view", server.takeRequest().requestUrl!!.encodedPath)

        server.enqueue(okJson("""{"starred2":{"song":[{"id":"tr-1","title":"So What","starred":"2026-01-01T00:00:00Z"}]}}"""))
        val liked = source.browseLiked()
        assertEquals(1, liked.items.size)
        assertTrue(liked.items.first().userData?.isFavorite == true)
        assertEquals("/rest/getStarred2.view", server.takeRequest().requestUrl!!.encodedPath)

        server.enqueue(okJson("{}"))
        assertEquals(true, source.setFavorite("tr-1", true))
        val starUrl = server.takeRequest().requestUrl!!
        assertEquals("/rest/star.view", starUrl.encodedPath)
        assertEquals("tr-1", starUrl.queryParameter("id"))

        server.enqueue(okJson("{}"))
        assertEquals(false, source.setFavorite("al-1", false))
        val unstarUrl = server.takeRequest().requestUrl!!
        assertEquals("/rest/unstar.view", unstarUrl.encodedPath)
        assertEquals("al-1", unstarUrl.queryParameter("albumId"))
    }

    @Test
    fun `playlists CRUD calls getPlaylists, getPlaylist, createPlaylist, and updatePlaylist`() = runBlocking {
        server.enqueue(okJson("""{"playlists":{"playlist":[{"id":"pl-1","name":"Favorites","songCount":2}]}}"""))
        val listed = source.browse(LibraryFilter.ItemsQuery(includeItemTypes = "Playlist"))
        assertEquals(listOf("Favorites"), listed.items.map { it.name })
        assertEquals("/rest/getPlaylists.view", server.takeRequest().requestUrl!!.encodedPath)

        server.enqueue(okJson("""{"playlist":{"id":"pl-2","name":"Late Night","entry":[]}}"""))
        val created = source.createPlaylist("alice", "Late Night", listOf("tr-1", "tr-2"))
        assertEquals("pl-2", created.id)
        val createUrl = server.takeRequest().requestUrl!!
        assertEquals("/rest/createPlaylist.view", createUrl.encodedPath)
        assertEquals(listOf("tr-1", "tr-2"), createUrl.queryParameterValues("songId"))

        server.enqueue(okJson("{}"))
        source.addToPlaylist("pl-2", listOf("tr-3"))
        val addUrl = server.takeRequest().requestUrl!!
        assertEquals("/rest/updatePlaylist.view", addUrl.encodedPath)
        assertEquals(listOf("tr-3"), addUrl.queryParameterValues("songIdToAdd"))

        server.enqueue(okJson("""{"playlist":{"id":"pl-2","name":"Late Night","entry":[{"id":"tr-1","title":"A"},{"id":"tr-2","title":"B"},{"id":"tr-1","title":"A"}]}}"""))
        server.enqueue(okJson("{}"))
        source.removeFromPlaylist("pl-2", "tr-1", occurrence = 1)
        assertEquals("/rest/getPlaylist.view", server.takeRequest().requestUrl!!.encodedPath)
        val removeUrl = server.takeRequest().requestUrl!!
        assertEquals("/rest/updatePlaylist.view", removeUrl.encodedPath)
        assertEquals(listOf("2"), removeUrl.queryParameterValues("songIndexToRemove"))

        server.enqueue(okJson("""{"playlist":{"id":"pl-2","name":"Late Night","entry":[{"id":"tr-1","title":"A"},{"id":"tr-2","title":"B"}]}}"""))
        server.enqueue(okJson("{}"))
        source.movePlaylistItem("pl-2", "tr-2", visibleIndex = 0)
        assertEquals("/rest/getPlaylist.view", server.takeRequest().requestUrl!!.encodedPath)
        val moveUrl = server.takeRequest().requestUrl!!
        assertEquals("/rest/createPlaylist.view", moveUrl.encodedPath)
        assertEquals("pl-2", moveUrl.queryParameter("playlistId"))
        assertEquals(listOf("tr-2", "tr-1"), moveUrl.queryParameterValues("songId"))
    }

    @Test
    fun `instantMix falls back to randomSongs and genreInstantMix passes genre`() = runBlocking {
        server.enqueue(okJson("""{"similarSongs2":{"song":[]}}"""))
        server.enqueue(okJson("""{"randomSongs":{"song":[{"id":"tr-9","title":"Random Hit"}]}}"""))
        val mix = source.instantMix("tr-1", "alice", limit = 15)
        assertEquals(listOf("Random Hit"), mix.map { it.name })
        assertEquals("/rest/getSimilarSongs2.view", server.takeRequest().requestUrl!!.encodedPath)
        assertEquals("/rest/getRandomSongs.view", server.takeRequest().requestUrl!!.encodedPath)

        server.enqueue(okJson("""{"randomSongs":{"song":[{"id":"tr-10","title":"Jazz Tune"}]}}"""))
        val genreMix = source.genreInstantMix("Jazz", "alice", limit = 10)
        assertEquals(listOf("Jazz Tune"), genreMix.map { it.name })
        val genreUrl = server.takeRequest().requestUrl!!
        assertEquals("/rest/getRandomSongs.view", genreUrl.encodedPath)
        assertEquals("Jazz", genreUrl.queryParameter("genre"))
    }

    @Test
    fun `lyrics resolves OpenSubsonic synced lyrics, legacy lyrics, and LRCLIB fallback`() = runBlocking {
        server.enqueue(
            okJson(
                """{"lyricsList":{"structuredLyrics":[{"synced":true,"line":[{"start":1500,"value":"Line one"},{"start":4500,"value":"Line two"}]}]}}"""
            )
        )
        val timed = source.lyricsTimed("tr-1")
        assertNotNull(timed)
        assertEquals(2, timed!!.size)
        assertEquals(1500L, timed[0].startMs)
        assertEquals("Line one", timed[0].text)
        assertEquals("/rest/getLyricsBySongId.view", server.takeRequest().requestUrl!!.encodedPath)

        // Legacy fallback when getLyricsBySongId returns empty
        server.enqueue(okJson("""{"lyricsList":{"structuredLyrics":[]}}"""))
        server.enqueue(okJson("""{"song":{"id":"tr-2","title":"Legacy Song","artist":"Artist"}}"""))
        server.enqueue(okJson("""{"lyrics":{"artist":"Artist","title":"Legacy Song","value":"Plain verse"}}"""))
        assertEquals("Plain verse", source.lyrics("tr-2"))
        assertEquals("/rest/getLyricsBySongId.view", server.takeRequest().requestUrl!!.encodedPath)
        assertEquals("/rest/getSong.view", server.takeRequest().requestUrl!!.encodedPath)
        assertEquals("/rest/getLyrics.view", server.takeRequest().requestUrl!!.encodedPath)

        // LRCLIB fallback when server has no lyrics and web fallback is enabled
        Prefs.lyricsWebFallback = true
        server.enqueue(okJson("""{"lyricsList":{"structuredLyrics":[]}}"""))
        server.enqueue(okJson("""{"song":{"id":"tr-3","title":"Web Song","artist":"Artist"}}"""))
        server.enqueue(okJson("""{"lyrics":{}}"""))
        val webTimed = source.lyricsTimed("tr-3")
        assertEquals(1, webTimed?.size)
        assertEquals("Web lyric line", webTimed?.first()?.text)
        assertEquals(true, source.cachedWebLyricsFound("tr-3"))
    }

    @Test
    fun `recordPlay scrobbles and recentlyPlayed fetches recent albums`() = runBlocking {
        server.enqueue(okJson("{}"))
        source.recordPlay("tr-55")
        val scrobbleReq = server.takeRequest(3, TimeUnit.SECONDS)!!
        assertEquals("/rest/scrobble.view", scrobbleReq.requestUrl!!.encodedPath)
        assertEquals("tr-55", scrobbleReq.requestUrl!!.queryParameter("id"))
        assertEquals("true", scrobbleReq.requestUrl!!.queryParameter("submission"))

        server.enqueue(okJson("""{"albumList2":{"album":[{"id":"al-7","name":"Recent Album"}]}}"""))
        val recent = source.recentlyPlayed(limit = 5)
        assertEquals(listOf("Recent Album"), recent.map { it.name })
        val recentUrl = server.takeRequest().requestUrl!!
        assertEquals("/rest/getAlbumList2.view", recentUrl.encodedPath)
        assertEquals("recent", recentUrl.queryParameter("type"))
    }

    @Test
    fun `recordPlay drops queued scrobble after profile switch`() = runBlocking {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val gatedDispatcher = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined).launch {
                    gate.await()
                    block.run()
                }
            }
        }
        val gatedSource = NavidromeSource(
            client = client,
            media = media,
            scrobbleScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + gatedDispatcher)
        )
        gatedSource.recordPlay("tr-old-profile")
        gatedSource.clearCaches()
        auth.save(
            Session(
                serverUrl = server.url("/").toString().trimEnd('/'),
                userId = "bob",
                userName = "bob",
                accessToken = NavidromeClient.encodeCredentials("othertoken", "othersalt"),
                deviceId = "dev-test",
                backend = ServerBackend.NAVIDROME.id
            )
        )
        gate.complete(Unit)
        assertEquals(null, server.takeRequest(300, TimeUnit.MILLISECONDS))
    }

    @Test
    fun `browse albums letter jump scans past earlier pages`() = runBlocking {
        val page1 = (1..500).joinToString(",") { i -> """{"id":"a-$i","name":"Alpha $i"}""" }
        server.enqueue(okJson("""{"albumList2":{"album":[$page1]}}"""))
        server.enqueue(
            okJson(
                """{"albumList2":{"album":[
                    {"id":"al-m1","name":"Misty"},
                    {"id":"al-m2","name":"Moonlight"}
                ]}}"""
            )
        )
        val result = source.browse(
            LibraryFilter.ItemsQuery(
                includeItemTypes = "MusicAlbum",
                sortBy = "SortName",
                nameStartsWithOrGreater = "M",
                startIndex = 0,
                limit = 60
            )
        )
        assertEquals(listOf("Misty", "Moonlight"), result.items.map { it.name })
        assertEquals(2, result.totalRecordCount)
        val req1 = server.takeRequest().requestUrl!!
        val req2 = server.takeRequest().requestUrl!!
        assertEquals("0", req1.queryParameter("offset"))
        assertEquals("500", req2.queryParameter("offset"))
    }

    @Test
    fun `hidden music folder scopes albums, tracks, artists, search, and liked queries`() = runBlocking {
        Prefs.knownLibraries = listOf(
            LibraryRef(id = "1", name = "Main Music", collectionType = "music"),
            LibraryRef(id = "2", name = "Kids", collectionType = "music")
        )
        Prefs.hiddenLibraries = setOf("2")

        server.enqueue(okJson("""{"albumList2":{"album":[{"id":"al-1","name":"Visible Album"}]}}"""))
        val albums = source.browse(LibraryFilter.ItemsQuery(includeItemTypes = "MusicAlbum", limit = 10))
        assertEquals(listOf("Visible Album"), albums.items.map { it.name })
        assertEquals("1", server.takeRequest().requestUrl!!.queryParameter("musicFolderId"))

        server.enqueue(okJson("""{"searchResult3":{"song":[{"id":"tr-1","title":"Visible Song"}]}}"""))
        source.browse(LibraryFilter.ItemsQuery(includeItemTypes = "Audio", limit = 10))
        assertEquals("1", server.takeRequest().requestUrl!!.queryParameter("musicFolderId"))

        server.enqueue(okJson("""{"artists":{"index":[{"name":"A","artist":[{"id":"ar-1","name":"Visible Artist"}]}]}}"""))
        val artists = source.artists("SortName", "Ascending", 10, 0)
        assertEquals(listOf("Visible Artist"), artists.items.map { it.name })
        assertEquals("1", server.takeRequest().requestUrl!!.queryParameter("musicFolderId"))

        server.enqueue(okJson("""{"searchResult3":{"song":[{"id":"tr-2","title":"Found"}]}}"""))
        source.search("Found", 10)
        assertEquals("1", server.takeRequest().requestUrl!!.queryParameter("musicFolderId"))

        server.enqueue(okJson("""{"starred2":{"song":[{"id":"tr-3","title":"Liked"}]}}"""))
        source.browseLiked("SortName", "Ascending", 0, 10)
        assertEquals("1", server.takeRequest().requestUrl!!.queryParameter("musicFolderId"))
    }

    @Test
    fun `multi-folder filtering pages without skipping items and interleaves recentlyPlayed`() = runBlocking {
        Prefs.knownLibraries = listOf(
            LibraryRef(id = "1", name = "Main", collectionType = "music"),
            LibraryRef(id = "2", name = "Classical", collectionType = "music"),
            LibraryRef(id = "3", name = "Hidden", collectionType = "music")
        )
        Prefs.hiddenLibraries = setOf("3")

        // Page 1 (startIndex=0, limit=2) fetches from offset 0 of folders 1 and 2, merges and slices 2 items
        server.enqueue(okJson("""{"albumList2":{"album":[{"id":"a1","name":"Alpha"},{"id":"a3","name":"Gamma"}]}}"""))
        server.enqueue(okJson("""{"albumList2":{"album":[{"id":"a2","name":"Beta"},{"id":"a4","name":"Delta"}]}}"""))
        val page1 = source.browse(LibraryFilter.ItemsQuery(includeItemTypes = "MusicAlbum", sortBy = "SortName", startIndex = 0, limit = 2))
        assertEquals(listOf("Alpha", "Beta"), page1.items.map { it.name })
        assertEquals(3, page1.totalRecordCount)
        assertEquals("0", server.takeRequest().requestUrl!!.queryParameter("offset"))
        assertEquals("0", server.takeRequest().requestUrl!!.queryParameter("offset"))

        // Page 2 (startIndex=2, limit=2) gets Delta and Gamma without skipping any item
        server.enqueue(okJson("""{"albumList2":{"album":[{"id":"a1","name":"Alpha"},{"id":"a3","name":"Gamma"}]}}"""))
        server.enqueue(okJson("""{"albumList2":{"album":[{"id":"a2","name":"Beta"},{"id":"a4","name":"Delta"}]}}"""))
        val page2 = source.browse(LibraryFilter.ItemsQuery(includeItemTypes = "MusicAlbum", sortBy = "SortName", startIndex = 2, limit = 2))
        assertEquals(listOf("Delta", "Gamma"), page2.items.map { it.name })
        assertEquals(4, page2.totalRecordCount)
        server.takeRequest()
        server.takeRequest()

        // recentlyPlayed interleaves across visible folders so folder 1 does not crowd out folder 2
        server.enqueue(okJson("""{"albumList2":{"album":[{"id":"r1","name":"F1 Recent 1"},{"id":"r2","name":"F1 Recent 2"}]}}"""))
        server.enqueue(okJson("""{"albumList2":{"album":[{"id":"r3","name":"F2 Recent 1"},{"id":"r4","name":"F2 Recent 2"}]}}"""))
        val recent = source.recentlyPlayed(limit = 2)
        assertEquals(listOf("F1 Recent 1", "F2 Recent 1"), recent.map { it.name })
    }

    @Test
    fun `refreshLibraryList and clearCaches work cleanly`() = runBlocking {
        Prefs.hiddenLibraries = setOf("stale-jellyfin-id")
        server.enqueue(okJson("""{"musicFolders":{"musicFolder":[{"id":1,"name":"Main Music"}]}}"""))
        val libs = source.refreshLibraryList()
        assertEquals(1, libs.size)
        assertEquals("1", libs.first().id)
        assertEquals("Main Music", libs.first().name)
        assertEquals(libs, source.knownLibraries())
        assertEquals(libs, Prefs.knownLibraries)
        assertTrue(Prefs.hiddenLibraries.isEmpty())

        source.clearCaches()
        assertTrue(source.knownLibraries().isEmpty())
    }

    private fun okJson(innerFields: String): MockResponse {
        val trimmed = innerFields.trim().removePrefix("{").removeSuffix("}").trim()
        val extra = if (trimmed.isEmpty()) "" else ",$trimmed"
        return MockResponse()
            .setResponseCode(200)
            .addHeader("Content-Type", "application/json")
            .setBody("""{"subsonic-response":{"status":"ok","version":"1.16.1"$extra}}""")
    }
}
