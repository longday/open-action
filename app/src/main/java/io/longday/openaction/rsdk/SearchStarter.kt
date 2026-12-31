package io.longday.openaction.rsdk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** An update and a phone restart end the app. Both events may start a foreground service. */
class SearchStarter : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val search = when (intent.action) {
            Intent.ACTION_MY_PACKAGE_REPLACED -> true
            Intent.ACTION_BOOT_COMPLETED ->
                context.getSharedPreferences("open_action", Context.MODE_PRIVATE).getBoolean(AFTER_RESTART, false)
            else -> false
        }
        if (search) GpsService.searchUnattended(context)
    }

    companion object {
        const val AFTER_RESTART = "search_after_restart"
    }
}
