package io.longday.openaction.ui.main

import android.app.Activity
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.IntentCompat
import io.longday.openaction.ble.BleConstants
import io.longday.openaction.core.CameraAssociation
import io.longday.openaction.core.ScanRequests.Request
import java.util.regex.Pattern

internal class CompanionPicker(
    private val host: MainHost,
    private val current: (Request) -> Boolean,
    private val complete: (Request, String?) -> Unit,
) {
    private var launched: Request? = null
    private val launcher = host.activity.registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val owner = launched ?: return@registerForActivityResult
        launched = null
        if (!current(owner)) return@registerForActivityResult
        val selected = if (result.resultCode == Activity.RESULT_OK) result.data?.let(::selectedAddress) else null
        complete(owner, selected)
    }

    fun available(): Boolean = CameraAssociation.supported(
        Build.VERSION.SDK_INT,
        host.activity.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP),
        host.activity.getSystemService(CompanionDeviceManager::class.java) != null,
    )

    @Suppress("DEPRECATION")
    fun remove(address: String): Boolean {
        if (!host.activity.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP)) return true
        val manager = host.activity.getSystemService(CompanionDeviceManager::class.java) ?: return false
        return if (Build.VERSION.SDK_INT >= 33) {
            CameraAssociation.removeMatching(address, { manager.myAssociations },
                { it.deviceMacAddress?.toString() }, { manager.disassociate(it.id) })
        } else {
            CameraAssociation.removeMatching(address, { manager.associations.distinctBy { it.uppercase() } },
                { it }, { manager.disassociate(it) })
        }
    }

    @Suppress("DEPRECATION")
    private fun selectedAddress(data: Intent): String? = if (Build.VERSION.SDK_INT >= 33) {
        IntentCompat.getParcelableExtra(data, CompanionDeviceManager.EXTRA_ASSOCIATION, AssociationInfo::class.java)
            ?.deviceMacAddress?.toString()
    } else {
        IntentCompat.getParcelableExtra(data, CompanionDeviceManager.EXTRA_DEVICE, ScanResult::class.java)
            ?.device?.address
    }

    fun choose(owner: Request) {
        val manager = host.activity.getSystemService(CompanionDeviceManager::class.java)
        if (manager == null || launched != null) return complete(owner, null)
        // Multiple filters are alternatives. Keep renamed DJI cameras and name-only models eligible.
        val request = AssociationRequest.Builder().setSingleDevice(false)
        for (id in listOf(BleConstants.DJI_COMPANY_ID, BleConstants.DJI_COMPANY_ID_ALT, BleConstants.DJI_COMPANY_ID_E5C0)) {
            val filter = ScanFilter.Builder().setManufacturerData(id, byteArrayOf()).build()
            request.addDeviceFilter(BluetoothLeDeviceFilter.Builder().setScanFilter(filter).build())
        }
        request.addDeviceFilter(BluetoothLeDeviceFilter.Builder()
            .setNamePattern(Pattern.compile("(?i)osmo|nano|dji|pocket|action|xtra|edge")).build())
        val callback = object : CompanionDeviceManager.Callback() {
            @Deprecated("Legacy Android picker")
            override fun onDeviceFound(chooserLauncher: IntentSender) = launch(chooserLauncher)
            override fun onAssociationPending(intentSender: IntentSender) = launch(intentSender)

            private fun launch(sender: IntentSender) {
                if (!current(owner) || launched != null) return
                if (!host.isForeground) return complete(owner, null)
                launched = owner
                try {
                    launcher.launch(IntentSenderRequest.Builder(sender).build())
                } catch (_: ActivityNotFoundException) {
                    launched = null
                    complete(owner, null)
                } catch (_: SecurityException) {
                    launched = null
                    complete(owner, null)
                }
            }

            override fun onFailure(error: CharSequence?) {
                // Once launched, only the activity result owns completion (including rejection).
                if (current(owner) && launched !== owner) complete(owner, null)
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) manager.associate(request.build(), host.activity.mainExecutor, callback)
            else manager.associate(request.build(), callback, host.main)
        } catch (_: SecurityException) {
            complete(owner, null)
        } catch (_: UnsupportedOperationException) {
            complete(owner, null)
        } catch (_: IllegalStateException) {
            complete(owner, null)
        }
    }
}
