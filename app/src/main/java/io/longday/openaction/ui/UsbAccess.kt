package io.longday.openaction.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.DocumentsContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import io.longday.openaction.R
import io.longday.openaction.export.ExportService
import io.longday.openaction.export.ExportStore
import io.longday.openaction.export.Scenario
import io.longday.openaction.export.UsbSource
import io.longday.openaction.net.ParkedCamera

/** Finds the camera's drives, asks for access to them and starts the export. Create it with the activity. */
internal class UsbAccess(private val activity: AppCompatActivity) {
    /** The start that waits for Android's folder dialog. */
    private var waiting: String? = null
    private var selected: List<String> = emptyList()

    private val resolver get() = activity.contentResolver

    /** The drive whose thumbnail folder the dialog shows, instead of its recordings. */
    private var thumbnails: String? = null
    /** Drives whose thumbnails stay in this run. */
    private var declined: List<String> = emptyList()

    private val access = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val tree = result.data?.data
        val scenario = ExportStore(activity).scenario(waiting)
        val drive = thumbnails
        waiting = null
        thumbnails = null
        if (drive != null) {
            if (tree != null && DocumentsContract.getTreeDocumentId(tree) == UsbSource.thumbnailFolder(drive)) keep(tree, write = true)
            else declined += drive
            scenario?.let(::open)
        } else if (tree == null) {
            activity.showMessage(R.string.export_usb_refused)
        } else if (volume(tree) !in selected || !UsbSource.hasMedia(resolver, tree)) {
            activity.showMessage(R.string.export_usb_other)
        } else if (scenario != null) {
            keep(tree, write = scenario.deletes)
            open(scenario)
        }
    }

    /** Android's dialog offers both, but only a scenario that deletes needs to change the camera's storage. */
    private fun keep(tree: Uri, write: Boolean) = resolver.takePersistableUriPermission(
        tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0,
    )

    fun save(state: Bundle) {
        state.putString(THUMBNAILS, thumbnails)
        state.putStringArrayList(DECLINED, ArrayList(declined))
        state.putString(WAITING, waiting)
        state.putStringArrayList(SELECTED, ArrayList(selected))
    }

    fun restore(state: Bundle?) {
        thumbnails = state?.getString(THUMBNAILS)
        declined = state?.getStringArrayList(DECLINED).orEmpty()
        waiting = state?.getString(WAITING)
        selected = state?.getStringArrayList(SELECTED).orEmpty()
    }

    /** The phone's own card is removable too, so only the owner can tell the camera apart. */
    fun start(scenario: Scenario) {
        if (!activity.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST))
            return activity.showMessage(R.string.export_usb_host)
        val drives = drives()
        declined = emptyList()
        if (drives.size < 2) {
            selected = drives.mapNotNull(StorageVolume::getUuid)
            return if (drives.isEmpty()) activity.showMessage(R.string.export_usb_missing) else open(scenario)
        }
        val checked = BooleanArray(drives.size) { true }
        AlertDialog.Builder(activity).setTitle(R.string.export_usb_choose)
            .setMultiChoiceItems(drives.map { it.getDescription(activity) }.toTypedArray(), checked) { _, index, on -> checked[index] = on }
            .setPositiveButton(R.string.export_start) { _, _ ->
                selected = drives.filterIndexed { index, _ -> checked[index] }.mapNotNull(StorageVolume::getUuid)
                if (selected.isNotEmpty()) open(scenario)
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun drives() = activity.getSystemService(StorageManager::class.java).storageVolumes.filter {
        it.isRemovable && it.uuid != null && it.state == Environment.MEDIA_MOUNTED
    }

    private fun volume(tree: Uri) = DocumentsContract.getTreeDocumentId(tree).substringBefore(':')

    private fun open(scenario: Scenario) {
        if (ExportService.active) return
        ParkedCamera.close()
        val trees = resolver.persistedUriPermissions
            .filter { it.isReadPermission && (it.isWritePermission || !scenario.deletes) && DocumentsContract.isTreeUri(it.uri) }.map { it.uri }
        val granted = selected.map { drive ->
            // The output folder can be on the same drive, so only a folder with recordings counts.
            trees.firstOrNull { volume(it) == drive && UsbSource.hasMedia(resolver, it) }
        }
        val missing = selected.zip(granted).firstOrNull { it.second == null }?.first
        if (missing != null) {
            // Android refuses the root of some drives, and the recordings are in this folder.
            return ask(scenario, missing, UsbSource.mediaFolder("$missing:"), R.string.export_usb_access, {}, R.string.cancel) {}
        }
        val media = granted.filterNotNull()
        val folders = if (scenario.deletes) trees.filter { it.isThumbnails() } else emptyList()
        val locked = media.takeIf { scenario.deletes }?.firstOrNull { tree ->
            volume(tree) !in declined && folders.none { volume(it) == volume(tree) } && UsbSource.hasFolders(resolver, tree)
        }?.let(::volume) ?: return ExportService.start(activity, scenario, UsbSource(resolver, media, folders),
            activity.intent.getStringExtra(ExportActivity.CAMERA))
        ask(scenario, locked, UsbSource.thumbnailFolder(locked), R.string.export_usb_thumbnails, { thumbnails = locked },
            R.string.export_usb_skip) {
            declined += locked
            open(scenario)
        }
    }

    private fun Uri.isThumbnails() = DocumentsContract.getTreeDocumentId(this) == UsbSource.thumbnailFolder(volume(this))

    private fun ask(
        scenario: Scenario, uuid: String, folder: String, text: Int, launching: () -> Unit, refusal: Int, refused: () -> Unit,
    ) {
        val drive = drives().firstOrNull { it.uuid == uuid } ?: return activity.showMessage(R.string.export_usb_missing)
        AlertDialog.Builder(activity).setMessage(activity.getString(text, drive.getDescription(activity)))
            .setPositiveButton(R.string.export_usb_allow) { _, _ ->
                waiting = scenario.id
                launching()
                access.launch(drive.createOpenDocumentTreeIntent()
                    .putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(DRIVES, folder)))
            }.setNegativeButton(refusal) { _, _ -> refused() }.show()
    }

    private companion object {
        const val WAITING = "waiting"
        const val SELECTED = "selected"
        const val THUMBNAILS = "thumbnails"
        const val DECLINED = "declined"
    }
}

private const val DRIVES = "com.android.externalstorage.documents"

/** Android opens its folder dialog at the last used place, which can be the camera. Results belong on the phone. */
internal val PHONE_FOLDER: Uri = DocumentsContract.buildDocumentUri(DRIVES, "primary:Movies")

internal fun AppCompatActivity.showMessage(text: Int) {
    AlertDialog.Builder(this).setMessage(text).setPositiveButton(android.R.string.ok, null).show()
}
