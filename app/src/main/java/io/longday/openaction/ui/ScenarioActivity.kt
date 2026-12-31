package io.longday.openaction.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.Formatter
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import io.longday.openaction.R
import io.longday.openaction.export.ExportStore
import io.longday.openaction.export.Scenario
import io.longday.openaction.export.StorageLimit
import java.text.NumberFormat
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
        setPanelContent(R.layout.activity_scenario, R.id.scenarioRoot, R.id.scenarioToolbar)
        val saved = store.scenario(intent.getStringExtra(ID))
        val shown = saved ?: Scenario("", "", gps = true)
        id = saved?.id ?: savedInstanceState?.getString(ID) ?: UUID.randomUUID().toString()
        folder = if (savedInstanceState == null) shown.folder else savedInstanceState.getString(FOLDER)

        val split = findViewById<MaterialSwitch>(R.id.scenarioSplit)
        val gps = findViewById<MaterialSwitch>(R.id.scenarioGps)
        val gap = findViewById<MaterialSwitch>(R.id.scenarioGap)
        val delete = findViewById<MaterialSwitch>(R.id.scenarioDelete)
        val files = findViewById<MaterialButtonToggleGroup>(R.id.scenarioFiles)
        fun showFields() {
            findViewById<View>(R.id.scenarioDeletePanel).isVisible = chosenFiles() != Scenario.Files.PREVIEWS
            findViewById<View>(R.id.scenarioDeletePreviewsField).isVisible = delete.isChecked && chosenFiles() == Scenario.Files.ORIGINALS
            text(R.id.scenarioFilesHint).setText(when (chosenFiles()) {
                Scenario.Files.ORIGINALS -> R.string.export_files_originals_hint
                Scenario.Files.PREVIEWS -> R.string.export_files_previews_hint
                Scenario.Files.BOTH -> R.string.export_files_both_hint
            })
            findViewById<View>(R.id.scenarioPartField).isVisible = split.isChecked
            findViewById<View>(R.id.scenarioPartsOnly).isVisible = split.isChecked && delete.isChecked
            findViewById<View>(R.id.scenarioGapField).isVisible = gps.isChecked
            findViewById<View>(R.id.scenarioMetersField).isVisible = gap.isChecked
        }
        if (savedInstanceState == null) {
            text(R.id.scenarioNameInput).text = shown.name
            limit().value = shown.limitPercent.toFloat()
            text(R.id.scenarioPart).text = ExportActivity.gigabytes(shown.partBytes ?: Scenario.DEFAULT_PART)
            gps.isChecked = shown.gps
            gap.isChecked = shown.gapMeters != null
            text(R.id.scenarioMeters).text = (shown.gapMeters ?: Scenario.DEFAULT_GAP).toString()
            split.isChecked = shown.partBytes != null
            delete.isChecked = shown.delete
            findViewById<MaterialSwitch>(R.id.scenarioDeletePreviews).isChecked = shown.deletePreviews
            files.check(FILES.getValue(shown.files))
        }
        files.addOnButtonCheckedListener { _, _, checked -> if (checked) showFields() }
        limit().addOnChangeListener { _, _, _ -> showLimit() }
        for (switch in listOf(split, gps, gap, delete)) switch.setOnCheckedChangeListener { _, _ -> showFields() }
        delete.setOnClickListener {
            if (delete.isChecked) {
                delete.isChecked = false
                AlertDialog.Builder(this).setTitle(R.string.export_delete)
                    .setMessage(listOfNotNull(R.string.export_delete_confirm, R.string.export_delete_parts.takeIf { split.isChecked })
                        .joinToString("\n\n", transform = ::getString))
                    .setPositiveButton(R.string.export_delete_accept) { _, _ -> delete.isChecked = true }
                    .setNegativeButton(R.string.cancel, null).show()
            }
        }
        findViewById<View>(R.id.scenarioFolder).setOnClickListener { folderPicker.launch(folder?.let(Uri::parse) ?: PHONE_FOLDER) }
        findViewById<View>(R.id.scenarioFolderReset).setOnClickListener {
            folder = null
            showFolder()
        }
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
        // A restored group reports its button only after onCreate.
        if (savedInstanceState == null) showFields()
        showFolder()
    }

    private fun chosenFiles(): Scenario.Files {
        val button = findViewById<MaterialButtonToggleGroup>(R.id.scenarioFiles).checkedButtonId
        return FILES.entries.firstOrNull { it.value == button }?.key ?: Scenario.Files.ORIGINALS
    }

    /** The slider and the switches restore their own state after onCreate. */
    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        showLimit()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(ID, id)
        outState.putString(FOLDER, folder)
    }

    private fun text(id: Int) = findViewById<TextView>(id)

    private fun limit() = findViewById<Slider>(R.id.scenarioLimit)

    private fun showLimit() {
        val percent = limit().value.toInt()
        val room = StorageLimit(noBackupFilesDir.totalSpace, percent).room(noBackupFilesDir.usableSpace)
        text(R.id.scenarioLimitValue).text = NumberFormat.getPercentInstance().format(percent / 100.0)
        text(R.id.scenarioRoom).text = getString(R.string.export_available_now, Formatter.formatShortFileSize(this, maxOf(room, 0)))
    }

    private fun showFolder() {
        text(R.id.scenarioTarget).text = folder?.let(ExportActivity::folderName) ?: getString(R.string.export_folder_default)
        findViewById<View>(R.id.scenarioFolderReset).isVisible = folder != null
    }

    private fun save() {
        val part = if (!findViewById<MaterialSwitch>(R.id.scenarioSplit).isChecked) null
            else ExportActivity.bytes(text(R.id.scenarioPart).text.toString())
                ?: return Toast.makeText(this, R.string.export_bad_part, Toast.LENGTH_LONG).show()
        val gps = findViewById<MaterialSwitch>(R.id.scenarioGps).isChecked
        val gap = if (!gps || !findViewById<MaterialSwitch>(R.id.scenarioGap).isChecked) null
            else text(R.id.scenarioMeters).text.toString().toIntOrNull()?.takeIf { it in 1..Scenario.MAX_GAP }
                ?: return Toast.makeText(this, R.string.export_bad_gap, Toast.LENGTH_LONG).show()
        store.save(Scenario(
            id,
            text(R.id.scenarioNameInput).text.toString().trim(),
            limit().value.toInt(),
            folder,
            gps,
            part,
            findViewById<MaterialSwitch>(R.id.scenarioDelete).isChecked,
            gap,
            chosenFiles(),
            findViewById<MaterialSwitch>(R.id.scenarioDeletePreviews).isChecked,
        ))
        finish()
    }

    companion object {
        private const val ID = "id"
        private const val FOLDER = "folder"
        private val FILES = mapOf(
            Scenario.Files.ORIGINALS to R.id.scenarioOriginals,
            Scenario.Files.PREVIEWS to R.id.scenarioPreviews,
            Scenario.Files.BOTH to R.id.scenarioBoth,
        )

        fun open(context: Context, id: String?) =
            context.startActivity(Intent(context, ScenarioActivity::class.java).putExtra(ID, id))
    }
}
