package io.longday.openaction.ui.main

import java.net.URI
import java.net.URISyntaxException

internal enum class StreamAction { START, SEARCH, SCANNING, DISCONNECT_GPS, BUSY, CANCEL, STOP }

internal fun streamAction(
    address: String, owner: String?, live: Boolean, gpsBusy: Boolean, nearby: Boolean, scanning: Boolean,
): StreamAction = when {
    owner != null && !owner.equals(address, true) -> StreamAction.BUSY
    owner != null -> if (live) StreamAction.STOP else StreamAction.CANCEL
    gpsBusy -> StreamAction.DISCONNECT_GPS
    nearby -> StreamAction.START
    scanning -> StreamAction.SCANNING
    else -> StreamAction.SEARCH
}

/** Only the host can be displayed outside the masked destination field. */
internal fun streamHost(url: String): String = try {
    URI(url).host ?: "RTMP"
} catch (_: URISyntaxException) {
    "RTMP"
}
