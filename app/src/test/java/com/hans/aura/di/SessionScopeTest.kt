package com.hans.aura.di

import com.hans.aura.data.AtmosCatalog
import com.hans.aura.data.AtmosFilter
import com.hans.aura.data.FakeJellyfinApi
import com.hans.aura.data.ItemsResponse
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.LibraryRef
import com.hans.aura.data.LyricLine
import com.hans.aura.data.LyricsResult
import com.hans.aura.data.MediaSource
import com.hans.aura.data.MediaStream
import com.hans.aura.model.Album
import com.hans.aura.model.Track
import com.hans.aura.ui.library.SortMode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionScopeTest {

    @Test
    fun `reset clears all six stores and returns pre-clear counts`() = runTest {
        val scope = SessionScope()
        val item = JellyfinItem(id = "t1", name = "Track 1", type = "Audio")
        val track = Track(id = "t1", name = "Track 1", durationMs = 180_000L)
        val atmosApi = FakeJellyfinApi(
            itemsByParent = mapOf(
                null to listOf(
                    JellyfinItem(
                        id = "t1",
                        name = "Track 1",
                        type = "Audio",
                        albumId = "a1",
                        mediaSources = listOf(
                            MediaSource(
                                mediaStreams = listOf(
                                    MediaStream(codec = "eac3", profile = "Dolby Digital Plus + Dolby Atmos")
                                )
                            )
                        )
                    )
                )
            )
        )

        scope.libraryCache.put("home_new:u1", listOf(item))
        scope.libraryCache.put("genres:u1", listOf(item))
        scope.pagedLibrary.put("lib_tracks:u1:SortName:false", listOf(item), total = 1)
        scope.atmosCatalog.catalog(atmosApi, "u1")
        scope.favorites.adopt("t1", true)
        scope.artworkSeeds.put("https://example.test/cover.jpg", 0xFF112233.toInt())
        scope.lrclib.cachedLookup(track) { LyricsResult.Lyrics(listOf(LyricLine(1000L, "Hello", true))) }

        assertTrue(scope.favorites.isFavorite("t1"))
        assertEquals(1, scope.lrclib.size)

        val evicted = scope.reset()

        assertEquals(
            SessionScope.EvictedCounts(
                library = 2,
                paged = 1,
                atmos = 1,
                palette = 1,
                lrclib = 1
            ),
            evicted
        )
        assertEquals(0, scope.libraryCache.size)
        assertEquals(0, scope.pagedLibrary.size)
        assertEquals(0, scope.atmosCatalog.size)
        assertEquals(0, scope.artworkSeeds.size)
        assertEquals(0, scope.lrclib.size)
        assertNull(scope.libraryCache.peek("home_new:u1"))
        assertNull(scope.pagedLibrary.get("lib_tracks:u1:SortName:false"))
        assertFalse(scope.favorites.isFavorite("t1"))
        assertNull(scope.artworkSeeds.get("https://example.test/cover.jpg"))
        assertNull(scope.lrclib.cached("t1"))
    }

    @Test
    fun `reset clears library view prefs and resets LibraryFilter and AtmosFilter session state`() = runTest {
        val scope = SessionScope()
        scope.libraryViewPrefs.setSortMode("Albums", SortMode.RANDOM)
        scope.libraryViewPrefs.setAtmosOverride("Albums", true)
        assertEquals(SortMode.RANDOM, scope.libraryViewPrefs.sortMode("Albums", "Albums"))
        assertTrue(scope.libraryViewPrefs.atmosOverride("Albums"))

        val generationBefore = LibraryFilter.sessionGenerationSnapshot
        LibraryFilter.cursorStore.cursorPage(
            FakeJellyfinApi(),
            "u1",
            LibraryFilter.ItemsQuery(includeItemTypes = "Audio", limit = 10),
            listOf(LibraryRef("lib-music", "Music", "music"))
        ) { _, _, _ -> ItemsResponse() }
        assertEquals(1, LibraryFilter.cursorStore.size)
        scope.atmosFilter.adopt(AtmosCatalog.Catalog(albumIds = setOf("a1"), trackIds = setOf("t1")))

        scope.reset()

        assertEquals(SortMode.TITLE, scope.libraryViewPrefs.sortMode("Albums", "Albums"))
        assertFalse(scope.libraryViewPrefs.atmosOverride("Albums"))
        assertEquals(generationBefore + 1, LibraryFilter.sessionGenerationSnapshot)
        assertEquals(0, LibraryFilter.cursorStore.size)
        scope.atmosFilter.setEnabled(true)
        try {
            assertFalse(scope.atmosFilter.keep(Album(id = "a1", name = "A1")))
            assertFalse(scope.atmosFilter.keep(Track(id = "t1", name = "T1", durationMs = 1L)))
        } finally {
            scope.atmosFilter.setEnabled(false)
        }
    }

    @Test
    fun `separate SessionScope instances do not share mutable state`() = runTest {
        val scopeA = SessionScope()
        val scopeB = SessionScope()
        val itemA = JellyfinItem(id = "a", name = "A", type = "Audio")
        val itemB = JellyfinItem(id = "b", name = "B", type = "Audio")
        val trackA = Track(id = "a", name = "A", durationMs = 120_000L)
        val trackB = Track(id = "b", name = "B", durationMs = 120_000L)

        scopeA.libraryCache.put("k", listOf(itemA))
        scopeA.pagedLibrary.put("p", listOf(itemA), total = 1)
        scopeA.atmosCatalog.catalog(FakeJellyfinApi(), "uA")
        scopeA.favorites.adopt("a", true)
        scopeA.artworkSeeds.put("cover", 0xFFAA0000.toInt())
        scopeA.lrclib.cachedLookup(trackA) { LyricsResult.Instrumental }
        scopeA.libraryViewPrefs.setSortMode("Albums", SortMode.RANDOM)
        scopeA.libraryViewPrefs.setAtmosOverride("Albums", true)

        scopeB.libraryCache.put("k", listOf(itemB))
        scopeB.pagedLibrary.put("p", listOf(itemB), total = 1)
        scopeB.atmosCatalog.catalog(FakeJellyfinApi(), "uB")
        scopeB.favorites.adopt("b", true)
        scopeB.artworkSeeds.put("cover", 0xFF0000BB.toInt())
        scopeB.lrclib.cachedLookup(trackB) { LyricsResult.NotFound }
        scopeB.libraryViewPrefs.setSortMode("Albums", SortMode.PLAY_COUNT)
        scopeB.libraryViewPrefs.setAtmosOverride("Albums", false)

        scopeA.reset()

        assertEquals(listOf(itemB), scopeB.libraryCache.peek("k"))
        assertEquals(listOf(itemB), scopeB.pagedLibrary.get("p")?.items)
        assertEquals(1, scopeB.atmosCatalog.size)
        assertTrue(scopeB.favorites.isFavorite("b"))
        assertFalse(scopeB.favorites.isFavorite("a"))
        assertEquals(0xFF0000BB.toInt(), scopeB.artworkSeeds.get("cover"))
        assertEquals(LyricsResult.NotFound, scopeB.lrclib.cached("b"))
        assertNull(scopeB.lrclib.cached("a"))
        assertEquals(SortMode.PLAY_COUNT, scopeB.libraryViewPrefs.sortMode("Albums", "Albums"))
        assertFalse(scopeB.libraryViewPrefs.atmosOverride("Albums"))
    }
}
