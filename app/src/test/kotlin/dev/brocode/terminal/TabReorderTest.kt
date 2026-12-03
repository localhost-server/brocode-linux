package dev.brocode.terminal

import org.junit.Assert.assertEquals
import org.junit.Test

class TabReorderTest {
    @Test
    fun movesTabRightAndLeft() {
        val tabs = listOf("Tab1", "Tab2", "Tab3", "Tab4")
        assertEquals(listOf("Tab2", "Tab1", "Tab3", "Tab4"), reorderList(tabs, 0, 1))
        assertEquals(listOf("Tab2", "Tab3", "Tab4", "Tab1"), reorderList(tabs, 0, 3))
        assertEquals(listOf("Tab4", "Tab1", "Tab2", "Tab3"), reorderList(tabs, 3, 0))
        assertEquals(listOf("Tab1", "Tab3", "Tab2", "Tab4"), reorderList(tabs, 2, 1))
    }

    @Test
    fun noOpForSameOrInvalidIndices() {
        val tabs = listOf("Tab1", "Tab2")
        assertEquals(tabs, reorderList(tabs, 0, 0))
        assertEquals(tabs, reorderList(tabs, -1, 1))
        assertEquals(tabs, reorderList(tabs, 0, 5))
        assertEquals(listOf("Tab1"), reorderList(listOf("Tab1"), 0, 0))
        assertEquals(emptyList<String>(), reorderList(emptyList<String>(), 0, 0))
    }
}
