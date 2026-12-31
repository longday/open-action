package io.longday.openaction.rsdk

import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.longday.openaction.core.describeFailure

/**
 * Finds out whether a camera in range is switched on. A switched-off camera advertises exactly like a
 * working one and even accepts the link, but answers nothing. Main thread only.
 */
internal object CameraProbe {
    private const val ANSWER_MS = 5_000L
    private const val SETTLE_MS = 300L
    private const val PAUSE_MS = 2_000L
    private const val REPEAT_LOG_MS = 60_000L

    private val main = Handler(Looper.getMainLooper())
    private var link: RsdkController? = null
    private var pending: Runnable? = null
    private var nextAt = 0L
    private var lastResult: String? = null
    private var loggedAt = 0L

    /**
     * [awake] runs only for a camera that answered, after its link is closed, and [silent] for one that did not.
     * Returns false when it is too early.
     */
    fun start(
        context: Context, address: String, log: (String) -> Unit, silent: () -> Unit = {}, awake: () -> Unit,
    ): Boolean {
        val startedAt = SystemClock.elapsedRealtime()
        if (link != null || pending != null || startedAt < nextAt) return false
        var linkedAt: Long? = null
        lateinit var current: RsdkController
        fun finish(answered: Boolean, result: String = "") {
            if (link !== current) return
            link = null
            current.disconnect()
            val now = SystemClock.elapsedRealtime()
            val times = "link after ${linkedAt?.let { "${it - startedAt} ms" } ?: "—"}, total ${now - startedAt} ms"
            if (!answered) {
                nextAt = now + PAUSE_MS
                // The same result repeats every few seconds while a switched-off camera is near.
                if (result != lastResult || now - loggedAt >= REPEAT_LOG_MS) {
                    lastResult = result
                    loggedAt = now
                    log("Remote: camera check: $result ($times)")
                }
                silent()
                return
            }
            lastResult = null
            log("Remote: the camera is switched on again ($times)")
            pending = Runnable {
                pending = null
                awake()
            }.also { main.postDelayed(it, SETTLE_MS) }
        }
        current = RsdkController(context, object : RsdkController.Listener {
            override fun onLog(s: String) = Unit
            override fun onLinked() { linkedAt = SystemClock.elapsedRealtime() }
            override fun onAnswered() = finish(answered = true)
            override fun onConnected() = Unit
            override fun onStatus(status: RsdkProtocol.CameraStatus) = Unit
            override fun onModeInfo(info: RsdkProtocol.ModeInfo) = Unit
            override fun onDisconnected() = finish(answered = false, "disconnected")
            override fun onSilent(switchedOff: Boolean) = finish(answered = false, "silent")
            override fun onFailed(reason: String, approvalFailed: Boolean) = finish(answered = false, reason)
        }, retrySetup = false, answerWithinMs = ANSWER_MS)
        link = current
        runCatching {
            val adapter = checkNotNull(context.getSystemService(BluetoothManager::class.java)?.adapter) { "No Bluetooth adapter" }
            current.connect(adapter.getRemoteDevice(address))
        }.onFailure {
            finish(answered = false, describeFailure("connect", it))
        }
        return true
    }

    fun cancel() {
        pending?.let(main::removeCallbacks)
        pending = null
        link?.disconnect()
        link = null
    }
}
