package io.longday.openaction.rsdk

import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.longday.openaction.core.ErrorReports
import io.longday.openaction.core.ReportEvent
import io.longday.openaction.core.ReportField
import io.longday.openaction.core.describeFailure

/**
 * Finds out whether a camera in range is switched on. A switched-off camera advertises exactly like a
 * working one and even accepts the link, but answers nothing. Main thread only.
 */
internal object CameraProbe {
    /**
     * A working Action 6 answers in 0.75 to 1.1 seconds after the link opens. A camera switched on during a check
     * misses the question, so every second here delays its connection.
     */
    private const val ANSWER_MS = 2_500L
    private const val SETTLE_MS = 300L
    /** After a check without an answer. */
    private const val PAUSE_MS = 2_000L
    /** The same between checks over one link. */
    private const val REPEAT_PAUSE_MS = 500L
    /**
     * With the app on screen, where the owner waits. A camera does not advertise while the link of the last check
     * is open, so waiting for it to be seen takes 4 seconds. Then a new link, in case the old one is of no use.
     */
    const val SCREEN_REPEATS = 2
    /** Android keeps a closed link for 4 more seconds, and the next connection uses it again. */
    private const val LINK_KEPT_MS = 5_000L
    private const val REPEAT_LOG_MS = 60_000L

    private val main = Handler(Looper.getMainLooper())
    private var link: RsdkController? = null
    private var pending: Runnable? = null
    private var nextAt = 0L
    private var answeredBy: String? = null
    private var answeredAt = 0L
    private var lastResult: String? = null
    private var loggedAt = 0L

    /** Whether a connection to [address] now uses the link of a check. Action 6 does not accept the clock over it. */
    fun justAnswered(address: String) =
        address == answeredBy && SystemClock.elapsedRealtime() - answeredAt < LINK_KEPT_MS

    /**
     * [awake] runs only for a camera that answered, after its link is closed, and [silent] for one that did not.
     * Without an answer the check repeats over the same link, [repeats] times. Returns false when it is too early.
     */
    fun start(
        context: Context, address: String, log: (String) -> Unit, repeats: Int = 0, silent: () -> Unit = {},
        awake: () -> Unit,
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
                nextAt = now + if (repeats > 0) REPEAT_PAUSE_MS else PAUSE_MS
                // The same result repeats every few seconds while a switched-off camera is near.
                if (result != lastResult || now - loggedAt >= REPEAT_LOG_MS) {
                    lastResult = result
                    loggedAt = now
                    log("Remote: camera check: $result ($times)")
                }
                if (repeats > 0) pending = Runnable {
                    pending = null
                    start(context, address, log, repeats - 1, silent, awake)
                }.also { main.postDelayed(it, REPEAT_PAUSE_MS) } else silent()
                return
            }
            lastResult = null
            answeredBy = address
            answeredAt = now
            log("Remote: the camera is switched on again ($times)")
            ErrorReports.note(ReportEvent.CAMERA_FOUND, ReportField.AFTER_MS of (now - startedAt).toInt())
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
