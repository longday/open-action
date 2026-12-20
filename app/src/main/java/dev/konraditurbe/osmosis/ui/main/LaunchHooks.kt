package dev.konraditurbe.osmosis.ui.main

import android.content.Intent
import dev.konraditurbe.osmosis.ui.CameraShortcuts

internal interface LaunchExtras {
    fun string(key: String): String?
    fun bool(key: String): Boolean
    fun int(key: String): Int
}

internal class IntentExtras(private val intent: Intent?) : LaunchExtras {
    override fun string(key: String) = intent?.getStringExtra(key)
    override fun bool(key: String) = intent?.getBooleanExtra(key, false) == true
    override fun int(key: String) = intent?.getIntExtra(key, 0) ?: 0
}

internal class LaunchHooks private constructor(extras: LaunchExtras) {
    val pin = extras.string("pin")
    val noJoin = extras.bool("nojoin")
    val noWriteRefresh = extras.bool("nowriterefresh")
    val pageForce = extras.bool("pageforce")
    val pageSize = extras.int("pagesize").takeIf { it > 0 }
    val pageAuto = extras.bool("pageauto")
    val autoScan = extras.bool("autoscan")
    val wifi = extras.bool("wifi")
    val ssid = extras.string("ssid") ?: "OsmoNano-C2D8"
    val pass = extras.string("pass").orEmpty()
    val offload = extras.bool("offload")
    val pick = extras.string("pick")
    val shortcutMac = extras.string(CameraShortcuts.EXTRA_MAC)
    val hookDriving = autoScan || offload || wifi
    val special = shortcutMac != null || hookDriving

    companion object {
        fun read(extras: LaunchExtras) = LaunchHooks(extras)
    }
}
