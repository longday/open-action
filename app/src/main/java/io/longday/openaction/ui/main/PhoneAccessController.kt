package io.longday.openaction.ui.main

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import io.longday.openaction.R
import io.longday.openaction.core.PhoneAccess
import io.longday.openaction.rsdk.GpsCadence
import io.longday.openaction.rsdk.GpsService
import io.longday.openaction.ui.PanelSheet
import io.longday.openaction.ui.RemoteDashboardView

/** Shows what the phone allows, and opens the place where the rest can be allowed. */
internal class PhoneAccessController(
    private val host: MainHost, private val view: RemoteDashboardView, private val cadence: () -> GpsCadence,
) {
    private val activity = host.activity
    private val prefs = activity.getSharedPreferences("open_action", Context.MODE_PRIVATE)
    private var sheet: PanelSheet? = null
    private var asked = emptyList<String>()

    private val request = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        // Android shows no question after repeated refusals.
        if (result.any { (name, granted) -> !granted && name in asked && !ActivityCompat.shouldShowRequestPermissionRationale(activity, name) }) {
            open(details())
        }
        refresh()
    }

    init {
        view.onAccess = ::show
        view.onAccessLater = {
            prefs.edit { putStringSet(DECLINED, stored(DECLINED) + missing(states()).map { it.name }) }
            refresh()
        }
    }

    private fun stored(key: String): Set<String> = prefs.getStringSet(key, null).orEmpty().toSet()
    private fun missing(states: Map<PhoneAccess, Boolean?>) = PhoneAccess.toAsk(states, stored(OPENED), stored(DECLINED))

    fun refresh() {
        val states = states()
        view.missingAccess = missing(states).takeIf { it.isNotEmpty() }?.joinToString { activity.getString(title(it)) }
        sheet?.let { fill(it, states) }
    }

    fun dismiss() { sheet?.dialog?.dismiss() }

    private fun show() {
        sheet?.dialog?.dismiss()
        val opened = PanelSheet(activity)
        sheet = opened
        opened.dialog.setOnDismissListener { if (sheet === opened) sheet = null }
        fill(opened, states())
        opened.show()
    }

    private fun granted(name: String) = ContextCompat.checkSelfPermission(activity, name) == PackageManager.PERMISSION_GRANTED

    private fun states(): Map<PhoneAccess, Boolean?> = buildMap {
        if (Build.VERSION.SDK_INT >= 31) put(PhoneAccess.BLUETOOTH, BLUETOOTH.all(::granted))
        // Android 11 and older also need the location to find any Bluetooth device.
        if (cadence() != GpsCadence.OFF || Build.VERSION.SDK_INT < 31) {
            put(PhoneAccess.LOCATION, granted(Manifest.permission.ACCESS_FINE_LOCATION))
        }
        val notifications = activity.getSystemService(NotificationManager::class.java)
        put(PhoneAccess.NOTIFICATIONS, notifications.areNotificationsEnabled() &&
            notifications.getNotificationChannel(GpsService.CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE)
        put(PhoneAccess.BATTERY, unrestricted())
        if (Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true)) {
            put(PhoneAccess.AUTOSTART, autostart())
            put(PhoneAccess.SAVER, null)
        }
    }

    private fun backgroundRestricted() = activity.getSystemService(ActivityManager::class.java).isBackgroundRestricted
    private fun unrestricted() = !backgroundRestricted() &&
        activity.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(activity.packageName)

    /** Xiaomi has no public API for it. Null when this phone does not answer. */
    @SuppressLint("PrivateApi")
    private fun autostart(): Boolean? = runCatching {
        when (Class.forName("android.miui.AppOpsUtils")
            .getMethod("getApplicationAutoStart", Context::class.java, String::class.java)
            .invoke(null, activity, activity.packageName)) {
            0 -> true
            1 -> false
            else -> null
        }
    }.getOrNull()

    private fun fill(sheet: PanelSheet, states: Map<PhoneAccess, Boolean?>) = sheet.run {
        content.removeAllViews()
        title(activity.getString(R.string.access_title))
        content.addView(label(14f, palette.muted).apply { setText(R.string.access_note) }, spaced(6))
        for ((access, allowed) in states) content.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(palette.background, 16)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            addView(label(16f, palette.ink, true).apply { setText(title(access)) })
            addView(label(14f, if (allowed == true) palette.muted else palette.warning, true).apply {
                setText(when (allowed) {
                    true -> R.string.access_granted
                    false -> R.string.access_missing
                    null -> R.string.access_unknown
                })
            }, spaced(2))
            addView(label(14f, palette.muted).apply { setText(reason(access)) }, spaced(2))
            if (allowed != true) addView(label(15f, palette.onBlue, true).apply {
                setText(if (allowed == null || access == PhoneAccess.AUTOSTART) R.string.access_open else R.string.access_allow)
                gravity = android.view.Gravity.CENTER
                minHeight = dp(48)
                background = pressable(palette.blue, 18)
                contentDescription = "$text, ${activity.getString(title(access))}"
                setOnClickListener { allow(access) }
            }, spaced(10))
        }, spaced(12))
    }

    private fun title(access: PhoneAccess) = when (access) {
        PhoneAccess.BLUETOOTH -> R.string.access_bluetooth
        PhoneAccess.LOCATION -> R.string.access_location
        PhoneAccess.NOTIFICATIONS -> R.string.access_notifications
        PhoneAccess.BATTERY -> R.string.access_battery
        PhoneAccess.AUTOSTART -> R.string.access_autostart
        PhoneAccess.SAVER -> R.string.access_saver
    }

    private fun reason(access: PhoneAccess) = when (access) {
        PhoneAccess.BLUETOOTH -> R.string.access_bluetooth_why
        PhoneAccess.LOCATION -> R.string.access_location_why
        PhoneAccess.NOTIFICATIONS -> R.string.access_notifications_why
        PhoneAccess.BATTERY -> R.string.access_battery_why
        PhoneAccess.AUTOSTART -> R.string.access_autostart_why
        PhoneAccess.SAVER -> R.string.access_saver_why
    }

    private fun ask(vararg names: String) {
        asked = names.toList()
        request.launch(names.toList().toTypedArray())
    }

    @SuppressLint("BatteryLife")
    private fun allow(access: PhoneAccess) {
        when (access) {
            PhoneAccess.BLUETOOTH -> ask(*BLUETOOTH.toTypedArray())
            PhoneAccess.LOCATION -> {
                ask(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                asked = listOf(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            PhoneAccess.NOTIFICATIONS ->
                if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) ask(Manifest.permission.POST_NOTIFICATIONS)
                else open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName))
            PhoneAccess.BATTERY -> if (backgroundRestricted()) open(details()) else open(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${activity.packageName}".toUri()),
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), details())
            PhoneAccess.AUTOSTART -> open(Intent().setComponent(ComponentName("com.miui.securitycenter",
                "com.miui.permcenter.autostart.AutoStartManagementActivity")), details())
            PhoneAccess.SAVER -> open(Intent().setComponent(ComponentName("com.miui.powerkeeper",
                "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"))
                .putExtra("package_name", activity.packageName)
                .putExtra("package_label", activity.getString(R.string.app_name)), details())
        }
        prefs.edit { putStringSet(OPENED, stored(OPENED) + access.name) }
    }

    private fun details() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${activity.packageName}".toUri())

    /** Opens the first of [places] that this phone has. */
    private fun open(vararg places: Intent) {
        for (place in places) if (runCatching { activity.startActivity(place) }.isSuccess) return
        host.toast(activity.getString(R.string.access_open_failed))
    }

    private companion object {
        const val OPENED = "access_opened"
        const val DECLINED = "access_declined"
        val BLUETOOTH = listOf("android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT",
            "android.permission.BLUETOOTH_ADVERTISE")
    }
}
