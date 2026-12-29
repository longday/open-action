package io.longday.openaction.ui

import android.content.Intent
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

/** Finds the camera's drives, asks for access to them and starts the export. Create it with the activity. */
internal class UsbAccess(private val activity: AppCompatActivity) {
    /** The start that waits for Android's folder dialog. */
    private var waiting: String? = null
    private var selected: List<String> = emptyList()

    private val resolver get() = activity.contentResolver

    private val access = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val tree = result.data?.data
        val scenario = ExportStore(activity).scenario(waiting)
        waiting = null
        if (tree != null && scenario != null) {
            resolver.takePersistableUriPermission(
                tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
            if (volume(tree) in selected) open(scenario) else activity.showMessage(R.string.export_usb_other)
        }
    }

    fun save(state: Bundle) {
        state.putString(WAITING, waiting)
        state.putStringArrayList(SELECTED, ArrayList(selected))
    }

    fun restore(state: Bundle?) {
        waiting = state?.getString(WAITING)
        selected = state?.getStringArrayList(SELECTED).orEmpty()
    }

    /** The phone's own card is removable too, so only the owner can tell the camera apart. */
    fun start(scenario: Scenario) {
        val drives = drives()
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
        val trees = resolver.persistedUriPermissions
            .filter { it.isReadPermission && it.isWritePermission && DocumentsContract.isTreeUri(it.uri) }.map { it.uri }
        val granted = selected.map { drive ->
            // The output folder can be on the same drive, so only a folder with recordings counts.
            trees.firstOrNull { volume(it) == drive && UsbSource.hasMedia(resolver, it) }
        }
        val missing = selected.zip(granted).firstOrNull { it.second == null }?.first
        if (missing == null) return ExportService.start(activity, scenario, UsbSource(resolver, granted.filterNotNull()))
        val drive = drives().firstOrNull { it.uuid == missing } ?: return activity.showMessage(R.string.export_usb_missing)
        AlertDialog.Builder(activity).setMessage(activity.getString(R.string.export_usb_access, drive.getDescription(activity)))
            .setPositiveButton(R.string.export_usb_allow) { _, _ ->
                waiting = scenario.id
                // Android refuses the root of some drives, and the recordings are in this folder.
                val media = DocumentsContract.buildDocumentUri(DRIVES, UsbSource.mediaFolder("$missing:"))
                access.launch(drive.createOpenDocumentTreeIntent().putExtra(DocumentsContract.EXTRA_INITIAL_URI, media))
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private companion object {
        const val WAITING = "waiting"
        const val SELECTED = "selected"
    }
}

private const val DRIVES = "com.android.externalstorage.documents"

/** Android opens its folder dialog at the last used place, which can be the camera. Results belong on the phone. */
internal val PHONE_FOLDER: Uri = DocumentsContract.buildDocumentUri(DRIVES, "primary:Movies")

internal fun AppCompatActivity.showMessage(text: Int) {
    AlertDialog.Builder(this).setMessage(text).setPositiveButton(android.R.string.ok, null).show()
}
