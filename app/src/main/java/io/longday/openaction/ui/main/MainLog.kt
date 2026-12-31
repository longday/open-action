package io.longday.openaction.ui.main

import android.content.Context
import android.util.Log
import io.longday.openaction.R
import io.longday.openaction.core.FileLog

internal fun logLine(s: String) {
    Log.i("Open Action", s) // always to logcat (adb logcat)
    FileLog.write(s)                 // ...and to the file when "Save logs" is on
}

internal fun fmtBytes(context: Context, b: Long): String = when {
    b >= 1_000_000_000 -> context.getString(R.string.fmt_bytes_gb, b / 1e9)
    b >= 1_000_000 -> context.getString(R.string.fmt_bytes_mb, b / 1e6)
    b >= 1_000 -> context.getString(R.string.fmt_bytes_kb, b / 1e3)
    else -> context.getString(R.string.fmt_bytes_b, b)
}
