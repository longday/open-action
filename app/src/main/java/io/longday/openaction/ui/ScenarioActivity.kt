package io.longday.openaction.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.materialswitch.MaterialSwitch
import io.longday.openaction.R
import io.longday.openaction.export.ExportStore
import io.longday.openaction.export.Scenario
import java.math.BigDecimal
import java.util.UUID

/** Creates or changes one scenario. */
class ScenarioActivity : AppCompatActivity() {
    private val store by lazy { ExportStore(this) }
    private lateinit var id: String
    private var folder: String? = null

    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) {
            contentResolver.takePersistableUriPermission(
                tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
            folder = tree.toString()
            showFolder()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_scenario)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.scenarioRoot)) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or
                WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        findViewById<MaterialToolbar>(R.id.scenarioToolbar).setNavigationOnClickListener { finish() }
        val saved = store.scenario(intent.getStringExtra(ID))
        val shown = saved ?: Scenario("", "")
        id = saved?.id ?: savedInstanceState?.getString(ID) ?: UUID.randomUUID().toString()
        folder = if (savedInstanceState == null) shown.folder else savedInstanceState.getString(FOLDER)

        val connection = findViewById<MaterialButtonToggleGroup>(R.id.scenarioConnection)
        val process = findViewById<MaterialSwitch>(R.id.scenarioProcess)
        val delete = findViewById<MaterialSwitch>(R.id.scenarioDelete)
        fun showFields() {
            text(R.id.scenarioConnectionHint).setText(if (usb()) R.string.export_usb_hint else R.string.export_wifi_hint)
            findViewById<View>(R.id.scenarioProcessFields).isVisible = process.isChecked
        }
        if (savedInstanceState == null) {
            text(R.id.scenarioNameInput).text = shown.name
            connection.check(if (shown.usb) R.id.scenarioUsb else R.id.scenarioWifi)
            text(R.id.scenarioLimit).text = shown.limitPercent.toString()
            text(R.id.scenarioPart).text = ExportActivity.gigabytes(shown.partBytes)
            process.isChecked = shown.process
            delete.isChecked = shown.delete
        }
        connection.addOnButtonCheckedListener { _, _, _ -> showFields() }
        process.setOnCheckedChangeListener { _, _ -> showFields() }
        delete.setOnClickListener {
            if (delete.isChecked) {
                delete.isChecked = false
                AlertDialog.Builder(this).setTitle(R.string.export_delete)
                    .setMessage(R.string.export_delete_confirm)
                    .setPositiveButton(R.string.export_delete_accept) { _, _ -> delete.isChecked = true }
                    .setNegativeButton(R.string.cancel, null).show()
            }
        }
        findViewById<View>(R.id.scenarioFolder).setOnClickListener { folderPicker.launch(folder?.let(Uri::parse)) }
        findViewById<View>(R.id.scenarioSave).setOnClickListener { save() }
        findViewById<View>(R.id.scenarioRemove).apply {
            isVisible = saved != null
            setOnClickListener {
                AlertDialog.Builder(this@ScenarioActivity).setMessage(R.string.export_remove_confirm)
                    .setPositiveButton(R.string.export_remove) { _, _ ->
                        store.remove(this@ScenarioActivity.id)
                        finish()
                    }.setNegativeButton(R.string.cancel, null).show()
            }
        }
        showFields()
        showFolder()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(ID, id)
        outState.putString(FOLDER, folder)
    }

    private fun text(id: Int) = findViewById<TextView>(id)

    private fun usb() = findViewById<MaterialButtonToggleGroup>(R.id.scenarioConnection).checkedButtonId == R.id.scenarioUsb

    private fun showFolder() {
        text(R.id.scenarioFolder).text = if (folder == null) getString(R.string.prep_folder)
            else getString(R.string.prep_target, ExportActivity.folderName(folder))
    }

    private fun save() {
        val scenario = Scenario(
            id,
            text(R.id.scenarioNameInput).text.toString().trim()
                .ifEmpty { getString(if (usb()) R.string.export_usb else R.string.export_wifi) },
            usb(),
            text(R.id.scenarioLimit).text.toString().toIntOrNull() ?: 0,
            findViewById<MaterialSwitch>(R.id.scenarioProcess).isChecked,
            text(R.id.scenarioPart).text.toString().toBigDecimalOrNull()?.let { (it * BigDecimal(Scenario.GB)).toLong() } ?: 0,
            folder,
            findViewById<MaterialSwitch>(R.id.scenarioDelete).isChecked,
        )
        val problem = when {
            scenario.limitPercent !in 1..99 -> R.string.export_bad_limit
            scenario.partBytes < Scenario.MIN_PART -> R.string.export_bad_part.takeIf { scenario.process }
            scenario.process && scenario.folder == null -> R.string.export_bad_folder
            else -> null
        }
        if (problem != null) return Toast.makeText(this, problem, Toast.LENGTH_LONG).show()
        store.save(scenario)
        finish()
    }

    companion object {
        private const val ID = "id"
        private const val FOLDER = "folder"

        fun open(context: Context, id: String?) =
            context.startActivity(Intent(context, ScenarioActivity::class.java).putExtra(ID, id))
    }
}
