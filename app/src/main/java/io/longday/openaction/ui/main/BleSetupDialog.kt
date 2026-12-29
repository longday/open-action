package io.longday.openaction.ui.main

import androidx.appcompat.app.AlertDialog
import io.longday.openaction.R

internal fun MainHost.showBleSetupFailure(message: String, cancelled: () -> Unit = {}, retry: () -> Unit): AlertDialog =
    AlertDialog.Builder(activity)
        .setMessage(message)
        .setNegativeButton(R.string.cancel) { dialog, _ -> dialog.cancel() }
        .setOnCancelListener { if (isUiAlive) cancelled() }
        .setPositiveButton(R.string.ble_setup_retry) { dialog, _ ->
            if (isUiAlive && (dialog as AlertDialog).isShowing) retry()
        }
        .show()
