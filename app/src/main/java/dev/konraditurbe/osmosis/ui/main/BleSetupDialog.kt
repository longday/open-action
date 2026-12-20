package dev.konraditurbe.osmosis.ui.main

import androidx.appcompat.app.AlertDialog
import dev.konraditurbe.osmosis.R

internal fun MainHost.showBleSetupFailure(message: String, retry: () -> Unit): AlertDialog =
    AlertDialog.Builder(activity)
        .setMessage(message)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(R.string.ble_setup_retry) { dialog, _ ->
            if (isUiAlive && (dialog as AlertDialog).isShowing) retry()
        }
        .show()
