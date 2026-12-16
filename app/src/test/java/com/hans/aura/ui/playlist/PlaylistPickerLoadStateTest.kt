package com.hans.aura.ui.playlist

import com.hans.aura.model.Playlist
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PlaylistPickerLoadStateTest {

    @Test
    fun `loadPickerPlaylists returns Error on failure instead of empty list`() = runTest {
        val state = loadPickerPlaylists { throw IOException("timeout") }
        assertTrue(state is PlaylistPickerLoadState.Error)
        assertEquals("timeout", (state as PlaylistPickerLoadState.Error).message)
    }

    @Test
    fun `loadPickerPlaylists returns Loaded on success`() = runTest {
        val expected = listOf(Playlist(id = "p1", name = "Favorites", childCount = 3))
        val state = loadPickerPlaylists { expected }
        assertEquals(PlaylistPickerLoadState.Loaded(expected), state)
    }

    @Test
    fun `loadPickerPlaylists rethrows CancellationException`() = runTest {
        try {
            loadPickerPlaylists { throw CancellationException("cancelled") }
            fail("Expected CancellationException to propagate")
        } catch (_: CancellationException) {
            // expected
        }
    }
}
