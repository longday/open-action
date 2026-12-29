package io.longday.openaction.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.materialswitch.MaterialSwitch
import io.longday.openaction.R
import io.longday.openaction.nas.ReceiveService
import io.longday.openaction.nas.ReceiveSettings
import io.longday.openaction.rsdk.GpsSyncState
import io.longday.openaction.ui.main.currentSsid
import java.math.BigDecimal
import kotlinx.coroutines.launch

/** Setup and status of receive mode for one camera. Settings are fixed while the mode is on. */
class ReceiveActivity : AppCompatActivity() {
    private val settings by lazy { ReceiveSettings(this) }
    private lateinit var camera: String
    private var folder: Uri? = null

    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) {
            contentResolver.takePersistableUriPermission(
                tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
            folder = tree
            showFolder()
        }
    }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (required().all(::granted)) confirmStart() else toast(R.string.receive_permissions)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_receive)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.receiveRoot)) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or
                WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        findViewById<MaterialToolbar>(R.id.receiveToolbar).setNavigationOnClickListener { finish() }
        val saved = settings.values
        camera = if (ReceiveService.active) saved.camera else intent.getStringExtra(CAMERA) ?: saved.camera
        folder = savedInstanceState?.getString(FOLDER)?.let(Uri::parse) ?: saved.folder

        val networks = findViewById<MaterialButtonToggleGroup>(R.id.receiveNetwork)
        val process = findViewById<MaterialSwitch>(R.id.receiveProcess)
        val delete = findViewById<MaterialSwitch>(R.id.receiveDelete)
        fun showFields() {
            val hotspot = networks.checkedButtonId == R.id.receiveHotspot
            findViewById<View>(R.id.receiveWifiFields).isVisible = !hotspot
            findViewById<TextView>(R.id.receiveNetworkHint).setText(if (hotspot) R.string.receive_hotspot_hint else R.string.receive_wifi_hint)
            findViewById<View>(R.id.receiveProcessFields).isVisible = process.isChecked
        }
        if (savedInstanceState == null) {
            networks.check(if (saved.hotspot) R.id.receiveHotspot else R.id.receiveWifi)
            text(R.id.receiveSsid).text = saved.ssid.ifEmpty { currentSsid().orEmpty() }
            text(R.id.receivePassword).text = saved.password
            text(R.id.receiveLimit).text = saved.limitPercent.toString()
            text(R.id.receivePart).text = BigDecimal(saved.partBytes).divide(BigDecimal(ReceiveSettings.GB)).toPlainString()
            process.isChecked = saved.process
            delete.isChecked = saved.deleteFromCamera
        }
        networks.addOnButtonCheckedListener { _, _, _ -> showFields() }
        process.setOnCheckedChangeListener { _, _ -> showFields() }
        delete.setOnClickListener {
            if (delete.isChecked) {
                delete.isChecked = false
                AlertDialog.Builder(this).setTitle(R.string.receive_delete)
                    .setMessage(R.string.receive_delete_confirm)
                    .setPositiveButton(R.string.receive_delete_accept) { _, _ -> delete.isChecked = true }
                    .setNegativeButton(R.string.cancel, null).show()
            }
        }
        findViewById<View>(R.id.receiveFolder).setOnClickListener { folderPicker.launch(folder) }
        findViewById<View>(R.id.receiveRetry).setOnClickListener { ReceiveService.retry(this) }
        findViewById<View>(R.id.receiveSwitch).setOnClickListener {
            // Remote holds the Bluetooth link needed to change the camera's settings.
            if (GpsSyncState.locked) toast(R.string.receive_remote_first)
            else if (ReceiveService.active) ReceiveService.stop(this) else start()
        }
        showFields()
        showFolder()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { ReceiveService.state.collect(::render) }
        }
    }

    override fun onStop() {
        super.onStop()
        // Leaving to disconnect Remote must not lose the form.
        if (!ReceiveService.active) settings.values = entered()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(FOLDER, folder?.toString())
    }

    private fun text(id: Int) = findViewById<TextView>(id)

    private fun toast(message: Int) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun showFolder() {
        text(R.id.receiveFolder).text = folder?.let {
            getString(R.string.prep_target, DocumentsContract.getTreeDocumentId(it).substringAfterLast('/'))
        } ?: getString(R.string.prep_folder)
    }

    private fun render(state: ReceiveService.State) {
        val on = state.phase != ReceiveService.Phase.OFF
        text(R.id.receiveStatus).text = ReceiveService.describe(this, state)
        text(R.id.receiveSwitch).apply {
            setText(if (on) R.string.receive_stop else R.string.receive_start)
            isEnabled = state.phase != ReceiveService.Phase.STOPPING
        }
        findViewById<View>(R.id.receiveRetry).isVisible = on && state.unprocessed > 0
        enable(findViewById(R.id.receiveSettings), !on)
    }

    private fun enable(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        if (view is ViewGroup) view.children.forEach { enable(it, enabled) }
    }

    private fun entered() = ReceiveSettings.Values(
        camera,
        findViewById<MaterialButtonToggleGroup>(R.id.receiveNetwork).checkedButtonId == R.id.receiveHotspot,
        text(R.id.receiveSsid).text.toString(),
        text(R.id.receivePassword).text.toString(),
        text(R.id.receiveLimit).text.toString().toIntOrNull() ?: 0,
        findViewById<MaterialSwitch>(R.id.receiveProcess).isChecked,
        text(R.id.receivePart).text.toString().toBigDecimalOrNull()?.let { (it * BigDecimal(ReceiveSettings.GB)).toLong() } ?: 0,
        folder,
        findViewById<MaterialSwitch>(R.id.receiveDelete).isChecked,
    )

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun required() = buildList {
        if (Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT)
        if (entered().hotspot) add(
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION,
        )
    }

    private fun start() {
        val values = entered()
        val problem = when {
            values.limitPercent !in 1..99 -> R.string.receive_bad_limit
            !values.hotspot && values.ssid.isBlank() -> R.string.receive_bad_network
            values.process && values.folder == null -> R.string.receive_bad_folder
            values.process && values.partBytes < ReceiveSettings.MIN_PART -> R.string.receive_bad_part
            else -> null
        }
        if (problem != null) return toast(problem)
        val wanted = required() + if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()
        if (wanted.all(::granted)) confirmStart() else permissions.launch(wanted.toTypedArray())
    }

    private fun confirmStart() {
        AlertDialog.Builder(this).setTitle(R.string.receive_title)
            .setMessage(R.string.receive_notice)
            .setPositiveButton(R.string.receive_start) { _, _ ->
                settings.values = entered()
                ReceiveService.start(this)
            }
            .setNegativeButton(R.string.cancel, null).show()
    }

    companion object {
        private const val CAMERA = "camera"
        private const val FOLDER = "folder"

        fun open(context: Context, camera: String) =
            context.startActivity(Intent(context, ReceiveActivity::class.java).putExtra(CAMERA, camera))
    }
}
