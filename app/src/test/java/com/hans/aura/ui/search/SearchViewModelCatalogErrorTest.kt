package com.hans.aura.ui.search

import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.AtmosCatalog
import com.hans.aura.data.CatalogHit
import com.hans.aura.data.ItemsResponse
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.LibraryRef
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import com.hans.aura.data.PagedLibrary
import com.hans.aura.ui.common.UiText
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SearchViewModelCatalogErrorTest {

    private lateinit var app: AuraApp

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        app = ApplicationProvider.getApplicationContext()
        MusicSources.reset()
    }

    @After
    fun tearDown() {
        MusicSources.reset()
        Dispatchers.resetMain()
    }

    @Test
    fun `catalogSearch failure surfaces error state instead of silent empty`() = runBlocking {
        var shouldFail = true
        val fakeSource = object : MusicSource {
            override val id: String = "fake-catalog"
            override val displayName: String = "Fake Catalog"
            override val supportsCatalogImport: Boolean = true
            override fun streamUri(itemId: String, container: String?, serverUrl: String?) = ""
            override suspend fun cached(prefix: String): List<JellyfinItem>? = null
            override fun cache(prefix: String, items: List<JellyfinItem>) {}
            override suspend fun browse(query: LibraryFilter.ItemsQuery, cachePrefix: String?): ItemsResponse = ItemsResponse()
            override fun cachedPage(key: String): PagedLibrary.Page? = null
            override fun storePage(key: String, items: List<JellyfinItem>, total: Int, requiresRefresh: Boolean) {}
            override suspend fun item(itemId: String): JellyfinItem? = null
            override suspend fun artistAlbums(artistId: String, limit: Int): List<JellyfinItem> = emptyList()
            override suspend fun artistTopTracks(artistId: String, limit: Int): List<JellyfinItem> = emptyList()
            override suspend fun similarArtists(artistId: String, limit: Int): List<JellyfinItem> = emptyList()
            override suspend fun search(term: String, limit: Int): ItemsResponse = ItemsResponse()
            override suspend fun genres(): List<JellyfinItem> = emptyList()
            override suspend fun atmosAlbums(
                sortBy: String, desc: Boolean, favoritesOnly: Boolean, startIndex: Int, limit: Int
            ): ItemsResponse = ItemsResponse()
            override suspend fun atmosTracks(
                sortBy: String, desc: Boolean, favoritesOnly: Boolean, startIndex: Int, limit: Int
            ): ItemsResponse = ItemsResponse()
            override suspend fun atmosAlbumIds(): Set<String> = emptySet()
            override suspend fun atmosCatalog(): AtmosCatalog.Catalog = AtmosCatalog.Catalog()
            override suspend fun catalogSearch(term: String): List<CatalogHit> {
                if (shouldFail) throw IOException("catalog offline")
                return listOf(CatalogHit(id = "c1", title = "Abbey Road", artist = "The Beatles"))
            }
            override suspend fun refreshLibraryList(): List<LibraryRef> = emptyList()
            override fun knownLibraries(): List<LibraryRef> = emptyList()
            override suspend fun refreshAll() {}
            override fun clearCaches() {}
        }
        MusicSources.install(fakeSource)

        val vm = SearchViewModel(app)
        vm.onQueryChange("abbey")
        vm.submit()

        val failed = withTimeout(5_000) {
            vm.state.first { !it.searching && !it.catalog.loading && it.catalog.error != null }
        }
        assertEquals(UiText.Raw("catalog offline"), failed.catalog.error)
        assertTrue(failed.catalog.hits.isEmpty())

        shouldFail = false
        vm.retry()
        val recovered = withTimeout(5_000) {
            vm.state.first { !it.searching && !it.catalog.loading && it.catalog.hits.isNotEmpty() }
        }
        assertNull(recovered.catalog.error)
        assertEquals(1, recovered.catalog.hits.size)
    }
}
