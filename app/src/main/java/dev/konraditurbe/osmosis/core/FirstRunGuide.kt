package dev.konraditurbe.osmosis.core

internal object FirstRunGuide {
    // This is a first-use offer, not an upgrade tour. Higher stored versions are also dismissed.
    const val VERSION = 1

    fun showOffer(seen: Int, savedCameras: Boolean, foregroundDashboard: Boolean,
        specialLaunch: Boolean, alreadyWorking: Boolean): Boolean =
        seen < VERSION && !savedCameras && foregroundDashboard && !specialLaunch && !alreadyWorking
}
