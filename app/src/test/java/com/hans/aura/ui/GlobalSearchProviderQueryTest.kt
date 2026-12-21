package com.hans.aura.ui

import android.app.SearchManager
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.Fixtures
import com.hans.aura.data.IndexItem
import com.hans.aura.data.IndexKind
import com.hans.aura.data.IndexPayload
import com.hans.aura.data.IndexScope
import com.hans.aura.data.ItemsResponse
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.LibraryIndexSync
import com.hans.aura.data.LibraryRef
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import com.hans.aura.data.Prefs
import com.hans.aura.data.Session
import com.hans.aura.search.AuraSearchProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/** The content provider's query path, beyond the cursor-format helpers. */
@RunWith(RobolectricTestRunner::class)
class GlobalSearchProviderQueryTest {
    private lateinit var app: AuraApp
    private lateinit var provider: AuraSearchProvider
    private lateinit var originalSource: MusicSource
    private lateinit var originalKnownLibraries: List<LibraryRef>
    private var originalHiddenLibraries: Set<String> = emptySet()
    private var originalLibraryIndex = false
    private var originalLauncherTimeoutMs = 0L
    private val session = Session("http://localhost/", "u1", "Test", "token", "device")

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        originalSource = MusicSources.current ?: app.container.source
        MusicSources.install(originalSource)
        app.container.auth.clear()
        originalKnownLibraries = Prefs.knownLibraries
        originalHiddenLibraries = Prefs.hiddenLibraries
        originalLibraryIndex = Prefs.libraryIndex
        originalLauncherTimeoutMs = app.container.media.launcherSearchTimeoutMs
        Prefs.hiddenLibraries = emptySet()
        Prefs.libraryIndex = false
        LibraryFilter.now = System::currentTimeMillis
        LibraryFilter.clearCaches()
        runBlocking { app.container.libraryIndex.reset().join() }
        provider = Robolectric.setupContentProvider(AuraSearchProvider::class.java, "com.hans.aura.search")
    }

    @After
    fun tearDown() {
        runBlocking { app.container.libraryIndex.reset().join() }
        app.container.media.launcherSearchTimeoutMs = originalLauncherTimeoutMs
        MusicSources.install(originalSource)
        Prefs.knownLibraries = originalKnownLibraries
        Prefs.hiddenLibraries = originalHiddenLibraries
        Prefs.libraryIndex = originalLibraryIndex
        LibraryFilter.now = System::currentTimeMillis
        LibraryFilter.clearCaches()
        app.container.auth.clear()
    }

    private fun query(term: String) = provider.query(
        Uri.parse("content://com.hans.aura.search/search_suggest_query/$term"),
        null, null, arrayOf(term), null
    )

    private fun seedIndexAlbum(serverUrl: String, albumId: String, name: String, refreshedAtMs: Long) =
        runBlocking(Dispatchers.IO) {
            val dao = app.container.cacheDatabase.libraryIndexDao()
            dao.deleteAllScopes()
            val key = "${serverUrl.trimEnd('/')}|${session.userId}|*|v${com.hans.aura.data.LibraryIndex.PAYLOAD_VERSION}"
            val scopeId = dao.insertScope(
                IndexScope(
                    key = key,
                    ready = true,
                    watermarkMs = refreshedAtMs,
                    refreshedAtMs = refreshedAtMs,
                    fullPassAtMs = refreshedAtMs
                )
            )
            val item = JellyfinItem(id = albumId, name = name, type = "MusicAlbum", sortName = name)
            val pks = dao.insertItems(
                listOf(
                    IndexItem(
                        scopeId = scopeId,
                        kind = IndexKind.ALBUM,
                        id = albumId,
                        name = name,
                        sortName = name,
                        cleanName = name.lowercase(),
                        album = null,
                        albumId = null,
                        albumArtist = null,
                        year = null,
                        dateCreatedMs = null,
                        runTimeTicks = null,
                        favorite = false,
                        playCount = 0,
                        lastPlayedMs = null,
                        positionTicks = null,
                        atmos = false
                    )
                )
            )
            dao.insertPayloads(listOf(IndexPayload(itemPk = pks.single(), json = Json.encodeToString(item))))
        }

    @Test
    fun `signed-out and blank queries return an empty cursor`() {
        query("Aurora").use { assertEquals(0, it.count) }

        app.container.auth.installSession(session)
        query("  ").use { assertEquals(0, it.count) }
    }

    @Test
    fun `query goes through the installed source and maps playlists and tracks`() {
        app.container.auth.installSession(session)
        val seen = mutableListOf<LibraryFilter.ItemsQuery>()
        MusicSources.install(object : MusicSource by originalSource {
            override val id = "search-test"
            override val supportsLocalIndex = false
            override val usesRepositoryBrowse = false
            override suspend fun browse(query: LibraryFilter.ItemsQuery, cachePrefix: String?): ItemsResponse {
                seen += query
                return ItemsResponse(
                    items = listOf(
                        JellyfinItem(id = "pl1", name = "Road trip", type = "Playlist"),
                        JellyfinItem(id = "tr1", name = "Song", type = "Audio", artists = listOf("Artist"), album = "Album")
                    ),
                    totalRecordCount = 2
                )
            }
        })

        query("road").use { cursor ->
            assertEquals(1, seen.size)
            assertEquals("Audio,MusicAlbum,MusicArtist,Playlist", seen.single().includeItemTypes)
            assertEquals(2, cursor.count)
            check(cursor.moveToFirst())
            val playlist = Intent(
                cursor.getString(cursor.getColumnIndexOrThrow(SearchManager.SUGGEST_COLUMN_INTENT_ACTION)),
                Uri.parse(cursor.getString(cursor.getColumnIndexOrThrow(SearchManager.SUGGEST_COLUMN_INTENT_DATA)))
            )
            assertEquals(AppIntentRequest.OpenItem("Playlist", "pl1"), AppIntents.parseIntent(playlist))
            check(cursor.moveToNext())
            val track = Intent(
                cursor.getString(cursor.getColumnIndexOrThrow(SearchManager.SUGGEST_COLUMN_INTENT_ACTION)),
                Uri.parse(cursor.getString(cursor.getColumnIndexOrThrow(SearchManager.SUGGEST_COLUMN_INTENT_DATA)))
            )
            assertEquals(AppIntentRequest.OpenItem("Audio", "tr1"), AppIntents.parseIntent(track))
        }
    }

    @Test
    fun `query never reads a hidden library`() {
        MockWebServer().use { server ->
            val parents = java.util.Collections.synchronizedList(mutableListOf<String?>())
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val url = request.requestUrl!!
                    if (url.encodedPath.endsWith("/UserViews")) {
                        return MockResponse().setBody(
                            """{"Items":[
                                {"Id":"lib-music","Name":"Music","CollectionType":"music"},
                                {"Id":"lib-atmos","Name":"Atmos","CollectionType":"music"},
                                {"Id":"lib-movies","Name":"Movies","CollectionType":"movies"},
                                {"Id":"lib-mixed","Name":"Mixed"}
                            ],"TotalRecordCount":4,"StartIndex":0}"""
                        )
                    }
                    parents += url.queryParameter("ParentId")
                    return MockResponse().setBody(
                        """{"Items":[{"Id":"alb-1","Name":"Visible","Type":"MusicAlbum"}],"TotalRecordCount":1,"StartIndex":0}"""
                    )
                }
            }
            MusicSources.install(app.container.source)
            app.container.auth.installSession(session.copy(serverUrl = server.url("/").toString()))
            Prefs.knownLibraries = Fixtures.allLibraries
            Prefs.hiddenLibraries = setOf("lib-music")
            LibraryFilter.clearCaches()

            query("Visible").use { cursor ->
                assertEquals(1, cursor.count)
            }
            assertFalse(parents.contains("lib-music"))
            assertTrue(parents.containsAll(listOf("lib-atmos", "lib-mixed")))
        }
    }

    @Test
    fun `query refreshes stale library list before filtering when hidden libraries exist`() {
        MockWebServer().use { server ->
            val viewsCalls = AtomicInteger(0)
            val parents = java.util.Collections.synchronizedList(mutableListOf<String?>())
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val url = request.requestUrl!!
                    if (url.encodedPath.endsWith("/UserViews")) {
                        viewsCalls.incrementAndGet()
                        return MockResponse().setBody(
                            """{"Items":[
                                {"Id":"lib-music","Name":"Music","CollectionType":"music"},
                                {"Id":"lib-atmos","Name":"Atmos","CollectionType":"music"},
                                {"Id":"lib-new","Name":"New Music","CollectionType":"music"}
                            ],"TotalRecordCount":3,"StartIndex":0}"""
                        )
                    }
                    val parentId = url.queryParameter("ParentId")
                    parents += parentId
                    val body = if (parentId == "lib-new") {
                        """{"Items":[{"Id":"alb-new","Name":"Night Drive","Type":"MusicAlbum"}],"TotalRecordCount":1,"StartIndex":0}"""
                    } else {
                        """{"Items":[],"TotalRecordCount":0,"StartIndex":0}"""
                    }
                    return MockResponse().setBody(body)
                }
            }
            MusicSources.install(app.container.source)
            app.container.auth.installSession(session.copy(serverUrl = server.url("/").toString()))
            // Stored list predates lib-new; no activity ever ran AppRoot's refresh hook.
            Prefs.knownLibraries = listOf(Fixtures.musicLib, Fixtures.atmosLib)
            Prefs.hiddenLibraries = setOf("lib-music")
            LibraryFilter.clearCaches()

            query("Night Drive").use { cursor ->
                assertEquals(1, cursor.count)
                check(cursor.moveToFirst())
                assertEquals("Night Drive", cursor.getString(cursor.getColumnIndexOrThrow(SearchManager.SUGGEST_COLUMN_TEXT_1)))
            }
            assertEquals(1, viewsCalls.get())
            assertFalse(parents.contains("lib-music"))
            assertTrue(parents.containsAll(listOf("lib-atmos", "lib-new")))

            // Repeating immediately reuses the fresh library list without another /Views call.
            query("Night Drive").use { cursor -> assertEquals(1, cursor.count) }
            assertEquals(1, viewsCalls.get())
        }
    }

    @Test
    fun `query bypasses stale local index to find newly added music`() {
        MockWebServer().use { server ->
            val itemRequests = AtomicInteger(0)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val url = request.requestUrl!!
                    if (url.queryParameter("SearchTerm") != null) {
                        itemRequests.incrementAndGet()
                        return MockResponse().setBody(
                            """{"Items":[{"Id":"alb-new","Name":"Night Drive","Type":"MusicAlbum"}],"TotalRecordCount":1,"StartIndex":0}"""
                        )
                    }
                    return MockResponse().setBody("""{"Items":[],"TotalRecordCount":0,"StartIndex":0}""")
                }
            }
            val serverUrl = server.url("/").toString()
            MusicSources.install(app.container.source)
            app.container.auth.installSession(session.copy(serverUrl = serverUrl))
            Prefs.libraryIndex = true
            seedIndexAlbum(
                serverUrl = serverUrl,
                albumId = "alb-old",
                name = "Old Album",
                refreshedAtMs = System.currentTimeMillis() - LibraryIndexSync.MIN_INTERVAL_MS - 60_000L
            )

            query("Night Drive").use { cursor ->
                assertEquals(1, cursor.count)
                check(cursor.moveToFirst())
                assertEquals("Night Drive", cursor.getString(cursor.getColumnIndexOrThrow(SearchManager.SUGGEST_COLUMN_TEXT_1)))
            }
            assertEquals(1, itemRequests.get())
        }
    }

    @Test
    fun `query uses fresh local index without hitting server`() {
        MockWebServer().use { server ->
            val requests = AtomicInteger(0)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requests.incrementAndGet()
                    return MockResponse().setResponseCode(500)
                }
            }
            val serverUrl = server.url("/").toString()
            MusicSources.install(app.container.source)
            app.container.auth.installSession(session.copy(serverUrl = serverUrl))
            Prefs.libraryIndex = true
            seedIndexAlbum(
                serverUrl = serverUrl,
                albumId = "alb-cached",
                name = "Cached Album",
                refreshedAtMs = System.currentTimeMillis()
            )

            query("Cached").use { cursor ->
                assertEquals(1, cursor.count)
                check(cursor.moveToFirst())
                assertEquals("Cached Album", cursor.getString(cursor.getColumnIndexOrThrow(SearchManager.SUGGEST_COLUMN_TEXT_1)))
            }
            assertEquals(0, requests.get())
        }
    }

    @Test
    fun `query falls back to stale local index when server is unreachable`() {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse().setResponseCode(500)
            }
            val serverUrl = server.url("/").toString()
            MusicSources.install(app.container.source)
            app.container.auth.installSession(session.copy(serverUrl = serverUrl))
            Prefs.libraryIndex = true
            seedIndexAlbum(
                serverUrl = serverUrl,
                albumId = "alb-offline",
                name = "Offline Album",
                refreshedAtMs = System.currentTimeMillis() - LibraryIndexSync.MIN_INTERVAL_MS - 60_000L
            )

            query("Offline").use { cursor ->
                assertEquals(1, cursor.count)
                check(cursor.moveToFirst())
                assertEquals("Offline Album", cursor.getString(cursor.getColumnIndexOrThrow(SearchManager.SUGGEST_COLUMN_TEXT_1)))
            }
        }
    }

    @Test
    fun `query returns stale local index promptly when server stalls without responding`() {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
            }
            val serverUrl = server.url("/").toString()
            MusicSources.install(app.container.source)
            app.container.auth.installSession(session.copy(serverUrl = serverUrl))
            app.container.media.launcherSearchTimeoutMs = 250L
            Prefs.libraryIndex = true
            seedIndexAlbum(
                serverUrl = serverUrl,
                albumId = "alb-stalled",
                name = "Stalled Album",
                refreshedAtMs = System.currentTimeMillis() - LibraryIndexSync.MIN_INTERVAL_MS - 60_000L
            )

            val startedNs = System.nanoTime()
            query("Stalled").use { cursor ->
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNs)
                assertTrue("Expected prompt fallback on stalled server, took ${elapsedMs}ms", elapsedMs < 5_000L)
                assertEquals(1, cursor.count)
                check(cursor.moveToFirst())
                assertEquals("Stalled Album", cursor.getString(cursor.getColumnIndexOrThrow(SearchManager.SUGGEST_COLUMN_TEXT_1)))
            }
        }
    }

    @Test
    fun `delayed old-profile library refresh does not erase new profile hidden libraries`() {
        MockWebServer().use { server ->
            val viewsReached = CountDownLatch(1)
            val releaseOldViews = CountDownLatch(1)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val url = request.requestUrl!!
                    if (url.encodedPath.endsWith("/UserViews") && url.queryParameter("userId") == "alex") {
                        viewsReached.countDown()
                        releaseOldViews.await(5, TimeUnit.SECONDS)
                        return MockResponse().setBody(
                            """{"Items":[
                                {"Id":"lib-music","Name":"Music","CollectionType":"music"},
                                {"Id":"lib-atmos","Name":"Atmos","CollectionType":"music"}
                            ],"TotalRecordCount":2,"StartIndex":0}"""
                        )
                    }
                    return MockResponse().setBody("""{"Items":[],"TotalRecordCount":0,"StartIndex":0}""")
                }
            }
            val serverUrl = server.url("/").toString()
            MusicSources.install(app.container.source)
            app.container.auth.installSession(session.copy(serverUrl = serverUrl, userId = "alex", userName = "Alex"))
            Prefs.knownLibraries = listOf(Fixtures.musicLib, Fixtures.atmosLib)
            Prefs.hiddenLibraries = setOf("lib-music")
            LibraryFilter.clearCaches()

            val oldQuery = thread(start = true) {
                query("Night Drive").close()
            }
            assertTrue("Expected Alex's /UserViews request to start", viewsReached.await(5, TimeUnit.SECONDS))

            // Switch to Sam and hide Jazz (which Alex's /UserViews response does not include).
            val jazzLib = LibraryRef(id = "lib-jazz", name = "Jazz", collectionType = "music")
            LibraryFilter.onSessionChanged()
            app.container.auth.installSession(session.copy(serverUrl = serverUrl, userId = "sam", userName = "Sam"))
            Prefs.knownLibraries = listOf(Fixtures.musicLib, Fixtures.atmosLib, jazzLib)
            Prefs.hiddenLibraries = setOf("lib-music", "lib-jazz")

            releaseOldViews.countDown()
            oldQuery.join(5_000L)
            assertFalse("Expected old query thread to finish", oldQuery.isAlive)

            assertEquals(setOf("lib-music", "lib-jazz"), Prefs.hiddenLibraries)
            assertTrue(Prefs.knownLibraries.any { it.id == "lib-jazz" })
        }
    }

    @Test
    fun `query without ready index keeps multi-library matches exceeding fallback timeout`() {
        MockWebServer().use { server ->
            val jazzLib = LibraryRef(id = "lib-jazz", name = "Jazz", collectionType = "music")
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val url = request.requestUrl!!
                    if (url.encodedPath.endsWith("/UserViews")) {
                        return MockResponse().setBody(
                            """{"Items":[
                                {"Id":"lib-music","Name":"Music","CollectionType":"music"},
                                {"Id":"lib-atmos","Name":"Atmos","CollectionType":"music"},
                                {"Id":"lib-jazz","Name":"Jazz","CollectionType":"music"}
                            ],"TotalRecordCount":3,"StartIndex":0}"""
                        )
                    }
                    val parentId = url.queryParameter("ParentId")
                    val types = url.queryParameter("IncludeItemTypes")
                    return when {
                        parentId == "lib-atmos" -> MockResponse()
                            .setHeadersDelay(120, TimeUnit.MILLISECONDS)
                            .setBody("""{"Items":[{"Id":"t-atmos","Name":"Atmos Match","Type":"Audio"}],"TotalRecordCount":1,"StartIndex":0}""")
                        parentId == "lib-jazz" -> MockResponse()
                            .setHeadersDelay(120, TimeUnit.MILLISECONDS)
                            .setBody("""{"Items":[{"Id":"t-jazz","Name":"Jazz Match","Type":"Audio"}],"TotalRecordCount":1,"StartIndex":0}""")
                        types == "Playlist" -> MockResponse()
                            .setHeadersDelay(120, TimeUnit.MILLISECONDS)
                            .setBody("""{"Items":[{"Id":"pl-1","Name":"Playlist Match","Type":"Playlist"}],"TotalRecordCount":1,"StartIndex":0}""")
                        else -> MockResponse().setBody("""{"Items":[],"TotalRecordCount":0,"StartIndex":0}""")
                    }
                }
            }
            val serverUrl = server.url("/").toString()
            MusicSources.install(app.container.source)
            app.container.auth.installSession(session.copy(serverUrl = serverUrl))
            Prefs.libraryIndex = false
            Prefs.knownLibraries = listOf(Fixtures.musicLib, Fixtures.atmosLib, jazzLib)
            Prefs.hiddenLibraries = setOf("lib-music")
            // Three 120ms requests would exceed 200ms sequentially, but concurrent fan-out
            // completes all of them within the launcher deadline.
            app.container.media.launcherSearchTimeoutMs = 250L

            query("Match").use { cursor ->
                val textCol = cursor.getColumnIndexOrThrow(SearchManager.SUGGEST_COLUMN_TEXT_1)
                val titles = mutableListOf<String>()
                while (cursor.moveToNext()) titles += cursor.getString(textCol)
                assertEquals(setOf("Atmos Match", "Jazz Match", "Playlist Match"), titles.toSet())
            }
        }
    }

    @Test
    fun `query without ready index returns responsive library matches promptly when another library stalls`() {
        MockWebServer().use { server ->
            val jazzLib = LibraryRef(id = "lib-jazz", name = "Jazz", collectionType = "music")
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val url = request.requestUrl!!
                    if (url.encodedPath.endsWith("/UserViews")) {
                        return MockResponse().setBody(
                            """{"Items":[
                                {"Id":"lib-music","Name":"Music","CollectionType":"music"},
                                {"Id":"lib-atmos","Name":"Atmos","CollectionType":"music"},
                                {"Id":"lib-jazz","Name":"Jazz","CollectionType":"music"}
                            ],"TotalRecordCount":3,"StartIndex":0}"""
                        )
                    }
                    val parentId = url.queryParameter("ParentId")
                    val types = url.queryParameter("IncludeItemTypes")
                    return when {
                        parentId == "lib-atmos" -> MockResponse()
                            .setBody("""{"Items":[{"Id":"t-atmos","Name":"Atmos Match","Type":"Audio"}],"TotalRecordCount":1,"StartIndex":0}""")
                        parentId == "lib-jazz" -> MockResponse()
                            .setSocketPolicy(SocketPolicy.NO_RESPONSE)
                        types == "Playlist" -> MockResponse()
                            .setBody("""{"Items":[{"Id":"pl-1","Name":"Playlist Match","Type":"Playlist"}],"TotalRecordCount":1,"StartIndex":0}""")
                        else -> MockResponse().setBody("""{"Items":[],"TotalRecordCount":0,"StartIndex":0}""")
                    }
                }
            }
            val serverUrl = server.url("/").toString()
            MusicSources.install(app.container.source)
            app.container.auth.installSession(session.copy(serverUrl = serverUrl))
            Prefs.libraryIndex = false
            Prefs.knownLibraries = listOf(Fixtures.musicLib, Fixtures.atmosLib, jazzLib)
            Prefs.hiddenLibraries = setOf("lib-music")
            app.container.media.launcherSearchTimeoutMs = 250L

            val startedNs = System.nanoTime()
            query("Match").use { cursor ->
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNs)
                assertTrue("Expected prompt partial results on stalled library, took ${elapsedMs}ms", elapsedMs < 5_000L)
                val textCol = cursor.getColumnIndexOrThrow(SearchManager.SUGGEST_COLUMN_TEXT_1)
                val titles = mutableListOf<String>()
                while (cursor.moveToNext()) titles += cursor.getString(textCol)
                assertEquals(setOf("Atmos Match", "Playlist Match"), titles.toSet())
            }
        }
    }
}
