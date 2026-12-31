package io.longday.openaction.rsdk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** An update and a phone restart end the app. Both events may start a foreground service. */
class SearchStarter : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED || intent.action == Intent.ACTION_BOOT_COMPLETED) {
            GpsService.searchUnattended(context)
        }
    }
}
