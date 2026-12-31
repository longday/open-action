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

    private val main = Handler(Looper.getMainLooper())
    private var link: RsdkController? = null
    private var pending: Runnable? = null
    private var nextAt = 0L

    /** [awake] runs only for a camera that answered, after its link is closed. Returns false when it is too early. */
    fun start(context: Context, address: String, log: (String) -> Unit, awake: () -> Unit): Boolean {
        if (link != null || pending != null || SystemClock.elapsedRealtime() < nextAt) return false
        lateinit var current: RsdkController
        fun finish(answered: Boolean) {
            if (link !== current) return
            link = null
            current.disconnect()
            if (!answered) {
                nextAt = SystemClock.elapsedRealtime() + PAUSE_MS
                return
            }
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
        return true
    }

    fun cancel() {
        pending?.let(main::removeCallbacks)
        pending = null
        link?.disconnect()
        link = null
    }
}
