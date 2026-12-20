package dev.konraditurbe.osmosis.ui

import android.app.Activity
import androidx.appcompat.app.AlertDialog
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.net.Action6FailureReason
import dev.konraditurbe.osmosis.net.Action6ImportSummary

internal fun showAction6ImportSummary(activity: Activity, summary: Action6ImportSummary) {
    if (activity.isFinishing || activity.isDestroyed) return
    val message = buildString {
        append(activity.getString(R.string.action6_auto_import_done, summary.saved, summary.duplicates, summary.failed))
        for (group in summary.groups) {
            val hint = when (group.reason) {
                Action6FailureReason.STORAGE_FULL -> R.string.action6_import_storage_full
                Action6FailureReason.PERMISSION -> R.string.action6_import_permission
                Action6FailureReason.STORAGE -> R.string.action6_import_storage
                Action6FailureReason.NETWORK -> R.string.action6_import_network
                Action6FailureReason.UNSUPPORTED -> R.string.action6_import_unsupported
            }
            append("\n\n").append(activity.getString(hint, group.count))
            if (group.examples.isNotEmpty()) {
                append('\n').append(activity.getString(R.string.action6_import_examples, group.examples.joinToString()))
            }
        }
    }
    AlertDialog.Builder(activity)
        .setTitle(R.string.action6_import_title)
        .setMessage(message)
        .setPositiveButton(android.R.string.ok, null)
        .show()
}
