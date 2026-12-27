package io.longday.openaction.core

/** System approval identifies a candidate, never a saved or connected camera. */
internal class CameraAssociation(private val onSelected: (String) -> Unit) {
    companion object {
        fun supported(api: Int, feature: Boolean, service: Boolean) = api >= 26 && feature && service
    }

    var address: String? = null
        private set

    fun approve(result: String?): Boolean {
        address = result?.let(LaunchReconnect::address)
        return address != null
    }

    /** Only a fresh, matching camera advertisement can enter the ordinary pairing flow. */
    fun admit(hit: String, permitted: Boolean) {
        val selected = address ?: return
        if (!selected.equals(hit, ignoreCase = true)) return
        address = null
        if (permitted) onSelected(selected)
    }
}
