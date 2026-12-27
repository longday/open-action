package io.longday.openaction.core

import android.hardware.usb.UsbConstants

/** Android class descriptors are hints, never proof of a working reader or even mounted storage. */
internal class UsbAccess<T : Any> {
    enum class Status {
        NO_HOST, DETACHED, MULTIPLE, UNSUPPORTED, ASK, WAITING, DENIED, AUTHORIZED;

        val attached get() = this != NO_HOST && this != DETACHED
        val canAsk get() = this == ASK || this == DENIED
    }

    class Attachment<T>(val device: T, val classes: Set<Int>) {
        val recognizable = UsbConstants.USB_CLASS_STILL_IMAGE in classes ||
            UsbConstants.USB_CLASS_MASS_STORAGE in classes
    }

    var attachment: Attachment<T>? = null
        private set
    var status = Status.DETACHED
        private set
    var pending: Long? = null
        private set

    fun discover(host: Boolean, devices: Collection<T>, classes: (T) -> Set<Int>, permitted: (T) -> Boolean) {
        val device = if (host) devices.singleOrNull() else null
        val current = device?.let { Attachment(it, classes(it)) }
        if (attachment?.device != current?.device || attachment?.classes != current?.classes) {
            detach()
            attachment = current
        }
        status = when {
            !host -> Status.NO_HOST
            devices.isEmpty() -> Status.DETACHED
            current == null -> Status.MULTIPLE
            !current.recognizable -> Status.UNSUPPORTED
            permitted(current.device) -> Status.AUTHORIZED
            pending != null -> Status.WAITING
            status == Status.DENIED -> Status.DENIED
            else -> Status.ASK
        }
        if (status != Status.WAITING) pending = null
    }

    fun request(selected: Attachment<T>, token: Long): Boolean {
        if (attachment !== selected || !status.canAsk) return false
        pending = token
        status = Status.WAITING
        return true
    }

    // Re-enumerate and check hasPermission first. A callback by itself cannot grant access.
    fun result(token: Long) {
        if (pending != token) return
        pending = null
        status = Status.DENIED
    }

    fun detach() {
        pending = null
        attachment = null
        status = Status.DETACHED
    }
}
