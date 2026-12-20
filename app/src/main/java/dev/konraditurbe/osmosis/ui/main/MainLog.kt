package dev.konraditurbe.osmosis.ui.main

import android.content.Context
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.core.FileLog
import dev.konraditurbe.osmosis.duml.DjiMessage

internal fun logLine(s: String) {
    android.util.Log.i("Osmosis", s) // always to logcat (adb logcat)
    FileLog.write(s)                 // ...and to the file when "Save logs" is on
}

internal fun fmtBytes(context: Context, b: Long): String = when {
    b >= 1_000_000_000 -> context.getString(R.string.fmt_bytes_gb, b / 1e9)
    b >= 1_000_000 -> context.getString(R.string.fmt_bytes_mb, b / 1e6)
    b >= 1_000 -> context.getString(R.string.fmt_bytes_kb, b / 1e3)
    else -> context.getString(R.string.fmt_bytes_b, b)
}

internal fun ByteArray.toHex(): String = joinToString(" ") { "%02X".format(it) }

/** Trim the "payload=<hex>" tail of DjiMessage.format() to keep telemetry lines short. */
internal fun String.truncatePayload(): String {
    val idx = indexOf("payload=")
    if (idx < 0) return this
    val head = substring(0, idx)
    val hex = substring(idx + 8)
    val shown = if (hex.length > 64) hex.substring(0, 64) + "…(${hex.length / 2}B)" else hex
    return head + "payload=" + shown
}
