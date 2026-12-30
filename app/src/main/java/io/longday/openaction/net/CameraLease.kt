package io.longday.openaction.net

import android.os.Handler
import android.os.Looper
import io.longday.openaction.ble.Brand
import io.longday.openaction.ble.CameraModel
import io.longday.openaction.core.MediaSession

/** An open camera connection that no screen owns. Main thread only. */
internal class CameraLease(
    val address: String, val ssid: String, val pass: String, val brand: Brand, val model: CameraModel, val modelId: Int?,
    val session: MediaSession, val joiner: ApJoiner, private val connection: AutoCloseable,
    /** Android dropped the camera's network. */
    var onLost: () -> Unit,
) : AutoCloseable {
    override fun close() = connection.close()
}

/**
 * Keeps the last connection for a short time, so that the next Files or export opens without a new join.
 * The camera stays in playback meanwhile, so everything else that needs it has to call [close] first.
 */
internal object ParkedCamera {
    private const val KEEP_MS = 60_000L
    private val main = Handler(Looper.getMainLooper())
    private val expire = Runnable(::close)
    private var lease: CameraLease? = null
    val held get() = lease != null

    fun keep(next: CameraLease) {
        close()
        // Xtra recovers a lost network over Bluetooth, which is already released here.
        if (next.brand != Brand.DJI) return next.close()
        lease = next
        fun drop() {
            if (lease === next) close()
        }
        next.onLost = ::drop
        next.session.onRecording = { main.post(::drop) }
        main.postDelayed(expire, KEEP_MS)
        if (next.session.recording) close()
    }

    /** The connection to [address], if it is still open. The caller owns it from here on. */
    fun take(address: String): CameraLease? = lease?.takeIf { it.address.equals(address, true) }?.also { forget() }

    fun close() {
        forget()?.close()
    }

    private fun forget(): CameraLease? {
        main.removeCallbacks(expire)
        return lease?.also {
            lease = null
            it.session.onRecording = null
        }
    }
}
