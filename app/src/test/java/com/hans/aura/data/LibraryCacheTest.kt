package com.hans.aura.data

import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.ConcurrentHashMap
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Covers the 24h TTL, the library-selection key suffix (the same list must never
 * be served under a different hidden-set), and the family eviction the
 * favourite toggle relies on.
 */
@RunWith(RobolectricTestRunner::class)
class LibraryCacheTest {

    private val items = listOf(Fixtures.item("a"), Fixtures.item("b"))
    private lateinit var cache: LibraryCache
    private lateinit var paged: PagedLibrary

    @Before
    fun setUp() {
        Prefs.init(ApplicationProvider.getApplicationContext())
        Prefs.knownLibraries = Fixtures.allLibraries
        Prefs.hiddenLibraries = emptySet()
        cache = LibraryCache()
        paged = PagedLibrary()
        cache.init(ApplicationProvider.getApplicationContext())
    }

    @After
    fun tearDown() {
        Prefs.hiddenLibraries = emptySet()
        cache.clear()
        paged.clear()
    }

    // ---- TTL ---------------------------------------------------------------

    @Test
    fun `fresh entry is served`() {
        cache.put("Tracks", items)
        assertEquals(items, cache.peek("Tracks"))
    }

    @Test
    fun `unknown key misses`() {
        assertNull(cache.peek("never-stored"))
    }

    @Test
    fun `entry older than the TTL misses`() {
        cache.put("Tracks", items)
        // The clock has no seam, so age the stored entry by reflection instead
        // of sleeping for a day.
        ageEntry("Tracks", 25L * 60 * 60 * 1000)

        assertNull("a >24h old entry must be refetched", cache.peek("Tracks"))
    }

    @Test
    fun `entry just inside the TTL still hits`() {
        cache.put("Tracks", items)
        ageEntry("Tracks", 23L * 60 * 60 * 1000)

        assertEquals(items, cache.peek("Tracks"))
    }

    @Test
    fun `evict drops one key only`() {
        cache.put("a", items)
        cache.put("b", items)

        cache.evict("a")

        assertNull(cache.peek("a"))
        assertNotNull(cache.peek("b"))
    }

    // ---- evictWhere --------------------------------------------------------

    @Test
    fun `evictWhere drops a whole family of keys`() {
        cache.put("Tracks|SortName|asc|0", items)
        cache.put("Tracks|DateCreated|desc|0", items)
        cache.put("Albums|SortName|asc|0", items)

        cache.evictWhere { it.startsWith("Tracks") }

        assertNull(cache.peek("Tracks|SortName|asc|0"))
        assertNull(cache.peek("Tracks|DateCreated|desc|0"))
        assertNotNull("other families must survive", cache.peek("Albums|SortName|asc|0"))
    }

    @Test
    fun `PagedLibrary evictWhere drops a whole family of keys`() {
        paged.put("Tracks|SortName|asc", items, total = 400)
        paged.put("Albums|SortName|asc", items, total = 10)

        paged.evictWhere { it.startsWith("Tracks") }

        assertNull(paged.get("Tracks|SortName|asc"))
        assertEquals(10, paged.get("Albums|SortName|asc")?.total)
    }

    @Test
    fun `PagedLibrary keeps the accumulated total`() {
        paged.put("Albums", items, total = 365)
        val page = paged.get("Albums")
        assertEquals(365, page?.total)
        assertEquals(items, page?.items)
    }

    // ---- library-selection isolation --------------------------------------

    @Test
    fun `cache entries are isolated per hidden library set`() {
        cache.put("Tracks", items)
        assertEquals(items, cache.peek("Tracks"))

        Prefs.hiddenLibraries = setOf("lib-atmos")
        assertNull("must not serve the unfiltered list", cache.peek("Tracks"))

        val filtered = listOf(Fixtures.item("only-atmos-survivor"))
        cache.put("Tracks", filtered)
        assertEquals(filtered, cache.peek("Tracks"))

        // Back to "nothing hidden": the original list is still there, untouched.
        Prefs.hiddenLibraries = emptySet()
        assertEquals(items, cache.peek("Tracks"))
    }

    @Test
    fun `paged lists are isolated per hidden library set`() {
        paged.put("Tracks", items, total = 2)

        Prefs.hiddenLibraries = setOf("lib-movies")
        assertNull(paged.get("Tracks"))

        paged.put("Tracks", emptyList(), total = 0)
        assertEquals(0, paged.get("Tracks")?.total)

        Prefs.hiddenLibraries = emptySet()
        assertEquals(2, paged.get("Tracks")?.total)
    }

    @Test
    fun `clear wipes lists but keeps the freshness stamps`() {
        cache.put("Tracks", items)
        cache.markManualRefresh()
        val manualAt = cache.lastManualRefreshAtMs
        assertTrue(manualAt > 0)

        cache.clear()

        assertEquals(0, cache.size)
        assertEquals(manualAt, cache.lastManualRefreshAtMs)
    }

    @Test
    fun `init restores persisted stamps`() {
        cache.markManualRefresh()
        val manualAt = cache.lastManualRefreshAtMs
        val loadedAt = cache.lastLoadedAtMs

        cache.init(ApplicationProvider.getApplicationContext())

        assertEquals(manualAt, cache.lastManualRefreshAtMs)
        assertEquals(loadedAt, cache.lastLoadedAtMs)
    }

    // ---- helpers -----------------------------------------------------------

    /**
     * Re-writes the cache entry under [key] with a `savedAtMs` [ageMs] in the
     * past. The store and its Entry are private on purpose (callers must not
     * reach into them), so the test pokes at them deliberately.
     */
    @Suppress("UNCHECKED_CAST")
    private fun ageEntry(key: String, ageMs: Long) {
        val storeField = LibraryCache::class.java.getDeclaredField("store")
        storeField.isAccessible = true
        val store = storeField.get(cache) as ConcurrentHashMap<String, Any>

        val entryClass = Class.forName("com.hans.aura.data.LibraryCache\$Entry")
        val ctor = entryClass.getDeclaredConstructor(Long::class.java, List::class.java)
        ctor.isAccessible = true

        val fullKey = key + LibraryFilter.cacheSuffix()
        if (!store.containsKey(fullKey)) error("no cached entry for $fullKey")
        store[fullKey] = ctor.newInstance(System.currentTimeMillis() - ageMs, items)
    }
}
