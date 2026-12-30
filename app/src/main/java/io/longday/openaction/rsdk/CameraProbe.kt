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
    private const val LONG_PAUSE_MS = 15_000L
    private const val QUICK_PROBES = 20

    private val main = Handler(Looper.getMainLooper())
    private var link: RsdkController? = null
    private var pending: Runnable? = null
    private var silent = 0
    private var nextAt = 0L

    /** [awake] runs only for a camera that answered, after its link is closed. */
    fun start(context: Context, address: String, log: (String) -> Unit, awake: () -> Unit) {
        if (link != null || pending != null || SystemClock.elapsedRealtime() < nextAt) return
        lateinit var current: RsdkController
        fun finish(answered: Boolean) {
            if (link !== current) return
            link = null
            current.disconnect()
            if (!answered) {
                // Probe less often when the camera stays off for long.
                nextAt = SystemClock.elapsedRealtime() + if (++silent < QUICK_PROBES) PAUSE_MS else LONG_PAUSE_MS
                return
            }
            silent = 0
            log("Remote: the camera is switched on again")
            pending = Runnable {
                pending = null
                awake()
            }.also { main.postDelayed(it, SETTLE_MS) }
        }
        current = RsdkController(context, object : RsdkController.Listener {
            override fun onLog(s: String) = Unit
            override fun onAnswered() = finish(answered = true)
            override fun onConnected() = Unit
            override fun onStatus(status: RsdkProtocol.CameraStatus) = Unit
            override fun onModeInfo(info: RsdkProtocol.ModeInfo) = Unit
            override fun onDisconnected() = finish(answered = false)
            override fun onSilent(switchedOff: Boolean) = finish(answered = false)
            override fun onFailed(reason: String, approvalFailed: Boolean) = finish(answered = false)
        }, retrySetup = false, answerWithinMs = ANSWER_MS)
        link = current
        runCatching {
            val adapter = checkNotNull(context.getSystemService(BluetoothManager::class.java)?.adapter) { "No Bluetooth adapter" }
            current.connect(adapter.getRemoteDevice(address))
        }.onFailure {
            log(describeFailure("Remote: check whether the camera is on", it))
            finish(answered = false)
        }
    }

    fun cancel() {
        pending?.let(main::removeCallbacks)
        pending = null
        link?.disconnect()
        link = null
    }
}
