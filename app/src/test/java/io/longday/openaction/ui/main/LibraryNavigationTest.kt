package io.longday.openaction.ui.main

import io.longday.openaction.ui.main.LibraryNavigation.Page
import org.junit.Assert.*
import org.junit.Test

class LibraryNavigationTest {
    @Test fun launchAndLateSelectionDoNotTakeOverTheLibrary() {
        val nav = LibraryNavigation()
        nav.selectionChanged("AA")
        assertEquals(Page.LIBRARY, nav.page)
        nav.remote("bb")
        nav.selectionChanged("AA")
        assertEquals(Page.LIBRARY, nav.page)
        nav.selectionChanged("BB")
        assertEquals(Page.REMOTE, nav.page)
        nav.home()
        nav.selectionChanged("BB")
        assertEquals(Page.LIBRARY, nav.page)
        assertNull(nav.requested)
    }

    @Test fun anotherPeerCannotTakeOverAnOpenRemote() {
        val nav = LibraryNavigation()
        nav.remote("A")
        nav.remote("B")
        nav.selectionChanged("A")
        assertEquals(Page.LIBRARY, nav.page)
        nav.selectionChanged("B")
        nav.selectionChanged("A")
        assertEquals(Page.REMOTE, nav.page)
        assertEquals("B", nav.requested)
        assertFalse(nav.matchesRemote("A"))
        assertTrue(nav.matchesRemote("b"))
    }

    @Test fun sleepAndRecreationKeepTheAddressUntilBack() {
        val nav = LibraryNavigation()
        nav.remote("A")
        nav.selectionChanged("A")
        nav.selectionChanged(null)
        assertEquals(Page.REMOTE, nav.page)
        assertEquals("A", nav.requested)
        assertFalse(nav.matchesRemote(null))
        val restored = LibraryNavigation()
        restored.restore(false, nav.requested)
        assertEquals(Page.REMOTE, restored.page)
        assertEquals(setOf("A"), restored.watchTargets(setOf("A", "B")))
        assertTrue(restored.watchTargets(setOf("B")).isEmpty())
        restored.selectionChanged("A")
        assertTrue(restored.matchesRemote("A"))
        restored.home()
        restored.selectionChanged("A")
        assertEquals(Page.LIBRARY, restored.page)
        assertEquals(setOf("A", "B"), restored.watchTargets(setOf("A", "B")))
    }

    @Test fun settingsAndPendingSelectionDoNotScan() {
        val nav = LibraryNavigation()
        nav.remote("B")
        assertTrue(nav.watchTargets(setOf("B")).isEmpty())
        nav.restore(true, null)
        assertTrue(nav.watchTargets(setOf("B")).isEmpty())
        nav.selectionChanged("B")
        assertEquals(Page.SETTINGS, nav.page)
    }
}
