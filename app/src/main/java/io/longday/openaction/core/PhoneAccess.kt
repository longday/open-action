package io.longday.openaction.core

/** What the phone has to allow so that the camera connects and gets the location with the phone locked. */
internal enum class PhoneAccess {
    BLUETOOTH, LOCATION, NOTIFICATIONS, BATTERY,
    /** Xiaomi's own limits. */
    AUTOSTART, SAVER;

    companion object {
        /**
         * What to ask for on the main screen. A null [states] value means that the phone does not tell: ask until
         * the owner has [opened] that setting. What the owner [declined] is not asked for again.
         */
        fun toAsk(states: Map<PhoneAccess, Boolean?>, opened: Set<String>, declined: Set<String>): List<PhoneAccess> =
            states.filter { (access, allowed) ->
                access.name !in declined && (allowed == false || allowed == null && access.name !in opened)
            }.keys.toList()
    }
}
