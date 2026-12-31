package io.longday.openaction.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.format.Formatter
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.MenuItem
import android.view.View
import android.widget.ArrayAdapter
import android.widget.FrameLayout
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
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.textview.MaterialTextView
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
    /** What the filters leave of the plan, in the order of the list. */
    private var shown = emptyList<Clip>()
    /** Names of the originals by location. */
    private var names = emptyMap<String, String>()
    /** Locations of the originals that have a preview in the plan. */
    private var paired = emptySet<String?>()
    private var incomplete = false
    private lateinit var run: ExportRun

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
        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            // Stacked, the totals would leave no height for the list.
            findViewById<LinearLayout>(R.id.exportPlan).orientation = LinearLayout.HORIZONTAL
            findViewById<View>(R.id.exportTotals).layoutParams =
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2f).apply { marginEnd = (16 * resources.displayMetrics.density).toInt() }
            findViewById<View>(R.id.exportChoice).layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 3f)
            val selection = findViewById<View>(R.id.exportSelection)
            findViewById<LinearLayout>(R.id.exportChoice).removeView(selection)
            findViewById<LinearLayout>(R.id.exportTotals).addView(selection)
        }
        run = ExportRun(findViewById(R.id.exportCard), scrolls = false)
        findViewById<View>(R.id.exportNew).setOnClickListener { ScenarioActivity.open(this, null) }
        findViewById<View>(R.id.exportCancel).setOnClickListener { ExportService.stop(this) }
        findViewById<View>(R.id.exportProcess).setOnClickListener { ExportService.process(this) }
        findViewById<MaterialToolbar>(R.id.exportToolbar).menu.add(R.string.export_history)
            .setOnMenuItemClickListener {
                HistoryActivity.open(this)
                true
            }.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        val list = findViewById<ListView>(R.id.exportClips)
        list.setOnItemClickListener { _, _, position, _ ->
            val location = shown[position].location
            plan?.let { pick(it, if (list.isItemChecked(position)) it.picked.orEmpty() + location else it.picked.orEmpty() - location) }
        }
        filter.addOnButtonCheckedListener { _, _, checked -> if (checked) plan?.let(::showClips) }
        findViewById<View>(R.id.exportSelect).setOnClickListener {
            plan?.let { pick(it, it.picked.orEmpty() + shown.map(Clip::location)) }
        }
        findViewById<View>(R.id.exportClear).setOnClickListener {
            plan?.let { pick(it, it.picked.orEmpty() - shown.mapTo(HashSet(), Clip::location)) }
        }
        findViewById<View>(R.id.exportConfirm).setOnClickListener { plan?.let { ExportService.confirm(it.picked.orEmpty()) } }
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

    private val filter get() = findViewById<MaterialButtonToggleGroup>(R.id.exportFilter)

    private fun text(id: Int) = findViewById<TextView>(id)

    private fun size(bytes: Long) = Formatter.formatShortFileSize(this, bytes)

    private fun render(state: ExportState) {
        val idle = state.phase == Phase.OFF
        val planned = state.plan != null
        findViewById<View>(R.id.exportCard).isVisible = run.show(state) && !planned
        findViewById<View>(R.id.exportScenarios).isVisible = idle
        findViewById<View>(R.id.exportPlan).isVisible = planned
        if (idle) showScenarios()
        if (state.plan !== plan) {
            plan = state.plan
            incomplete = state.incomplete
            plan?.let(::showPlan)
        }
    }

    private fun showPlan(plan: ExportPlan) {
        text(R.id.exportFound).text = getString(R.string.export_listed, plan.clips.size, plan.fresh.size)
        text(R.id.exportRoom).text = size(maxOf(plan.room, 0))
        text(R.id.exportConfirmAll).text = getString(R.string.export_confirm, plan.clips.size)
        reserve(R.id.exportNeededLabel, listOf(getString(R.string.export_needed, plan.clips.size, plan.clips.size)))
        reserve(R.id.exportNeeded, sizesUpTo(plan.clips.sumOf { it.bytes }), R.style.TextAppearance_OpenAction_Title)
        reserve(R.id.exportTemporary, sizesUpTo(plan.temporary(plan.clips)).map { getString(R.string.export_temporary, it) })
        val proposal = plan.proposal()
        val missing = plan.needed(plan.clips) - plan.room
        reserve(R.id.exportNotice, (sizesUpTo(missing).map { getString(R.string.export_over_selected, it) } + listOfNotNull(
            if (plan.exported.isNotEmpty()) getString(R.string.export_again) else null,
            waitingNotice(plan, proposal, proposal),
        )).map(::notice).ifEmpty { listOf(notice(null)) }.filter(String::isNotEmpty))
        if (plan.picked == null) {
            plan.picked = plan.proposal().mapTo(HashSet()) { it.location }
            // The filter of an earlier run would hide files without a reason.
            filter.check(R.id.exportAll)
        }
        showClips(plan)
    }

    /** Keeps room for the tallest of [texts], so the list below does not move while files are chosen. */
    private fun reserve(id: Int, texts: List<String>, appearance: Int = R.style.TextAppearance_OpenAction_Hint) {
        val shown = text(id)
        val frame = shown.parent as FrameLayout
        frame.removeAllViews()
        frame.addView(shown)
        for (text in texts) frame.addView(MaterialTextView(this).apply {
            setTextAppearance(appearance)
            this.text = text
            visibility = View.INVISIBLE
        })
    }

    /** The longest ways to write a size up to [bytes]: "999 MB" is longer than "12 GB". */
    private fun sizesUpTo(bytes: Long) =
        if (bytes <= 0) emptyList() else listOf(bytes, 999_000_000_000, 999_000_000).filter { it <= bytes }.map(::size)

    private fun notice(message: String?) =
        listOfNotNull(if (incomplete) getString(R.string.export_incomplete) else null, message).joinToString("\n")

    /** About new files that stay on the camera. */
    private fun waitingNotice(plan: ExportPlan, clips: List<Clip>, proposal: List<Clip>) = when {
        plan.fresh.isEmpty() -> getString(R.string.export_nothing)
        proposal.isEmpty() -> getString(R.string.export_over, size(plan.needed(plan.fresh.take(1)) - plan.room))
        proposal.size < plan.fresh.size && clips == proposal -> getString(R.string.export_partial)
        else -> null
    }

    private fun showClips(plan: ExportPlan) {
        val filtered = when (filter.checkedButtonId) {
            R.id.exportFresh -> plan.fresh
            R.id.exportExported -> plan.clips.filter { it.location in plan.exported }
            else -> plan.clips
        }
        // The copy starts with the preview, but the owner looks for the original first.
        val previews = filtered.filter { it.previewOf != null }.associateBy { it.previewOf }
        val originals = filtered.filter { it.previewOf == null }
        val own = originals.mapTo(HashSet()) { it.location }
        shown = filtered.mapNotNull { if (it.previewOf in own) null else it }.flatMap { listOfNotNull(it, previews[it.location]) }
        names = plan.clips.filter { it.previewOf == null }.associate { it.location to it.name }
        paired = plan.clips.mapNotNullTo(HashSet()) { it.previewOf }
        val list = findViewById<ListView>(R.id.exportClips)
        list.adapter = ArrayAdapter(this, R.layout.item_clip, shown.map { label(plan, it) })
        pick(plan, plan.picked.orEmpty())
        // New files can follow many exported ones.
        list.setSelection(maxOf(0, shown.indexOfFirst { it.location in plan.picked.orEmpty() }))
    }

    /** Files are known by the time of recording. The name helps to find the file later. */
    private fun label(plan: ExportPlan, clip: Clip): CharSequence {
        val time = clip.time?.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withLocale(resources.configuration.locales[0]))
        val kind = getString(if (clip.previewOf == null) R.string.export_kind_original else R.string.export_kind_preview)
        val original = names[clip.previewOf]
        val details = listOfNotNull(
            size(clip.bytes),
            if (original != null) getString(R.string.export_preview_of, original) else clip.name.takeIf { time != null },
        ).joinToString(" · ")
        return SpannableStringBuilder(time ?: clip.name).apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            // An original needs the mark only next to its preview.
            if (clip.previewOf != null || clip.location in paired) {
                val mark = append("  ").length
                append(kind)
                setSpan(RelativeSizeSpan(.85f), mark, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(ForegroundColorSpan(getColor(if (clip.previewOf == null) R.color.panel_accent else R.color.panel_muted)),
                    mark, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val start = append('\n').length
            append(details)
            append('\n')
            val exported = plan.exported[clip.location]
            append(when {
                exported != null -> getString(R.string.export_clip_exported_at, HistoryActivity.date(this@ExportActivity, exported))
                clip.location in plan.exported -> getString(R.string.export_clip_exported)
                else -> getString(R.string.export_clip_new)
            })
            setSpan(RelativeSizeSpan(.85f), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(getColor(R.color.panel_muted)), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun pick(plan: ExportPlan, locations: Set<String>) {
        plan.picked = locations
        val list = findViewById<ListView>(R.id.exportClips)
        shown.forEachIndexed { index, clip -> list.setItemChecked(index, clip.location in locations) }
        showSelection(plan)
    }

    private fun showSelection(plan: ExportPlan) {
        val clips = plan.clips.filter { it.location in plan.picked.orEmpty() }
        val needed = plan.needed(clips)
        val fits = needed <= plan.room
        val proposal = plan.proposal()
        text(R.id.exportNeededLabel).text = getString(R.string.export_needed, clips.size, plan.clips.size)
        text(R.id.exportNeeded).apply {
            text = size(clips.sumOf { it.bytes })
            setTextColor(getColor(if (fits) R.color.panel_ink else R.color.panel_warning))
        }
        text(R.id.exportTemporary).apply {
            val temporary = plan.temporary(clips)
            isVisible = temporary > 0
            text = getString(R.string.export_temporary, size(temporary))
            setTextColor(getColor(if (fits) R.color.panel_muted else R.color.panel_warning))
        }
        val again = clips.any { it.location in plan.exported }
        val noRoom = !fits || !again && proposal.isEmpty() && plan.fresh.isNotEmpty()
        text(R.id.exportNotice).apply {
            text = notice(when {
                !fits -> getString(R.string.export_over_selected, size(needed - plan.room))
                again -> getString(R.string.export_again)
                else -> waitingNotice(plan, clips, proposal)
            })
            setTextColor(getColor(if (noRoom || incomplete) R.color.panel_warning else R.color.panel_muted))
            isVisible = text.isNotEmpty()
        }
        text(R.id.exportConfirm).apply {
            text = getString(R.string.export_confirm, clips.size)
            isEnabled = clips.isNotEmpty() && fits
        }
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
            row.findViewById<View>(R.id.scenarioDeletes).isVisible = scenario.deletes
            row.findViewById<View>(R.id.scenarioPartsOnly).isVisible = scenario.deletes && scenario.partBytes != null
            row.findViewById<View>(R.id.scenarioWifi).setOnClickListener { start(scenario, overUsb = false) }
            row.findViewById<View>(R.id.scenarioUsb).setOnClickListener { start(scenario, overUsb = true) }
            row.findViewById<View>(R.id.scenarioEdit).setOnClickListener { ScenarioActivity.open(this, scenario.id) }
            rows.addView(row)
        }
    }

    private fun summary(scenario: Scenario) = buildList {
        if (scenario.files != Scenario.Files.ORIGINALS) add(getString(R.string.export_sum_files, getString(
            if (scenario.files == Scenario.Files.BOTH) R.string.export_files_both else R.string.export_files_previews)))
        if (scenario.deletes && scenario.files == Scenario.Files.ORIGINALS && !scenario.deletePreviews) add(getString(R.string.export_sum_keep_previews))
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
