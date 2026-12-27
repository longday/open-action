package io.longday.openaction.core

/** Each start owns a distinct request, even when retrying the same address. */
internal class ScanRequests {
    class Request(
        val select: Boolean, val pick: String?, val files: String?, val afterStream: String?,
        val association: CameraAssociation?,
    ) {
        val target get() = files ?: association?.address

        fun <T> refresh(discovered: MutableMap<String, T>) {
            val address = target
            if (address != null) discovered.remove(address)
            else if (association == null) discovered.clear()
        }
    }
    enum class Gate { PERMISSION, BLUETOOTH, ASSOCIATION }

    var current: Request? = null
        private set
    private var waiting: Gate? = null
    var closed = false
        private set

    fun close() {
        closed = true
        finish()
    }

    fun forget(address: String): Boolean {
        val request = current ?: return false
        request.association?.forget(address)
        if (!address.equals(request.target, ignoreCase = true)) return false
        finish()
        return true
    }

    fun begin(
        select: Boolean, pick: String? = null, files: String? = null, afterStream: String? = null,
        association: CameraAssociation? = null,
    ): Request {
        waiting = null
        return Request(select, pick, files?.uppercase(), afterStream?.uppercase(), association).also {
            if (!closed) current = it
        }
    }

    fun await(gate: Gate) {
        waiting = gate
    }

    fun resume(gate: Gate): Request? {
        if (waiting != gate) return null
        waiting = null
        return current
    }

    fun finish() {
        waiting = null
        current = null
    }

    fun accepts(request: Request, address: String): Boolean =
        current === request && when {
            request.association != null -> request.association.address.equals(address, ignoreCase = true)
            else -> request.files == null || request.files.equals(address, ignoreCase = true)
        }

    /** Row publication can itself cancel or replace a request. Check ownership again before dispatch. */
    fun consumeFiles(request: Request, address: String): String? {
        if (waiting != null || !accepts(request, address)) return null
        val target = request.files ?: return null
        finish()
        return target
    }
}
