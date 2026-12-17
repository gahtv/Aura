package com.hans.aura.ui.home

import com.hans.aura.model.Album
import com.hans.aura.ui.common.Dpad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomeFocusGraphTest {
    private val duplicate = Album("album", "Album")
    private val quick = HomeRow("quickAccess", "quickAccess", List(6) { duplicate }, false) { _, _ -> }
    private val status = HomeRow("partialError", "error", null, true) { _, _ -> }
    private val shelf = HomeRow("shelf_recent_albums", "shelf", List(3) { duplicate }, false) { _, _ -> }
    private val empty = HomeRow("shelf_atmos", "shelf", emptyList(), false) { _, _ -> }

    @Test
    fun clampsAcrossRaggedQuickAccessLanesAndSkipsEmptyShelves() {
        val graph = HomeFocusGraph(homeFocusSlots(listOf(status, quick, empty, shelf)))
        val (retry, topLeft, _, _, topRight) = graph.slots
        val bottomRight = graph.slots[6]
        val shelfRight = graph.slots.last()
        assertEquals(topLeft, graph.edge(retry, Dpad.Down))
        assertEquals(retry, graph.edge(topRight, Dpad.Up))
        assertEquals(bottomRight, graph.edge(topRight, Dpad.Down))
        assertEquals(graph.slots[8], graph.edge(bottomRight, Dpad.Down))
        assertNull(graph.edge(topRight, Dpad.Right))
        assertNull(graph.edge(bottomRight, Dpad.Right))
        assertNull(graph.edge(shelfRight, Dpad.Right))
        assertNull(graph.edge(shelfRight, Dpad.Down))
    }

    @Test
    fun sameItemKeysStayDistinctAndRemovalFallsBackToNearestPeer() {
        val graph = HomeFocusGraph(homeFocusSlots(listOf(quick, shelf)))
        val remembered = graph.slots.last()
        assertNotEquals(graph.slots.first().key, remembered.key)
        assertEquals(9, graph.slots.map { it.key }.distinct().size)
        assertEquals(remembered, graph.candidates(remembered.key, remembered.row, remembered.itemIndex).first())
        val shortened = HomeFocusGraph(homeFocusSlots(listOf(quick, shelf.copy(items = listOf(duplicate, duplicate)))))
        assertEquals(shortened.slots.last(),
            shortened.candidates(remembered.key, remembered.row, remembered.itemIndex).first())
        assertEquals(graph.slots.first(), graph.candidates("removed", "removedShelf", 0).first())
    }
}
