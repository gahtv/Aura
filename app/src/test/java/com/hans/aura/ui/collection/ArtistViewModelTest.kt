package com.hans.aura.ui.collection

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.AtmosFilter
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import com.hans.aura.ui.common.UiText
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ArtistViewModelTest {
    private val store = ViewModelStore()
    private lateinit var app: AuraApp

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = ApplicationProvider.getApplicationContext()
        app.container.session.libraryCache.clear()
        app.container.atmosFilter.setEnabled(false)
    }

    @After
    fun tearDown() {
        store.clear()
        MusicSources.reset()
        app.container.atmosFilter.setEnabled(false)
        app.container.session.libraryCache.clear()
        Dispatchers.resetMain()
    }

    @Test
    fun `failed albums still load popular tracks`() = runBlocking {
        installSource(
            similar = listOf(JellyfinItem(id = "similar", name = "Similar", type = "MusicArtist")),
            albums = { throw IOException("albums offline") },
            topTracks = { listOf(JellyfinItem(id = "track", name = "Popular", type = "Audio")) }
        )
        val model = model()
        val done = withTimeout(5_000) {
            model.state.first { it.topTracks != null && !it.contentLoading }
        }

        assertNull(done.error)
        assertEquals(listOf("Popular"), done.visibleTopTracks.map { it.name })
        assertEquals(listOf("similar"), done.similar?.map { it.id })
        assertNull(done.topTracksError)
        assertNull(done.similarError)
        assertEquals(UiText.Raw("albums offline"), done.albumsError)
        assertTrue(done.hasContent)
    }

    @Test
    fun `failed albums with atmos-hidden tracks surface error`() = runBlocking {
        app.container.atmosFilter.setEnabled(true)
        try {
            installSource(
                similar = emptyList(),
                albums = { throw IOException("albums offline") },
                topTracks = { listOf(JellyfinItem(id = "track", name = "Popular", type = "Audio")) }
            )
            val model = model()
            val done = withTimeout(5_000) {
                model.state.first { it.error != null && it.topTracks != null && !it.contentLoading }
            }

            assertEquals(UiText.Raw("albums offline"), done.error)
            assertEquals(UiText.Raw("albums offline"), done.albumsError)
            assertEquals(listOf("Popular"), done.topTracks?.map { it.name })
            assertTrue(done.visibleTopTracks.isEmpty())
            assertFalse(done.hasContent)
        } finally {
            app.container.atmosFilter.setEnabled(false)
        }
    }

    @Test
    fun `all failing sections surface error when nothing loaded`() = runBlocking {
        installSource(
            similar = emptyList(),
            albums = { throw IOException("albums offline") },
            topTracks = { throw IOException("tracks offline") }
        )
        val model = model()
        val done = withTimeout(5_000) {
            model.state.first { it.error != null && !it.contentLoading }
        }

        assertEquals(UiText.Raw("albums offline"), done.error)
        assertEquals(UiText.Raw("albums offline"), done.albumsError)
        assertEquals(UiText.Raw("tracks offline"), done.topTracksError)
    }

    @Test
    fun `empty albums are omitted from tabs and popular becomes default`() {
        val tabs = artistAvailableTabs(
            visibleAlbums = emptyList<Any>(),
            visibleTracks = listOf("track"),
            similarArtists = emptyList<Any>(),
            albumsError = null,
            topTracksError = null,
            similarError = null
        )

        assertFalse(ArtistTab.DISCOGRAPHY in tabs)
        assertEquals(ArtistTab.POPULAR, tabs.first())
    }

    @Test
    fun `active tab error prefers the selected section`() {
        assertEquals(
            "albums offline",
            activeArtistTabError(
                tab = ArtistTab.DISCOGRAPHY,
                albumsError = "albums offline",
                topTracksError = "tracks offline",
                similarError = null,
                fallbackError = "albums offline"
            )
        )
        assertEquals(
            "tracks offline",
            activeArtistTabError(
                tab = ArtistTab.POPULAR,
                albumsError = "albums offline",
                topTracksError = "tracks offline",
                similarError = null,
                fallbackError = "albums offline"
            )
        )
    }

    private fun installSource(
        similar: List<JellyfinItem>,
        albums: () -> List<JellyfinItem>,
        topTracks: () -> List<JellyfinItem>
    ) {
        val source = MusicSources.current!!
        MusicSources.install(object : MusicSource by source {
            override suspend fun item(itemId: String): JellyfinItem? = null
            override suspend fun similarArtists(artistId: String, limit: Int): List<JellyfinItem> = similar
            override suspend fun artistAlbums(artistId: String, limit: Int): List<JellyfinItem> = albums()
            override suspend fun artistTopTracks(artistId: String, limit: Int): List<JellyfinItem> = topTracks()
            override suspend fun atmosAlbumIds(): Set<String> = emptySet()
        })
    }

    private fun model(): ArtistViewModel = ViewModelProvider(
        object : ViewModelStoreOwner { override val viewModelStore = store },
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                ArtistViewModel(app, "artist-1") as T
        }
    )[ArtistViewModel::class.java]
}
