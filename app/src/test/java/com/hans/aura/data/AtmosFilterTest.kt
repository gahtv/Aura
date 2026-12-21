package com.hans.aura.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * "Only show Atmos content" must hide the standard copy of a release and keep
 * everything that is not a track/album (an artist with both copies stays
 * reachable, a playlist must never lose items).
 */
class AtmosFilterTest {

    private val filter = AtmosFilter()
    private val atmosAlbum = Fixtures.album("album-atmos")
    private val flacAlbum = Fixtures.album("album-flac")
    private val atmosTrack = Fixtures.track("track-atmos")
    private val flacTrack = Fixtures.track("track-flac")
    private val artist = Fixtures.artist("artist-1")
    private val playlist = Fixtures.item("playlist-1", type = "Playlist", codec = "flac", profile = null)

    @Before
    fun setUp() {
        filter.setEnabled(false)
        filter.adopt(
            AtmosCatalog.Catalog(
                albumIds = setOf("album-atmos"),
                trackIds = setOf("track-atmos")
            )
        )
    }

    @Test
    fun `everything passes through when the filter is off`() {
        assertTrue(filter.keep(atmosAlbum.toDomainItem()!!))
        assertTrue(filter.keep(flacAlbum.toDomainItem()!!))
        assertTrue(filter.keep(atmosTrack.toDomainItem()!!))
        assertTrue(filter.keep(flacTrack.toDomainItem()!!))
    }

    @Test
    fun `albums outside the Atmos catalog are dropped`() {
        filter.setEnabled(true)
        assertTrue(filter.keep(atmosAlbum.toDomainItem()!!))
        assertFalse(filter.keep(flacAlbum.toDomainItem()!!))
    }

    @Test
    fun `tracks outside the Atmos track set are dropped`() {
        filter.setEnabled(true)
        assertTrue(filter.keep(atmosTrack.toDomainItem()!!))
        assertFalse(filter.keep(flacTrack.toDomainItem()!!))
    }

    @Test
    fun `artists and playlists are never filtered`() {
        filter.setEnabled(true)
        assertTrue("an artist with both copies must stay reachable", filter.keep(artist.toDomainItem()!!))
        assertTrue("filtering a playlist would hide its contents", filter.keep(playlist.toDomainItem()!!))
    }

    @Test
    fun `an empty catalog hides every album and track while on`() {
        filter.adopt(AtmosCatalog.Catalog())
        filter.setEnabled(true)
        assertFalse(filter.keep(atmosAlbum.toDomainItem()!!))
        assertFalse(filter.keep(atmosTrack.toDomainItem()!!))
        assertTrue(filter.keep(artist.toDomainItem()!!))
    }
}
