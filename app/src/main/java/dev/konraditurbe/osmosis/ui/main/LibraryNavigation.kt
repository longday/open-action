package dev.konraditurbe.osmosis.ui.main

/** A service selection is not a navigation request. Never route a pending tap to the old peer. */
internal class LibraryNavigation {
    enum class Page { LIBRARY, SETTINGS, REMOTE }

    var page = Page.LIBRARY
        private set
    var requested: String? = null
        private set

    fun home() {
        requested = null
        page = Page.LIBRARY
    }

    fun settings() {
        requested = null
        page = Page.SETTINGS
    }

    fun remote(address: String) {
        requested = address
        page = Page.LIBRARY
    }

    fun selectionChanged(selected: String?) {
        val address = requested ?: return
        if (address.equals(selected, ignoreCase = true)) page = Page.REMOTE
        else if (page == Page.REMOTE) home()
    }

    fun restore(showSettings: Boolean, address: String?, selected: String?) {
        if (showSettings) settings()
        else if (address != null && address.equals(selected, ignoreCase = true)) {
            remote(address)
            selectionChanged(selected)
        }
    }
}
