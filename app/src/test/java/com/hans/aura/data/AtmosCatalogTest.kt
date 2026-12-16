package com.hans.aura.data

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AtmosCatalogTest {
    private lateinit var catalog: AtmosCatalog

    @Before
    fun setUp() {
        Prefs.init(ApplicationProvider.getApplicationContext())
        Prefs.hiddenLibraries = emptySet()
        catalog = AtmosCatalog()
    }

    @After
    fun tearDown() {
        catalog.clear()
    }

    @Test
    fun `concurrent cold callers share one scan and cache empty success`() = runTest {
        val response = CompletableDeferred<ItemsResponse>()
        val started = CompletableDeferred<Unit>()
        var queries = 0
        val api = object : JellyfinApi by FakeJellyfinApi() {
            override suspend fun getItems(
                userId: String,
                includeItemTypes: String?,
                excludeItemTypes: String?,
                genres: String?,
                filters: String?,
                enableUserData: Boolean,
                recursive: Boolean,
                parentId: String?,
                artistIds: String?,
                albumArtistIds: String?,
                searchTerm: String?,
                ids: String?,
                sortBy: String,
                sortOrder: String,
                limit: Int,
                startIndex: Int,
                fields: String,
                imageTypeLimit: Int,
                nameStartsWithOrGreater: String?
            ): ItemsResponse {
                queries++
                started.complete(Unit)
                return response.await()
            }
        }
        val first = async(start = CoroutineStart.UNDISPATCHED) { catalog.catalog(api, "user") }
        val second = async(start = CoroutineStart.UNDISPATCHED) { catalog.catalog(api, "user") }
        started.await()
        assertEquals(1, queries)
        response.complete(ItemsResponse())
        assertEquals(AtmosCatalog.Catalog(), first.await())
        assertEquals(first.await(), second.await())
        assertEquals(first.await(), catalog.catalog(api, "user"))
        assertEquals(1, queries)
    }

    @Test
    fun `cached lookup does not wait for another user scan`() = runTest {
        val cached = catalog.catalog(FakeJellyfinApi(), "cached")
        val response = CompletableDeferred<ItemsResponse>()
        val api = object : JellyfinApi by FakeJellyfinApi() {
            override suspend fun getItems(
                userId: String,
                includeItemTypes: String?,
                excludeItemTypes: String?,
                genres: String?,
                filters: String?,
                enableUserData: Boolean,
                recursive: Boolean,
                parentId: String?,
                artistIds: String?,
                albumArtistIds: String?,
                searchTerm: String?,
                ids: String?,
                sortBy: String,
                sortOrder: String,
                limit: Int,
                startIndex: Int,
                fields: String,
                imageTypeLimit: Int,
                nameStartsWithOrGreater: String?
            ): ItemsResponse {
                return response.await()
            }
        }
        val pending = async(start = CoroutineStart.UNDISPATCHED) { catalog.catalog(api, "other") }
        assertEquals(cached, catalog.catalog(api, "cached"))
        pending.cancel()
    }

    @Test
    fun `failed scan is not cached and can be retried`() = runTest {
        val failing = FakeJellyfinApi(failingParents = setOf(null))
        val result = runCatching { catalog.catalog(failing, "user") }
        org.junit.Assert.assertTrue(result.isFailure)
        assertEquals(0, catalog.size)
        assertEquals(AtmosCatalog.Catalog(), catalog.catalog(FakeJellyfinApi(), "user"))
        assertEquals(1, catalog.size)
    }
}
