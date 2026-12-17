package com.hans.aura.ui.library

import com.hans.aura.ui.common.Dpad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryGridFocusTest {
    @Test
    fun emptyLetterPickDoesNotFocusLaterRefresh() {
        val pick = ViewportFocus(1 to "old", "letter:B", 10, fromLetters = true)
        assertTrue(pick.isFinished(1 to "old", 10, loading = false, first = null))
        assertFalse(pick.copy(viewport = 2 to "old").isFinished(2 to "old", 10, loading = false, first = "item:B"))
    }

    @Test
    fun changedQueryOrUserMovementCancelsLoadingLetterPick() {
        val pick = ViewportFocus(1 to "old", "letter:B", 10, fromLetters = true)
        assertFalse(pick.isFinished(1 to "old", 10, loading = true, first = null))
        assertTrue(pick.isFinished(1 to "other", 10, loading = false, first = "item:B"))
        assertTrue(pick.isFinished(1 to "old", 11, loading = false, first = "item:B"))
    }

    @Test
    fun gridEdgesClampWithoutWrappingAndRemovalUsesNearestPeer() {
        val graph = BrowseGraph(
            headers = listOf(listOf("tab"), listOf("atmos", "title", "az"), listOf("letter:All")),
            content = listOf(listOf("a", "b", "c", "d", "e"), listOf("f", "g")),
            entry = "a",
            rail = true
        )
        assertTrue(graph.isRailEdge("a"))
        assertFalse(graph.isRailEdge("letter:All"))
        assertNull(graph.neighbor("e", Dpad.Right))
        assertEquals("g", graph.neighbor("e", Dpad.Down))
        assertEquals("b", graph.neighbor("g", Dpad.Up))
        assertEquals("letter:All", graph.neighbor("c", Dpad.Up))
        assertEquals(listOf("g", "a", "letter:All"), graph.candidates("gone", 15))
    }
}
