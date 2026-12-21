package dev.konraditurbe.osmosis.ui.main

/** Main-thread state. A request is valid for one binding only, including its loss callback. */
internal class CameraNetwork {
    enum class Status { CONNECTED, RECONNECTING, DISCONNECTED }
    class Request {
        internal var radioReady = false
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

    fun radioReady(owner: Request, enabled: Boolean): Boolean {
        if (!enabled || owner !== request || owner.radioReady || status != Status.RECONNECTING) return false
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
