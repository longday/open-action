package dev.konraditurbe.osmosis.ui.main

import android.content.Context
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.core.FileLog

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
