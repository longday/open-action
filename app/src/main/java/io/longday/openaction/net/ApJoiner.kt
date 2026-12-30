package io.longday.openaction.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.longday.openaction.core.describeFailure
import java.net.DatagramSocket

/**
 * Why Android refused to bind this process to the camera network.
 *
 * Without that bind every socket leaves over the default network (mobile data, home Wi-Fi or a VPN),
 * so the camera at 192.168.2.1 never hears from us: the handshake fails on every port and the session
 * reads as an empty camera. Issue #32: four sessions on one phone, every one `bindProcessToNetwork=false`
 * and every one silent, while all six sessions from two other Osmo Action 1 units had `true`.
 */
data class BindFailure(
    /** A VPN applies to this app. One that does not allow bypass makes Android refuse any request to
     *  use another network, which is the usual cause. */
    val vpnActive: Boolean?,
    /** What binding a single socket to the network threw (e.g. `EPERM`), or null if that bind worked. */
    val socketBindError: String?,
) {
    fun describe(): String {
        val vpn = when (vpnActive) {
            true -> "yes"
            false -> "no"
            null -> "unknown"
        }
        return "VPN active: $vpn, single-socket bind: ${socketBindError ?: "worked"}"
    }
}

/**
 * Joins the camera's WiFi AP (WPA2-PSK, internet-less) via WifiNetworkSpecifier (API 29+) and
 * binds the process to it so our HTTP/UDP sockets egress over the camera network. This is the
 * Android-native replacement for osmo-download's macOS `networksetup` juggling.
 */
class ApJoiner(context: Context, initialListener: Listener) {
    private companion object {
        val binding = ProcessBinding()
    }

    private val owner = Any()
    private val callbacks = ApCallbacks(initialListener)
    private val listener get() = callbacks.listener

    /** Main thread only. A bound request needs no further callbacks into the activity. */
    internal fun detach(onLost: () -> Unit): AutoCloseable? {
        if (!binding.owns(owner) || !callbacks.detach(onLost)) return null
        return AutoCloseable { release() }
    }

    /** Gives a detached network that is still bound to a new screen. */
    internal fun attach(next: Listener) = binding.owns(owner) && callbacks.attach(next)

    enum class Failure {
        NOT_FOUND, AUTHENTICATION, CANCELLED, UNKNOWN;

        companion object {
            fun fromAndroid(code: Int) = when (code) {
                WifiManager.STATUS_LOCAL_ONLY_CONNECTION_FAILURE_NOT_FOUND -> NOT_FOUND
                WifiManager.STATUS_LOCAL_ONLY_CONNECTION_FAILURE_AUTHENTICATION -> AUTHENTICATION
                WifiManager.STATUS_LOCAL_ONLY_CONNECTION_FAILURE_USER_REJECT -> CANCELLED
                else -> UNKNOWN
            }
        }
    }

    interface Listener {
        fun onLog(s: String)
        /** @param bindFailure null when the process is bound to [network]; otherwise why it is not. */
        fun onNetwork(network: Network, link: LinkProperties?, bindFailure: BindFailure?)
        fun onFailed(reason: String, failure: Failure)
        /** The bound AP went away. Retry policy lives with the caller. */
        fun onLost()
    }

    private val app = context.applicationContext
    private var stopListening: (() -> Unit)? = null
    private var failure = Failure.UNKNOWN
    private val reportUnavailable = Runnable {
        stopDiagnostics()
        listener?.onFailed("WiFi: onUnavailable ($failure)", failure)
    }

    private fun stopDiagnostics() {
        main.removeCallbacks(reportUnavailable)
        stopListening?.invoke()
        stopListening = null
    }

    @androidx.annotation.RequiresApi(34)
    private fun listenForFailure(spec: WifiNetworkSpecifier) {
        val wifi = app.getSystemService(WifiManager::class.java) ?: return
        val diagnostic = WifiManager.LocalOnlyConnectionFailureListener { failed, code ->
            if (failed == spec) failure = Failure.fromAndroid(code)
        }
        try {
            wifi.addLocalOnlyConnectionFailureListener(app.mainExecutor, diagnostic)
            stopListening = { wifi.removeLocalOnlyConnectionFailureListener(diagnostic) }
        } catch (_: SecurityException) {
            listener?.onLog("WiFi: join diagnostics unavailable")
        }
    }

    private val cm = context.applicationContext
        .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var cb: ConnectivityManager.NetworkCallback? = null

    // Serialize binding itself with release, not just the UI callback: a retired request must
    // never re-route a replacement session's sockets.
    private val main = Handler(Looper.getMainLooper())
    private val attempt = JoinAttempt<Network> {
        unregister()
        listener?.onFailed("WiFi: request timed out", Failure.UNKNOWN)
    }

    fun join(ssid: String, passphrase: String, wpa3: Boolean, rejoining: Boolean) {
        if (binding.busy) {
            listener?.onFailed("WiFi: camera network in use", Failure.UNKNOWN)
            return
        }
        val specBuilder = WifiNetworkSpecifier.Builder().setSsid(ssid)
        if (passphrase.isNotEmpty()) {
            // The Osmo 360 AP is WPA3-SAE; the rest are WPA2-PSK.
            if (wpa3) specBuilder.setWpa3Passphrase(passphrase) else specBuilder.setWpa2Passphrase(passphrase)
        }
        val spec = specBuilder.build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(spec)
            .build()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (!attempt.available(network)) return
                val listener = listener ?: return
                stopDiagnostics()
                main.removeCallbacks(attempt.deadline)
                val bound = try {
                    binding.bind(owner) { cm.bindProcessToNetwork(network) }
                } catch (_: SecurityException) {
                    false
                }
                val link = runCatching { cm.getLinkProperties(network) }
                    .onFailure { listener.onLog(describeFailure("WiFi: get link properties", it)) }.getOrNull()
                listener.onLog("WiFi: onAvailable, bindProcessToNetwork=$bound")
                val failure = if (bound) null else diagnoseBindFailure(network).also {
                    listener.onLog("WiFi: Android refused to route this app over the camera network " +
                        "(${it.describe()}). Traffic will leave over another network and the camera " +
                        "will not answer. Usual cause: a VPN, ad blocker or firewall app that does not " +
                        "allow bypass.")
                }
                listener.onNetwork(network, link, failure)
            }

            override fun onUnavailable() {
                if (!attempt.unavailable()) return
                main.removeCallbacks(attempt.deadline)
                cb = null
                // WifiManager and ConnectivityManager deliver their callbacks independently.
                if (stopListening != null && failure == Failure.UNKNOWN) main.postDelayed(reportUnavailable, 250L)
                else reportUnavailable.run()
            }

            override fun onLost(network: Network) {
                if (!attempt.lost(network)) return
                unbind()
                callbacks.lost()
            }
        }
        cb = callback
        listener?.onLog("WiFi: requesting camera network (${if (wpa3) "WPA3" else "WPA2"})")
        if (!rejoining && Build.VERSION.SDK_INT >= 34) listenForFailure(spec)
        try {
            cm.requestNetwork(request, callback, main)
        } catch (e: RuntimeException) {
            cb = null
            stopDiagnostics()
            throw e
        }
        // Initial Android approval is user-paced. Only a lost binding needs a retry deadline.
        if (rejoining) main.postDelayed(attempt.deadline, 30_000L)
    }

    /**
     * [ConnectivityManager.bindProcessToNetwork] only returns false. Binding one socket goes through
     * the same permission check in netd but throws with the errno, which separates a VPN refusal
     * (`EPERM`) from a network that has already gone (`ENONET`).
     */
    private fun diagnoseBindFailure(network: Network): BindFailure {
        val vpn = runCatching {
            val active = cm.activeNetwork ?: return@runCatching false
            val capabilities = cm.getNetworkCapabilities(active)
            if (capabilities == null) listener?.onLog("WiFi: check VPN failed: network capabilities unavailable")
            capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }.onFailure { listener?.onLog(describeFailure("WiFi: check VPN", it)) }.getOrNull()
        val socketError = runCatching { DatagramSocket().use { network.bindSocket(it) } }
            .exceptionOrNull()?.let { describeFailure("bind", it) }
        return BindFailure(vpn, socketError)
    }

    private fun unregister() {
        stopDiagnostics()
        val callback = cb ?: return
        cb = null
        attempt.close()
        main.removeCallbacks(attempt.deadline)
        runCatching { cm.unregisterNetworkCallback(callback) }
            .onFailure { listener?.onLog(describeFailure("WiFi: unregister network callback", it)) }
    }

    fun release() {
        unbind()
        callbacks.close()
    }

    private fun unbind() {
        unregister()
        if (!binding.release(owner)) return
        runCatching { cm.bindProcessToNetwork(null) }
            .onFailure { listener?.onLog(describeFailure("WiFi: clear network binding", it)) }
            .onSuccess { if (!it) listener?.onLog("WiFi: clearing network binding rejected") }
    }
}

/** A request outlives its activity only after all UI callbacks have been retired. */
internal class ApCallbacks(initial: ApJoiner.Listener) {
    var listener: ApJoiner.Listener? = initial
        private set
    private var transferLost: (() -> Unit)? = null

    fun detach(onLost: () -> Unit): Boolean {
        if (listener == null) return false
        listener = null
        transferLost = onLost
        return true
    }

    fun attach(next: ApJoiner.Listener): Boolean {
        if (transferLost == null) return false
        transferLost = null
        listener = next
        return true
    }

    fun lost() {
        val ui = listener
        val lost = transferLost
        close()
        ui?.onLog("WiFi: onLost")
        ui?.onLost() ?: lost?.invoke()
    }

    fun close() {
        listener = null
        transferLost = null
    }
}

/** Main-thread ownership across activities. An unrelated or stale release must not unbind us. */
internal class ProcessBinding {
    private var current: Any? = null
    val busy get() = current != null
    fun owns(owner: Any) = current === owner

    inline fun bind(owner: Any, bindProcess: () -> Boolean): Boolean {
        if (busy || !bindProcess()) return false
        current = owner
        return true
    }

    fun release(owner: Any): Boolean {
        if (!owns(owner)) return false
        current = null
        return true
    }
}
