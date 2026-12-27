package io.longday.openaction.ui.main

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import io.longday.openaction.R
import io.longday.openaction.core.UsbAccess
import io.longday.openaction.core.UsbAccess.Status
import io.longday.openaction.ui.RemoteDashboardView

internal class UsbAccessCoordinator(
    private val activity: AppCompatActivity,
    private val dashboard: RemoteDashboardView,
) : DefaultLifecycleObserver {
    private val manager = if (activity.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST))
        activity.getSystemService(UsbManager::class.java) else null
    private val permission = "${activity.packageName}.USB_PERMISSION"
    private val access = UsbAccess<UsbDevice>()
    private var callback: PendingIntent? = null
    private var dialog: AlertDialog? = null
    private var resumed = false
    private var dialogChanged = false
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    dialogChanged = true
                    access.detach()
                    refresh()
                }
                permission -> {
                    val token = intent.getLongExtra("request", 0)
                    if (token == access.pending) refresh(token)
                }
            }
        }
    }

    // Android dispatches USB attach as an activity intent, not a reliable runtime broadcast.
    // Check only the visible library; never claim the system's default USB handler role.
    private val poll = object : Runnable {
        override fun run() {
            if (dialog != null || (dashboard.usbStatus.parent as? View)?.isShown == true) refresh()
            dashboard.postDelayed(this, 2000)
        }
    }

    override fun onCreate(owner: LifecycleOwner) {
        if (manager == null) return
        ContextCompat.registerReceiver(activity, receiver, IntentFilter(permission).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onResume(owner: LifecycleOwner) {
        resumed = true
        refresh()
        if (manager != null) dashboard.postDelayed(poll, 2000)
    }

    override fun onPause(owner: LifecycleOwner) {
        resumed = false
        dashboard.removeCallbacks(poll)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        if (manager != null) activity.unregisterReceiver(receiver)
        callback?.cancel()
        dialog?.dismiss()
    }

    private fun refresh(result: Long? = null, inspect: Boolean = dialog != null) {
        val previous = access.status
        val selected = access.attachment
        val usb = manager
        try {
            val devices = usb?.deviceList?.values.orEmpty()
            if (!inspect && callback == null && result == null) {
                dashboard.usbStatus.isVisible = devices.isNotEmpty()
                if (devices.singleOrNull() != selected?.device) access.detach()
                return
            }
            access.discover(usb != null, devices, { device ->
                buildSet {
                    for (i in 0 until device.interfaceCount) add(device.getInterface(i).interfaceClass)
                }
            }, { usb?.hasPermission(it) == true })
        } catch (_: SecurityException) {
            access.discover(false, emptyList(), { emptySet() }, { false })
        }
        if (result != null) access.result(result)
        if (access.pending == null) {
            callback?.cancel()
            callback = null
        }
        dashboard.usbStatus.isVisible = access.status.attached
        if (dialog != null) {
            if (previous != access.status || selected !== access.attachment) dialogChanged = true
            if (resumed && dialogChanged) present()
        }
    }

    fun show() {
        refresh(inspect = true)
        present()
    }

    private fun present() {
        dialogChanged = false
        dialog?.dismiss()
        val selected = access.attachment
        val message = when (access.status) {
            Status.NO_HOST -> R.string.usb_no_host
            Status.DETACHED -> R.string.usb_detached
            Status.MULTIPLE -> R.string.usb_multiple
            Status.UNSUPPORTED -> R.string.usb_unsupported
            Status.ASK -> R.string.usb_ask
            Status.WAITING -> R.string.usb_waiting
            Status.DENIED -> R.string.usb_denied
            Status.AUTHORIZED -> R.string.usb_authorized
        }
        val text = if (selected == null || selected.classes.isEmpty()) activity.getString(message)
        else activity.getString(R.string.usb_classes, activity.getString(message), selected.classes.joinToString())
        val builder = AlertDialog.Builder(activity).setTitle(R.string.usb_status).setMessage(text)
            .setNegativeButton(android.R.string.cancel, null)
        if (selected != null && access.status.canAsk) {
            builder.setPositiveButton(R.string.usb_request) { _, _ -> request(selected) }
        }
        dialog = builder.show().apply {
            setOnDismissListener { if (dialog === it) dialog = null }
        }
    }

    private fun request(selected: UsbAccess.Attachment<UsbDevice>) {
        val usb = manager ?: return
        refresh()
        val token = System.nanoTime()
        if (!access.request(selected, token)) return
        // An immutable, package-scoped signal only. Read the actual grant from UsbManager.
        val signal = PendingIntent.getBroadcast(activity, token.toInt(),
            Intent(permission).setPackage(activity.packageName).putExtra("request", token),
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE)
        callback = signal
        present()
        try {
            usb.requestPermission(selected.device, signal)
        } catch (_: SecurityException) {
            refresh(token)
        } catch (_: IllegalArgumentException) {
            // Unplugged between deviceList and requestPermission.
            refresh(token)
        }
    }
}
