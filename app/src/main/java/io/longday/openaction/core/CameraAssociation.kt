package io.longday.openaction.core

/** System approval identifies a candidate, never a saved or connected camera. */
internal class CameraAssociation(private val onSelected: (String) -> Unit) {
    companion object {
        fun supported(api: Int, feature: Boolean, service: Boolean) = api >= 26 && feature && service

        /** Only app-scoped records with a matching Bluetooth identity can be removed. */
        fun <T> removeMatching(
            address: String,
            associations: () -> List<T>,
            addressOf: (T) -> String?,
            remove: (T) -> Unit,
        ): Boolean {
            val target = LaunchReconnect.address(address) ?: return false
            var success = true
            try {
                for (record in associations()) {
                    if (!target.equals(addressOf(record), ignoreCase = true)) continue
                    try {
                        remove(record)
                    } catch (_: IllegalArgumentException) {
                        // An association may have disappeared since the snapshot was read.
                        success = false
                    }
                }
            } catch (_: SecurityException) {
                return false
            } catch (_: UnsupportedOperationException) {
                return false
            } catch (_: IllegalStateException) {
                return false
            }
            return success
        }
    }

    // The chooser can still be outstanding when a saved row is forgotten.
    private val forgotten = mutableSetOf<String>()

    fun forget(address: String) {
        LaunchReconnect.address(address)?.let(forgotten::add)
    }

    var address: String? = null
        private set

    fun approve(result: String?): Boolean {
        address = result?.let(LaunchReconnect::address)?.takeUnless { it in forgotten }
        return address != null
    }

    /** Only a fresh, matching camera advertisement can enter the ordinary pairing flow. */
    fun admit(hit: String, permitted: Boolean) {
        val selected = address ?: return
        if (!selected.equals(hit, ignoreCase = true)) return
        address = null
        if (permitted && selected !in forgotten) onSelected(selected)
    }
}
