package com.simplechat.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RootNavStateTest {
    @Test
    fun `search selection transitions keep key opening and reading coherent`() {
        var state = RootNavState().enterSearch(docked = true)
        assertTrue(state.searchActive)
        assertTrue(state.searchDocked)
        assertTrue(state.search is RootSearchState.Browsing)

        val opening = state.beginOpenSearchResult("hit-1")
        assertNotNull(opening)
        state = opening!!
        assertEquals("hit-1", state.selectedSearchResultKey)
        assertTrue(state.openingSearchResult)
        assertTrue(state.readingSearchResult)
        assertNull("打开中不接受重复点击", state.beginOpenSearchResult("hit-2"))

        val staleFinish = state.finishOpenSearchResult("hit-2")
        assertTrue(staleFinish.openingSearchResult)
        state = state.finishOpenSearchResult("hit-1")
        assertFalse(state.openingSearchResult)
        assertTrue(state.readingSearchResult)

        state = state.onSearchQueryChanged()
        assertTrue(state.searchActive)
        assertNull(state.selectedSearchResultKey)
        assertFalse(state.readingSearchResult)
    }

    @Test
    fun `exit search restores docked sidebar and resets search state`() {
        val state = RootNavState(wideSidebarVisible = false).enterSearch(docked = true)
        val exited = state.exitSearch()
        assertEquals(RootSearchState.Closed, exited.search)
        assertTrue(exited.wideSidebarVisible)
        assertFalse(exited.searchActive)

        val floating = RootNavState(wideSidebarVisible = false).enterSearch(docked = false).exitSearch()
        assertFalse(floating.wideSidebarVisible)
    }

    @Test
    fun `route and sidebar changes are immutable copies`() {
        val original = RootNavState()
        val changed = original.withRoute(Route.SETTINGS).toggleWideSidebar()
        assertEquals(Route.CHAT, original.route)
        assertTrue(original.wideSidebarVisible)
        assertEquals(Route.SETTINGS, changed.route)
        assertFalse(changed.wideSidebarVisible)
    }
}
