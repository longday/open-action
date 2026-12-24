package io.longday.openaction.ui.main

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
        if (matchesRemote(address)) return
        requested = address
        page = Page.LIBRARY
    }

    fun selectionChanged(selected: String?) {
        val address = requested ?: return
        if (address.equals(selected, ignoreCase = true)) page = Page.REMOTE
    }

    val remoteAddress get() = requested.takeIf { page == Page.REMOTE }

    fun matchesRemote(address: String?) = address != null && address.equals(remoteAddress, ignoreCase = true)

    fun watchTargets(enabled: Set<String>): Set<String> = when {
        page == Page.LIBRARY && requested == null -> enabled
        page == Page.REMOTE -> enabled.filterTo(mutableSetOf(), ::matchesRemote)
        else -> emptySet()
    }

    fun restore(showSettings: Boolean, address: String?) {
        if (showSettings) settings()
        else if (address != null) {
            requested = address
            page = Page.REMOTE
        }
    }
}
