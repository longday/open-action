package io.longday.openaction.core

/** Each start owns a distinct request, even when retrying the same address. */
internal class ScanRequests {
    class Request(val select: Boolean, val pick: String?, val files: String?, val afterStream: String?)
    enum class Gate { PERMISSION, BLUETOOTH }

    var current: Request? = null
        private set
    private var waiting: Gate? = null

    fun begin(select: Boolean, pick: String? = null, files: String? = null, afterStream: String? = null): Request {
        waiting = null
        return Request(select, pick, files?.uppercase(), afterStream?.uppercase()).also { current = it }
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
        current === request && (request.files == null || request.files.equals(address, ignoreCase = true))

    /** Row publication can itself cancel or replace a request. Check ownership again before dispatch. */
    fun consumeFiles(request: Request, address: String): String? {
        if (waiting != null || !accepts(request, address)) return null
        val target = request.files ?: return null
        finish()
        return target
    }
}
