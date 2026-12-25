package io.longday.openaction.ui.main

/** Main-thread state. A request is valid for one binding only, including its loss callback. */
internal class CameraNetwork {
    enum class Status { CONNECTED, RECONNECTING, DISCONNECTED }
    class Request {
        internal var radioReady = false
        internal var awaitingBle = false
    }
    val downloads = DownloadRecovery(this)

    var status = Status.DISCONNECTED
        private set
    @Volatile var request: Request? = null
        private set
    private var attempts = 0
    val connected get() = status == Status.CONNECTED

    fun begin(): Request {
        status = Status.RECONNECTING
        return Request().also { request = it }
    }

    fun bleRestored(owner: Request): Boolean {
        if (owner !== request || !owner.awaitingBle) return false
        owner.awaitingBle = false
        return true
    }

    fun radioReady(owner: Request, enabled: Boolean): Boolean {
        if (!enabled || owner !== request || owner.awaitingBle || owner.radioReady || status != Status.RECONNECTING) return false
        owner.radioReady = true
        return true
    }

    fun radioTimeout(owner: Request): Boolean = !owner.radioReady && failed(owner)

    fun bound(owner: Request): Boolean {
        if (request !== owner || status != Status.RECONNECTING) return false
        status = Status.CONNECTED
        return true
    }

    fun failed(owner: Request): Boolean {
        if (request !== owner || status != Status.RECONNECTING) return false
        status = Status.DISCONNECTED
        return true
    }

    fun lost(owner: Request): Request? {
        // onLost can also arrive while the replacement datalink is still registering.
        if (request !== owner || !(connected || (status == Status.RECONNECTING && owner.radioReady))) return null
        return recover()
    }

    /** BLE loss can precede or supersede Android's Wi-Fi loss callback. Keep the same downloads. */
    fun bleLost(): Request? {
        if (request == null || !downloads.tracking) return null
        return recover()?.also { it.awaitingBle = true }
    }

    private fun recover(): Request? {
        status = Status.DISCONNECTED
        if (attempts >= 3) return null
        attempts++
        return begin()
    }

    fun retry(): Request? = if (request != null && status == Status.DISCONNECTED) begin() else null

    fun close() {
        status = Status.DISCONNECTED
        request = null
    }
}
