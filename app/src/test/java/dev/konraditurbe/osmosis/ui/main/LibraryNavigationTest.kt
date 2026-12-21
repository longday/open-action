package dev.konraditurbe.osmosis.ui.main

import dev.konraditurbe.osmosis.ui.main.LibraryNavigation.Page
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

    @Test fun replacingOrLosingAPeerCannotExposeTheWrongRemote() {
        val nav = LibraryNavigation()
        nav.remote("A")
        nav.remote("B")
        nav.selectionChanged("A")
        assertEquals(Page.LIBRARY, nav.page)
        nav.selectionChanged("B")
        nav.selectionChanged("A")
        assertEquals(Page.LIBRARY, nav.page)
        assertNull(nav.requested)
    }

    @Test fun recreationRestoresOnlyTheVisibleDestinationAndMatchingPeer() {
        val nav = LibraryNavigation()
        nav.restore(false, "A", "B")
        assertEquals(Page.LIBRARY, nav.page)
        nav.restore(false, "A", "A")
        assertEquals(Page.REMOTE, nav.page)
        nav.selectionChanged(null)
        assertEquals(Page.LIBRARY, nav.page)
        nav.restore(true, null, "B")
        nav.selectionChanged("B")
        assertEquals(Page.SETTINGS, nav.page)
    }
}
