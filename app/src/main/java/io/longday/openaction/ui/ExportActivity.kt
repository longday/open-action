package io.longday.openaction.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.format.Formatter
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.View
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.progressindicator.LinearProgressIndicator
import io.longday.openaction.R
import io.longday.openaction.export.Clip
import io.longday.openaction.export.ExportPlan
import io.longday.openaction.export.ExportService
import io.longday.openaction.export.ExportState
import io.longday.openaction.export.ExportState.Phase
import io.longday.openaction.export.ExportStore
import io.longday.openaction.export.Scenario
import java.math.BigDecimal
import java.text.NumberFormat
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.launch

/** Scenarios, the plan of a started one and its progress. */
class ExportActivity : AppCompatActivity() {
    private val store by lazy { ExportStore(this) }
    private val usb = UsbAccess(this)
    private var plan: ExportPlan? = null
    private var incomplete = false
    private lateinit var files: ExportFiles

    // Progress is also shown here, so a refusal does not block the run.
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        starting?.let { (scenario, overUsb) -> connect(scenario, overUsb) }
        starting = null
    }
    private var starting: Pair<Scenario, Boolean>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        usb.restore(savedInstanceState)
        setPanelContent(R.layout.activity_export, R.id.exportRoot, R.id.exportToolbar)
        files = ExportFiles(findViewById(R.id.exportFiles))
        findViewById<View>(R.id.exportNew).setOnClickListener { ScenarioActivity.open(this, null) }
        findViewById<View>(R.id.exportStop).setOnClickListener { ExportService.stop(this) }
        findViewById<View>(R.id.exportCancel).setOnClickListener { ExportService.stop(this) }
        findViewById<View>(R.id.exportProcess).setOnClickListener { ExportService.process(this) }
        val list = findViewById<ListView>(R.id.exportClips)
        list.setOnItemClickListener { _, _, _, _ -> plan?.let(::showSelection) }
        findViewById<View>(R.id.exportToggle).setOnClickListener {
            plan?.let { select(it, if (list.checkedItemCount == 0) it.proposal().size else 0) }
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
        usb.save(outState)
    }

    private fun text(id: Int) = findViewById<TextView>(id)

    private fun size(bytes: Long) = Formatter.formatShortFileSize(this, bytes)

    private fun render(state: ExportState) {
        val idle = state.phase == Phase.OFF
        val planned = state.plan != null
        text(R.id.exportStatus).text = state.describe(this)
        findViewById<View>(R.id.exportCard).isVisible = !planned && text(R.id.exportStatus).text.isNotEmpty()
        showProgress(state)
        files.show(state.files)
        findViewById<View>(R.id.exportStop).apply {
            isVisible = !idle
            isEnabled = state.phase != Phase.STOPPING
        }
        findViewById<View>(R.id.exportScenarios).isVisible = idle
        findViewById<View>(R.id.exportPlan).isVisible = planned
        if (idle) showScenarios()
        if (state.plan !== plan) {
            plan = state.plan
            incomplete = state.incomplete
            plan?.let(::showPlan)
        }
    }

    private fun showProgress(state: ExportState) {
        val transferring = state.phase == Phase.TRANSFER || state.phase == Phase.LIMIT
        findViewById<LinearProgressIndicator>(R.id.exportProgress).apply {
            val unknown = !transferring || state.totalBytes == 0L
            if (isIndeterminate != unknown) {
                // The indicator refuses to change its mode while it is visible.
                isVisible = false
                isIndeterminate = unknown
            }
            isVisible = state.phase != Phase.OFF
            if (!unknown) setProgressCompat((state.doneBytes * max / state.totalBytes).toInt(), false)
        }
        findViewById<View>(R.id.exportAmounts).isVisible = transferring
        text(R.id.exportBytes).text = getString(R.string.export_bytes, size(state.doneBytes), size(state.totalBytes))
        text(R.id.exportSpeed).text = state.speed?.takeIf { state.phase == Phase.TRANSFER }?.let { getString(R.string.export_speed, size(it)) }
        text(R.id.exportLeft).apply {
            // It keeps its line until the time is known, so the screen does not move.
            isVisible = transferring
            text = if (state.leftMs > 0) getString(R.string.export_time_left, duration(state.leftMs)) else ""
        }
    }

    private fun showPlan(plan: ExportPlan) {
        text(R.id.exportFound).text = getString(R.string.export_found, plan.clips.size, size(plan.clips.sumOf { it.bytes }))
        text(R.id.exportRoom).text = size(maxOf(plan.room, 0))
        findViewById<ListView>(R.id.exportClips).adapter = ArrayAdapter(this, R.layout.item_clip, plan.clips.map(::label))
        select(plan, plan.proposal().size)
    }

    /** Files are known by the time of recording. The name helps to find the file later. */
    private fun label(clip: Clip): CharSequence {
        val time = clip.time?.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withLocale(resources.configuration.locales[0]))
        val details = if (time == null) size(clip.bytes) else "${size(clip.bytes)} · ${clip.name}"
        return SpannableStringBuilder(time ?: clip.name).apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val start = append('\n').length
            append(details)
            setSpan(RelativeSizeSpan(.8f), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(getColor(R.color.panel_muted)), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /** Checks the [count] oldest clips. */
    private fun select(plan: ExportPlan, count: Int) {
        val list = findViewById<ListView>(R.id.exportClips)
        for (index in plan.clips.indices) list.setItemChecked(index, index < count)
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
        val proposal = plan.proposal()
        text(R.id.exportNeededLabel).text = getString(R.string.export_needed, clips.size, plan.clips.size)
        text(R.id.exportNeeded).apply {
            text = size(needed)
            setTextColor(getColor(if (fits) R.color.panel_ink else R.color.panel_warning))
        }
        val missing = if (fits && proposal.isEmpty()) plan.needed(plan.clips.take(1)) - plan.room else needed - plan.room
        text(R.id.exportNotice).apply {
            text = listOfNotNull(
                if (incomplete) getString(R.string.export_incomplete) else null,
                when {
                    missing > 0 -> getString(R.string.export_over, size(missing))
                    proposal.size < plan.clips.size -> getString(R.string.export_partial)
                    else -> null
                },
            ).joinToString("\n")
            setTextColor(getColor(if (missing > 0 || incomplete) R.color.panel_warning else R.color.panel_muted))
            isVisible = text.isNotEmpty()
        }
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
            row.findViewById<TextView>(R.id.scenarioName).text = scenario.name.ifEmpty { getString(R.string.export_scenario) }
            row.findViewById<TextView>(R.id.scenarioSummary).text = summary(scenario)
            row.findViewById<View>(R.id.scenarioDeletes).isVisible = scenario.delete
            row.findViewById<View>(R.id.scenarioWifi).setOnClickListener { start(scenario, overUsb = false) }
            row.findViewById<View>(R.id.scenarioUsb).setOnClickListener { start(scenario, overUsb = true) }
            row.findViewById<View>(R.id.scenarioEdit).setOnClickListener { ScenarioActivity.open(this, scenario.id) }
            rows.addView(row)
        }
    }

    private fun summary(scenario: Scenario) = buildList {
        add(getString(R.string.export_sum_limit, scenario.limitPercent))
        add(getString(R.string.prep_target, scenario.folder?.let(::folderName) ?: getString(R.string.export_folder_default)))
        if (scenario.gps) add(getString(R.string.export_gps))
        scenario.gapMeters?.let { add(getString(R.string.export_sum_gap, NumberFormat.getInstance().format(it))) }
        scenario.partBytes?.let {
            // The size is exact, so no digits are dropped.
            val number = NumberFormat.getInstance().apply { maximumFractionDigits = 9 }
            add(getString(R.string.export_sum_split, number.format(BigDecimal(it).divide(BigDecimal(Scenario.GB)))))
        }
    }.joinToString("\n")

    private fun start(scenario: Scenario, overUsb: Boolean) {
        if (scenario.folder != null && !folderReady(scenario.folder)) return showMessage(R.string.export_fail_folder)
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) {
            starting = scenario to overUsb
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else connect(scenario, overUsb)
    }

    private fun connect(scenario: Scenario, overUsb: Boolean) {
        if (overUsb) usb.start(scenario)
        else startActivity(Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(SCENARIO, scenario.id).putExtra(CAMERA, intent.getStringExtra(CAMERA)))
    }

    private fun folderReady(folder: String) =
        contentResolver.persistedUriPermissions.any { it.uri.toString() == folder && it.isWritePermission }

    companion object {
        const val SCENARIO = "export_scenario"
        const val CAMERA = "export_camera"

        fun open(context: Context, camera: String?) =
            context.startActivity(Intent(context, ExportActivity::class.java).putExtra(CAMERA, camera))

        internal fun gigabytes(bytes: Long): String =
            BigDecimal(bytes).divide(BigDecimal(Scenario.GB)).stripTrailingZeros().toPlainString()

        /** The size the owner typed, with a point or a comma. Null when it is not a usable part size. */
        internal fun bytes(gigabytes: String): Long? = gigabytes.replace(',', '.').toBigDecimalOrNull()
            ?.multiply(BigDecimal(Scenario.GB))?.takeIf { it >= BigDecimal(Scenario.MIN_PART) && it < BigDecimal(Long.MAX_VALUE) }?.toLong()

        /** Android names a folder "volume:path". The volume means nothing to the owner. */
        internal fun folderName(folder: String): String =
            DocumentsContract.getTreeDocumentId(folder.toUri()).substringAfter(':')
    }
}
