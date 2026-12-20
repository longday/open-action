package dev.konraditurbe.osmosis.ui.main

import android.os.Handler
import androidx.appcompat.app.AppCompatActivity

internal interface MainHost {
    val activity: AppCompatActivity
    val main: Handler
    val isForeground: Boolean
    val isUiAlive: Boolean
    fun toast(s: String)
}

internal interface MainNavigation {
    val galleryVisible: Boolean
    fun showGallery()
    fun showSelector()
}

internal object MainRequestCodes {
    const val REQ_PERMS = 1001
    const val REQ_GPS_PERMS = 1002
}
