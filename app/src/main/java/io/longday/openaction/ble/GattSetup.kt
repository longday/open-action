package io.longday.openaction.ble

/** One request, serialized with its callbacks and deadline on the same Handler. */
internal class GattSetup(
    private val schedule: (Runnable, Long) -> Unit,
    private val unschedule: (Runnable) -> Unit,
    private val open: (Attempt) -> Unit,
    private val release: () -> Unit,
    private val ready: () -> Unit,
    private val failed: (String) -> Unit,
    private val disconnected: () -> Unit,
    private val log: (String) -> Unit,
    private var retry: Boolean = true,
) {
    companion object {
        private const val CONNECT_MS = 12_000L
        private const val SETUP_MS = 40_000L
        val MTU_TIMEOUT = "${Stage.MTU} timeout"
        private const val CONNECT_BACKOFF_MS = 2_000L
    }

    private enum class Stage { CONNECT, MTU, DISCOVERY, NOTIFICATIONS, ARM, READY }
    private var current: Attempt? = null
    private var pendingRetry: Runnable? = null

    fun start() {
        close()
        val attempt = Attempt()
        current = attempt
        schedule(attempt, CONNECT_MS)
        attempt.request { open(attempt) }
    }

    fun close() {
        pendingRetry?.let(unschedule)
        pendingRetry = null
        val attempt = current ?: return
        current = null
        unschedule(attempt)
        release()
    }

    // Android can return another 133 immediately after closing a failed LE connection.
    private fun retryAfterClose() {
        val task = object : Runnable {
            override fun run() {
                if (pendingRetry !== this) return
                pendingRetry = null
                start()
            }
        }
        pendingRetry = task
        schedule(task, CONNECT_BACKOFF_MS)
    }

    inner class Attempt : Runnable {
        private var stage = Stage.CONNECT
        val active get() = current === this
        val usable get() = active && stage == Stage.READY

        override fun run() {
            if (stage != Stage.READY) fail("timeout", transient = stage != Stage.MTU)
        }

        fun request(action: () -> Unit) {
            if (!active) return
            try {
                action()
            } catch (_: SecurityException) {
                fail("permission denied", transient = false)
            }
        }

        fun connected(requestMtu: () -> Boolean) {
            if (!active || stage != Stage.CONNECT) return
            stage = Stage.MTU
            unschedule(this)
            schedule(this, SETUP_MS)
            request { if (!requestMtu()) fail("rejected") }
        }

        fun mtu(status: Int = 0, discover: () -> Boolean) {
            if (!active || stage != Stage.MTU) return
            if (status != 0) return operationFailed(status)
            stage = Stage.DISCOVERY
            request { if (!discover()) fail("rejected") }
        }

        fun services(status: Int = 0, subscribe: () -> Unit) {
            if (!active || stage != Stage.DISCOVERY) return
            if (status != 0) return operationFailed(status)
            stage = Stage.NOTIFICATIONS
            request(subscribe)
        }

        fun notificationsEnabled(arm: Boolean) {
            if (!active || stage != Stage.NOTIFICATIONS) return
            if (arm) stage = Stage.ARM else complete()
        }

        fun armed(status: Int) {
            if (!active || stage != Stage.ARM) return
            if (status != 0) operationFailed(status) else complete()
        }

        fun operationFailed(status: Int) {
            // ATT errors: insufficient authentication, authorization or encryption.
            // Link loss uses a different status namespace (e.g. 8 is a connection timeout).
            fail("status=$status", transient = status != 5 && status != 8 && status != 15)
        }

        private fun complete() {
            stage = Stage.READY
            unschedule(this)
            ready()
        }

        fun dropped(status: Int) {
            if (!active) return
            if (stage != Stage.READY) {
                return fail("disconnected status=$status", backoff = stage == Stage.CONNECT && status == 133)
            }
            log("GATT: disconnected status=$status")
            close()
            disconnected()
        }

        fun fail(reason: String, transient: Boolean = true, backoff: Boolean = false) {
            if (!active) return
            val message = "$stage $reason"
            log("GATT: $message")
            close()
            if (transient && retry && stage != Stage.READY) {
                retry = false
                if (backoff) {
                    log("GATT: retrying setup once in ${CONNECT_BACKOFF_MS}ms")
                    retryAfterClose()
                } else {
                    log("GATT: retrying setup once")
                    start()
                }
            } else failed(message)
        }
    }
}
