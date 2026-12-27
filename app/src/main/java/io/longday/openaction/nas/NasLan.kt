package io.longday.openaction.nas

import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address

/** Ignore the retiring AP. Never migrate a live receiver to a different interface or address. */
internal class NasLanLease<T : Any>(private val camera: T?) {
    var network: T? = null
        private set
    var address: Inet4Address? = null
        private set

    fun update(candidate: T, ip: Inet4Address?): Boolean {
        if (candidate == camera) return true
        if (network != null) return candidate == network && ip == address
        if (ip?.isSiteLocalAddress == true) {
            network = candidate
            address = ip
        }
        return true
    }
}

internal class LanLost : CancellationException()

internal fun LinkProperties.localAddress() = linkAddresses.firstNotNullOfOrNull {
    (it.address as? Inet4Address)?.takeIf { ip -> ip.isSiteLocalAddress }
}

/** Keep the Wi-Fi request until the receiver has closed, including while the camera is responding. */
internal suspend fun ConnectivityManager.withNasLan(
    camera: Network?,
    use: suspend (Network, Inet4Address) -> Unit,
) = coroutineScope {
    val request = NetworkRequest.Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .build()
    val lease = NasLanLease(camera)
    val ready = CompletableDeferred<Unit>()
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
            if (!lease.update(network, properties.localAddress())) cancel(LanLost())
            else if (lease.network != null) ready.complete(Unit)
        }

        override fun onLost(network: Network) {
            if (network == lease.network) cancel(LanLost())
        }
    }
    requestNetwork(request, callback, Handler(Looper.getMainLooper()))
    try {
        withTimeoutOrNull(30_000) { ready.await() } ?: throw LanLost()
        use(checkNotNull(lease.network), checkNotNull(lease.address))
    } finally {
        unregisterNetworkCallback(callback)
    }
}
