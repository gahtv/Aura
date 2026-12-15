package com.hans.aura.ui

import android.app.SearchManager
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.Fixtures
import com.hans.aura.data.ItemsResponse
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.LibraryRef
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import com.hans.aura.data.Prefs
import com.hans.aura.data.Session
import com.hans.aura.search.AuraSearchProvider
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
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
    private val session = Session("http://localhost/", "u1", "Test", "token", "device")

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        originalSource = MusicSources.current ?: app.container.source
        MusicSources.install(originalSource)
        app.jellyfin.auth.clear()
        originalKnownLibraries = Prefs.knownLibraries
        originalHiddenLibraries = Prefs.hiddenLibraries
        originalLibraryIndex = Prefs.libraryIndex
        Prefs.hiddenLibraries = emptySet()
        Prefs.libraryIndex = false
        LibraryFilter.clearCaches()
        provider = Robolectric.setupContentProvider(AuraSearchProvider::class.java, "com.hans.aura.search")
    }

    @After
    fun tearDown() {
        MusicSources.install(originalSource)
        Prefs.knownLibraries = originalKnownLibraries
        Prefs.hiddenLibraries = originalHiddenLibraries
        Prefs.libraryIndex = originalLibraryIndex
        LibraryFilter.clearCaches()
        app.jellyfin.auth.clear()
    }

    private fun query(term: String) = provider.query(
        Uri.parse("content://com.hans.aura.search/search_suggest_query/$term"),
        null, null, arrayOf(term), null
    )

    @Test
    fun `signed-out and blank queries return an empty cursor`() {
        query("Aurora").use { assertEquals(0, it.count) }

        app.jellyfin.auth.installSession(session)
        query("  ").use { assertEquals(0, it.count) }
    }

    @Test
    fun `query goes through the installed source and maps playlists and tracks`() {
        app.jellyfin.auth.installSession(session)
        val seen = mutableListOf<LibraryFilter.ItemsQuery>()
        MusicSources.install(object : MusicSource by originalSource {
            override val id = "search-test"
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
                    parents += url.queryParameter("ParentId")
                    return MockResponse().setBody(
                        """{"Items":[{"Id":"alb-1","Name":"Visible","Type":"MusicAlbum"}],"TotalRecordCount":1,"StartIndex":0}"""
                    )
                }
            }
            MusicSources.install(app.container.source)
            app.jellyfin.auth.installSession(session.copy(serverUrl = server.url("/").toString()))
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
}
