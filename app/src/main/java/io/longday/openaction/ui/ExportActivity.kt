package io.longday.openaction.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.DocumentsContract
import android.text.format.Formatter
import android.view.View
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.appbar.MaterialToolbar
import io.longday.openaction.R
import io.longday.openaction.export.Clip
import io.longday.openaction.export.ExportPlan
import io.longday.openaction.export.ExportService
import io.longday.openaction.export.ExportService.Phase
import io.longday.openaction.export.ExportStore
import io.longday.openaction.export.Scenario
import io.longday.openaction.export.UsbSource
import java.math.BigDecimal
import java.text.NumberFormat
import kotlinx.coroutines.launch

/** Scenarios, the plan of a started one and its progress. */
class ExportActivity : AppCompatActivity() {
    private val store by lazy { ExportStore(this) }
    private var plan: ExportPlan? = null

    /** The USB start that waits for Android's folder dialog. */
    private var waiting: String? = null
    private var selected: List<String> = emptyList()

    private val access = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val tree = result.data?.data
        val scenario = store.scenario(waiting)
        waiting = null
        if (tree != null && scenario != null) {
            contentResolver.takePersistableUriPermission(
                tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
            val drive = volume(tree)
            if (drive in selected) startUsb(scenario) else message(R.string.export_usb_other)
        }
    }
    // Progress is also shown here, so a refusal does not block the run.
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        starting?.let(::connect)
        starting = null
    }
    private var starting: Scenario? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        waiting = savedInstanceState?.getString(WAITING)
        selected = savedInstanceState?.getStringArrayList(SELECTED).orEmpty()
        setContentView(R.layout.activity_export)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.exportRoot)) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        findViewById<MaterialToolbar>(R.id.exportToolbar).setNavigationOnClickListener { finish() }
        findViewById<View>(R.id.exportNew).setOnClickListener { ScenarioActivity.open(this, null) }
        findViewById<View>(R.id.exportStop).setOnClickListener { ExportService.stop(this) }
        findViewById<View>(R.id.exportProcess).setOnClickListener { ExportService.process(this) }
        val list = findViewById<ListView>(R.id.exportClips)
        list.setOnItemClickListener { _, _, _, _ -> plan?.let(::showSelection) }
        findViewById<View>(R.id.exportToggle).setOnClickListener {
            plan?.let {
                val suggested = if (list.checkedItemCount == 0) it.proposal().size else 0
                for (index in it.clips.indices) list.setItemChecked(index, index < suggested)
                showSelection(it)
            }
        }
        findViewById<View>(R.id.exportConfirm).setOnClickListener {
            plan?.let { ExportService.confirm(picked(it).mapTo(HashSet()) { clip -> clip.location }) }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { ExportService.state.collect(::render) }
        }
    }

    override fun onResume() {
        super.onResume()
        ExportService.resume(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(WAITING, waiting)
        outState.putStringArrayList(SELECTED, ArrayList(selected))
    }

    private fun text(id: Int) = findViewById<TextView>(id)

    private fun size(bytes: Long) = Formatter.formatShortFileSize(this, bytes)

    private fun message(text: Int) {
        AlertDialog.Builder(this).setMessage(text).setPositiveButton(android.R.string.ok, null).show()
    }

    private fun render(state: ExportService.State) {
        val idle = state.phase == Phase.OFF
        val status = ExportService.describe(this, state)
        text(R.id.exportStatus).apply {
            text = status
            isVisible = status.isNotEmpty()
        }
        findViewById<ProgressBar>(R.id.exportProgress).apply {
            isVisible = !idle && state.phase != Phase.PLANNED
            isIndeterminate = state.phase != Phase.TRANSFER || state.totalBytes == 0L
            if (!isIndeterminate) progress = (state.doneBytes * max / state.totalBytes).toInt()
        }
        text(R.id.exportBytes).apply {
            isVisible = state.phase == Phase.TRANSFER || state.phase == Phase.LIMIT
            text = getString(R.string.export_bytes, size(state.doneBytes), size(state.totalBytes)) +
                if (state.leftMs > 0) "\n" + getString(R.string.export_time_left, duration(state.leftMs)) else ""
        }
        findViewById<View>(R.id.exportStop).apply {
            isVisible = !idle
            isEnabled = state.phase != Phase.STOPPING
        }
        findViewById<View>(R.id.exportScenarios).isVisible = idle
        findViewById<View>(R.id.exportPlan).isVisible = state.plan != null
        if (idle) showScenarios()
        if (state.plan !== plan) {
            plan = state.plan
            plan?.let(::showPlan)
        }
    }

    private fun showPlan(plan: ExportPlan) {
        val list = findViewById<ListView>(R.id.exportClips)
        val proposal = plan.proposal().size
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_multiple_choice,
            plan.clips.map { getString(R.string.export_clip, it.name, size(it.bytes)) })
        for (index in 0 until proposal) list.setItemChecked(index, true)
        showSelection(plan)
    }

    private fun picked(plan: ExportPlan): List<Clip> {
        val checked = findViewById<ListView>(R.id.exportClips).checkedItemPositions
        return plan.clips.filterIndexed { index, _ -> checked[index] }
    }

    private fun showSelection(plan: ExportPlan) {
        val clips = picked(plan)
        val needed = plan.needed(clips)
        val fits = needed <= plan.room
        val room = maxOf(plan.room, 0)
        text(R.id.exportSummary).text = buildList {
            add(getString(R.string.export_found, plan.clips.size, size(plan.clips.sumOf { it.bytes })))
            add(getString(R.string.export_selected, clips.size, size(needed), size(room)))
            if (!fits) add(getString(R.string.export_over, size(needed - plan.room)))
            else if (plan.proposal().isEmpty()) {
                add(getString(R.string.export_over, size(plan.needed(plan.clips.take(1)) - plan.room)))
            } else if (plan.proposal().size < plan.clips.size) add(getString(R.string.export_partial))
        }.joinToString("\n")
        text(R.id.exportToggle).setText(if (clips.isEmpty()) R.string.export_suggested else R.string.export_clear)
        text(R.id.exportConfirm).apply {
            text = getString(R.string.export_confirm, clips.size)
            isEnabled = clips.isNotEmpty() && fits
        }
    }

    private fun duration(ms: Long): String {
        val minutes = maxOf(1, ms / 60_000)
        val parts = listOf(Measure(minutes / 60, MeasureUnit.HOUR), Measure(minutes % 60, MeasureUnit.MINUTE))
        return MeasureFormat.getInstance(resources.configuration.locales[0], MeasureFormat.FormatWidth.SHORT)
            .formatMeasures(*parts.filter { it.number != 0L }.toTypedArray())
    }

    private fun showScenarios() {
        val waitingFiles = store.queue().size
        text(R.id.exportProcess).apply {
            isVisible = waitingFiles > 0
            text = getString(R.string.export_process_waiting, waitingFiles)
        }
        val scenarios = store.scenarios
        findViewById<View>(R.id.exportEmpty).isVisible = scenarios.isEmpty()
        val rows = findViewById<LinearLayout>(R.id.exportRows)
        rows.removeAllViews()
        for (scenario in scenarios) {
            val row = layoutInflater.inflate(R.layout.item_scenario, rows, false)
            row.findViewById<TextView>(R.id.scenarioName).text = scenario.name
            row.findViewById<TextView>(R.id.scenarioSummary).text = summary(scenario)
            row.findViewById<View>(R.id.scenarioStart).setOnClickListener { start(scenario) }
            row.findViewById<View>(R.id.scenarioEdit).setOnClickListener { ScenarioActivity.open(this, scenario.id) }
            rows.addView(row)
        }
    }

    private fun summary(scenario: Scenario) = buildList {
        val connection = getString(if (scenario.usb) R.string.export_usb else R.string.export_wifi)
        if (connection != scenario.name) add(connection)
        add(getString(R.string.export_sum_limit, scenario.limitPercent))
        if (scenario.process) add(getString(R.string.export_sum_process, NumberFormat.getInstance().format(scenario.partBytes.toDouble() / Scenario.GB), folderName(scenario.folder)))
        if (scenario.delete) add(getString(R.string.export_sum_delete))
    }.joinToString("\n")

    private fun start(scenario: Scenario) {
        if (scenario.folder != null && scenario.process && !folderReady(scenario.folder)) return message(R.string.export_fail_folder)
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) {
            starting = scenario
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else connect(scenario)
    }

    private fun connect(scenario: Scenario) {
        if (scenario.usb) chooseDrives(scenario)
        else startActivity(Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(SCENARIO, scenario.id).putExtra(CAMERA, intent.getStringExtra(CAMERA)))
    }

    private fun folderReady(folder: String) =
        contentResolver.persistedUriPermissions.any { it.uri.toString() == folder && it.isWritePermission }

    private fun drives() = getSystemService(StorageManager::class.java).storageVolumes.filter {
        it.isRemovable && it.uuid != null && it.state == Environment.MEDIA_MOUNTED
    }

    private fun volume(tree: Uri) = DocumentsContract.getTreeDocumentId(tree).substringBefore(':')

    /** The phone's own card is removable too, so only the owner can tell the camera apart. */
    private fun chooseDrives(scenario: Scenario) {
        val drives = drives()
        if (drives.size < 2) {
            selected = drives.mapNotNull(StorageVolume::getUuid)
            return if (drives.isEmpty()) message(R.string.export_usb_missing) else startUsb(scenario)
        }
        val checked = BooleanArray(drives.size) { true }
        AlertDialog.Builder(this).setTitle(R.string.export_usb_choose)
            .setMultiChoiceItems(drives.map { it.getDescription(this) }.toTypedArray(), checked) { _, index, on -> checked[index] = on }
            .setPositiveButton(R.string.export_start) { _, _ ->
                selected = drives.filterIndexed { index, _ -> checked[index] }.mapNotNull(StorageVolume::getUuid)
                if (selected.isNotEmpty()) startUsb(scenario)
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun startUsb(scenario: Scenario) {
        if (ExportService.active) return
        val trees = contentResolver.persistedUriPermissions
            .filter { it.isReadPermission && it.isWritePermission && DocumentsContract.isTreeUri(it.uri) }.map { it.uri }
        val granted = selected.map { drive ->
            // The output folder can be on the same drive, so only a folder with recordings counts.
            trees.firstOrNull { volume(it) == drive && UsbSource.hasMedia(contentResolver, it) }
        }
        val missing = selected.zip(granted).firstOrNull { it.second == null }?.first
        if (missing == null) return ExportService.start(this, scenario, UsbSource(contentResolver, granted.filterNotNull()))
        val drive = drives().firstOrNull { it.uuid == missing } ?: return message(R.string.export_usb_missing)
        AlertDialog.Builder(this).setMessage(getString(R.string.export_usb_access, drive.getDescription(this)))
            .setPositiveButton(R.string.export_usb_allow) { _, _ ->
                waiting = scenario.id
                // Android refuses the root of some drives, and the recordings are in this folder.
                val media = DocumentsContract.buildDocumentUri(DRIVES, UsbSource.mediaFolder("$missing:"))
                access.launch(drive.createOpenDocumentTreeIntent().putExtra(DocumentsContract.EXTRA_INITIAL_URI, media))
            }.setNegativeButton(R.string.cancel, null).show()
    }

    companion object {
        const val SCENARIO = "export_scenario"
        const val CAMERA = "export_camera"
        private const val DRIVES = "com.android.externalstorage.documents"
        private const val WAITING = "waiting"
        private const val SELECTED = "selected"

        fun open(context: Context, camera: String?) =
            context.startActivity(Intent(context, ExportActivity::class.java).putExtra(CAMERA, camera))

        internal fun gigabytes(bytes: Long): String =
            BigDecimal(bytes).divide(BigDecimal(Scenario.GB)).stripTrailingZeros().toPlainString()

        /** Android names a folder "volume:path". The volume means nothing to the owner. */
        internal fun folderName(folder: String?): String =
            folder?.let { DocumentsContract.getTreeDocumentId(it.toUri()).substringAfter(':').substringAfterLast('/') }.orEmpty()
    }
}
