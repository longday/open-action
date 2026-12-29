package io.longday.openaction.ui.main

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Network
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import io.longday.openaction.R
import io.longday.openaction.core.FileLog
import io.longday.openaction.ui.RemoteDashboardView
import io.longday.openaction.update.ForeignPackage
import io.longday.openaction.update.Release
import io.longday.openaction.update.Updates
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Update settings, and the offer when the app starts. [idle] is false while an update would interrupt the owner. */
internal class UpdateController(
    private val host: MainHost, private val view: RemoteDashboardView, private val idle: () -> Boolean,
) {
    private val activity = host.activity
    private val updates = Updates(activity)
    private var job: Job? = null
    private var dialog: AlertDialog? = null

    init {
        view.updates.isVisible = true
        view.updateCheck.isChecked = updates.checks
        view.updateDownload.isChecked = updates.downloads
        view.updateDownload.isEnabled = updates.checks
        view.updateCheck.setOnCheckedChangeListener { _, checked ->
            updates.checks = checked
            view.updateDownload.isEnabled = checked
        }
        view.updateDownload.setOnCheckedChangeListener { _, checked -> updates.downloads = checked }
        view.updateNow.setOnClickListener { begin { check(asked = true) } }
        status(R.string.update_installed, updates.version)
    }

    fun onLaunch() {
        if (updates.checks) begin { check(asked = false) }
    }

    fun dismiss() {
        dialog?.dismiss()
    }

    private fun begin(work: suspend () -> Unit) {
        if (job?.isActive == true) return
        job = activity.lifecycleScope.launch {
            try {
                work()
            } catch (e: ForeignPackage) {
                status(R.string.update_foreign)
            } catch (e: IOException) {
                FileLog.warning("Update failed: ${e.javaClass.simpleName}, ${e.message}")
                status(R.string.update_failed)
            }
        }
    }

    private suspend fun check(asked: Boolean) {
        val ready = withContext(Dispatchers.IO) { updates.ready() }
        if (ready != null && !asked) return offerInstall(asked, ready.first, ready.second)
        status(R.string.update_checking)
        val release = try {
            withContext(Dispatchers.IO) { updates.latest() }
        } catch (e: IOException) {
            // A downloaded version can be installed without internet.
            if (ready != null) return offerInstall(asked, ready.first, ready.second)
            throw e
        }
        val automatic = if (!asked && updates.downloads) updates.unmetered() else null
        when {
            release == null -> status(R.string.update_latest, updates.version)
            ready?.first == release.version -> offerInstall(asked, ready.first, ready.second)
            automatic != null -> download(release, asked = false, automatic)
            else -> {
                status(R.string.update_available, release.version)
                offer(asked, R.string.update_available, release.version, release.notes, R.string.update_download) {
                    begin { download(release, asked = true) }
                }
            }
        }
    }

    /** [network] is set when the owner did not ask, so a lost Wi-Fi never continues over mobile data. */
    private suspend fun download(release: Release, asked: Boolean, network: Network? = null) {
        withContext(Dispatchers.IO) {
            var shown = -1
            updates.download(release, network) { percent ->
                ensureActive()
                if (percent != shown) {
                    shown = percent
                    host.main.post { if (job?.isActive == true) status(R.string.update_downloading, release.version, percent) }
                }
            }
        }
        offerInstall(asked, release.version, release.notes)
    }

    private fun offerInstall(asked: Boolean, version: String, notes: String) {
        status(R.string.update_ready, version)
        offer(asked, R.string.update_ready, version, notes, R.string.update_install) {
            try {
                if (idle()) activity.startActivity(updates.installIntent()) else host.toast(activity.getString(R.string.update_busy))
            } catch (_: ActivityNotFoundException) {
                activity.startActivity(Intent(Intent.ACTION_VIEW, Updates.PAGE.toUri()))
            }
        }
    }

    private fun offer(asked: Boolean, @StringRes title: Int, version: String, notes: String, @StringRes accept: Int, action: () -> Unit) {
        // Not in the middle of something else. The next start offers it again.
        if (!host.isForeground || !asked && !idle()) return
        dialog?.dismiss()
        dialog = AlertDialog.Builder(activity).setTitle(activity.getString(title, version)).setMessage(notes)
            .setPositiveButton(accept) { _, _ -> action() }.setNegativeButton(R.string.update_later, null).show()
    }

    private fun status(@StringRes text: Int, vararg values: Any) {
        view.updateStatus.text = activity.getString(text, *values)
    }
}
