package io.longday.openaction.ui

import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.TouchDelegate
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import io.longday.openaction.R
import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.DashboardPalette
import io.longday.openaction.core.TrimRange
import io.longday.openaction.core.thumbUrlPath
import io.longday.openaction.net.ImageLoader
import io.longday.openaction.net.MetaLoader
import java.util.Calendar

/**
 * The gallery grid. A [RecyclerView.Adapter] with two row types: **date headers** (full-width, e.g.
 * "TODAY" / "YESTERDAY" / "30 JUL 2026") and **media cells**. The flat [rows] list is rebuilt from the
 * backing [all] whenever the filter or the file set changes; headers are inserted on each
 * date change (the list arrives already sorted newest-first).
 *
 * Selection is keyed by the file's **path** (stable across filtering/pagination), not a grid position.
 * Tapping a cell opens the preview via [onOpen]; in **select mode** a tap in the cell's top-right
 * quadrant toggles its download checkbox instead — except on burst/interval groups (many frames), which
 * always open the preview so the user can pick the frame there.
 */
class MediaGridAdapter(
    private val context: Context,
    initial: List<CameraFile>,
    private val loader: ImageLoader,
    private val meta: MetaLoader,
    private val spanCount: Int,
    private val downloaded: (CameraFile) -> Boolean,
    private val onOpen: (CameraFile) -> Unit,
    private val onLongPress: (CameraFile) -> Unit = {},
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    enum class TypeFilter { ALL, PHOTOS, VIDEOS }

    private val palette = DashboardPalette.forMode(AppearanceSettings.dark(context.resources.configuration))

    // Month abbreviations for the "30 JUL 2026" date headers, from resources so they localize.
    private val months: Array<String> = context.resources.getStringArray(R.array.month_abbreviations)

    // Backing list grows as older pages load on scroll (append only).
    private val all: MutableList<CameraFile> = initial.toMutableList()

    var typeFilter: TypeFilter = TypeFilter.ALL; private set
    var favedOnly: Boolean = false; private set
    var selectMode: Boolean = false; private set

    /** Fired whenever the queued set changes, so the host can refresh a count/FAB. */
    var onQueueChanged: (() -> Unit)? = null

    // path -> optional trim (null = whole file). Presence in the map = queued.
    private val selected = LinkedHashMap<String, TrimRange?>()
    // path -> the specific burst frame the user chose (from the preview) instead of the group's lead.
    private val selectedMember = HashMap<String, CameraFile>()

    private sealed class Row {
        data class Header(val label: String) : Row()
        data class Item(val file: CameraFile) : Row()
    }
    private var rows: List<Row> = emptyList()

    init { sortNewestFirst(); rows = buildRows() }   // page 1 can be multi-store too — see sortNewestFirst

    // ---- row assembly ------------------------------------------------------

    private fun passesFilter(f: CameraFile): Boolean {
        if (favedOnly && !f.starred) return false
        return when (typeFilter) {
            TypeFilter.ALL -> true
            TypeFilter.PHOTOS -> !f.isVideo
            TypeFilter.VIDEOS -> f.isVideo
        }
    }

    private fun buildRows(): List<Row> {
        val out = ArrayList<Row>(all.size + 16)
        var lastYmd: String? = null
        for (f in all) {
            if (!passesFilter(f)) continue
            val ymd = f.ymd
            if (ymd != lastYmd) { out.add(Row.Header(headerLabel(ymd))); lastYmd = ymd }
            out.add(Row.Item(f))
        }
        return out
    }

    /** Swap in a freshly-built row list and dispatch the minimal diff, so the default item animator
     *  fades/slides cells in and out (e.g. when a Photos/Videos/Faved filter toggles) instead of the
     *  hard snap of notifyDataSetChanged(). */
    private fun setRows(newRows: List<Row>) {
        val old = rows
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = newRows.size
            override fun areItemsTheSame(o: Int, n: Int): Boolean {
                val a = old[o]; val b = newRows[n]
                return when {
                    a is Row.Header && b is Row.Header -> a.label == b.label
                    a is Row.Item && b is Row.Item -> a.file.path == b.file.path
                    else -> false
                }
            }
            override fun areContentsTheSame(o: Int, n: Int): Boolean {
                val a = old[o]; val b = newRows[n]
                return a is Row.Item && b is Row.Item && a.file == b.file ||
                    a is Row.Header && b is Row.Header && a.label == b.label
            }
        })
        rows = newRows
        diff.dispatchUpdatesTo(this)
    }

    /** "TODAY" / "YESTERDAY" for the two most recent days, else "30 JUL 2026"; "" → "UNKNOWN DATE". */
    private fun headerLabel(ymd: String): String {
        if (ymd.length != 8) return context.getString(R.string.date_unknown)
        val now = Calendar.getInstance()
        val today = ymdOf(now)
        now.add(Calendar.DAY_OF_YEAR, -1)
        val yesterday = ymdOf(now)
        return when (ymd) {
            today -> context.getString(R.string.today)
            yesterday -> context.getString(R.string.yesterday)
            else -> {
                val day = ymd.substring(6, 8).trimStart('0').ifEmpty { "0" }
                val month = ymd.substring(4, 6).toIntOrNull() ?: 0
                val mon = months.getOrElse(month - 1) { "?" }
                context.getString(R.string.date_header, day, mon, ymd.substring(0, 4))
            }
        }
    }

    private fun ymdOf(c: Calendar): String =
        "%04d%02d%02d".format(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))

    // ---- RecyclerView plumbing ---------------------------------------------

    override fun getItemCount() = rows.size
    override fun getItemViewType(position: Int) =
        if (rows[position] is Row.Header) TYPE_HEADER else TYPE_ITEM

    fun isHeader(position: Int) = position in rows.indices && rows[position] is Row.Header

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADER)
            HeaderVH(inf.inflate(R.layout.item_media_header, parent, false))
        else ItemVH(inf.inflate(R.layout.item_media, parent, false))
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is Row.Header -> (holder as HeaderVH).label.text = row.label
            is Row.Item -> (holder as ItemVH).bind(row.file)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (holder is ItemVH && payloads.isNotEmpty() && payloads.all { it === SelectionChanged }) {
            holder.bindSelection((rows[position] as Row.Item).file.path)
        } else {
            onBindViewHolder(holder, position)
        }
    }

    private inner class HeaderVH(v: View) : RecyclerView.ViewHolder(v) {
        val label = v.findViewById<TextView>(R.id.headerLabel).apply { setTextColor(palette.muted) }
    }

    inner class ItemVH(v: View) : RecyclerView.ViewHolder(v) {
        private val thumb: ImageView = v.findViewById(R.id.thumb)
        private val check: CheckBox = v.findViewById(R.id.check)
        private val name: TextView = v.findViewById(R.id.name)
        private val star: ImageView = v.findViewById(R.id.star)
        private val original: ImageView = v.findViewById(R.id.downloadedOriginal)
        private var file: CameraFile? = null
        private val selectionBorder = GradientDrawable().apply {
            cornerRadius = 14f * v.resources.displayMetrics.density
            setStroke((3f * v.resources.displayMetrics.density).toInt(), palette.blue)
        }

        init {
            v.clipToOutline = true
            v.background = GradientDrawable().apply {
                cornerRadius = selectionBorder.cornerRadius
                setColor(palette.panel)
            }
            v.setOnClickListener { file?.let(onOpen) }
            v.setOnLongClickListener { file?.let(onLongPress); true }
            check.setOnClickListener { file?.let { toggleQueue(it) } }
            check.setOnLongClickListener { v.performLongClick() }
            v.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateCheckTarget() }
        }

        private fun updateCheckTarget() {
            val selectable = selectMode && file?.isBurst == false
            check.isClickable = selectable
            check.isLongClickable = selectable
            check.isFocusable = selectable
            check.importantForAccessibility = if (selectable) View.IMPORTANT_FOR_ACCESSIBILITY_YES
                else View.IMPORTANT_FOR_ACCESSIBILITY_NO
            itemView.touchDelegate = if (selectable) {
                val w = itemView.width
                val bounds = Rect(w / 2, 0, w, itemView.height / 2)
                TouchDelegate(bounds, check)
            } else null
        }

        fun bind(f: CameraFile) {
            file = f
            bindSelection(f.path)
            // favorite; burst/interval group; in-camera panorama (an ordinary .JPG, so only the record's
            // type byte tells it apart); else a media-type hint (photo / video). White glyph on a plate.
            star.setImageResource(when {
                f.starred -> R.drawable.ic_media_favorite
                f.isBurst -> R.drawable.ic_media_burst
                f.isPanorama -> R.drawable.ic_media_panorama
                f.isVideo -> R.drawable.ic_media_video
                else -> R.drawable.ic_media_photo
            })
            loader.load(f.thumbUrlPath(), thumb)
            meta.load(f, name, "%04d".format(f.seq))
        }

        fun bindSelection(path: String) {
            val queued = selected.containsKey(path)
            check.isVisible = selectMode || queued
            check.isChecked = queued
            itemView.foreground = if (queued) selectionBorder else null
            check.contentDescription = file?.name
            original.isVisible = (selectedMember[path] ?: file)?.let(downloaded) == true
            updateCheckTarget()
            // The scissors survive async metadata updates because they're a compound drawable.
            if (selected[path] != null) {
                val d = ContextCompat.getDrawable(name.context, R.drawable.ic_trimmed)!!.mutate()
                val s = (13 * name.resources.displayMetrics.density).toInt()
                d.setBounds(0, 0, s, s)
                name.setCompoundDrawablesRelative(d, null, null, null)
                name.compoundDrawablePadding = (3 * name.resources.displayMetrics.density).toInt()
            } else {
                name.setCompoundDrawablesRelative(null, null, null, null)
            }
        }
    }

    // ---- queue / selection --------------------------------------------------

    private fun rowIndexOfPath(path: String): Int =
        rows.indexOfFirst { it is Row.Item && it.file.path == path }

    private object SelectionChanged

    /** Batch adjacent changed cells, skipping date headers and keeping thumbnail/meta loads intact. */
    private inline fun notifySelectionChanges(changed: (CameraFile) -> Boolean) {
        var start = -1
        rows.forEachIndexed { index, row ->
            if (row is Row.Item && changed(row.file)) {
                if (start < 0) start = index
            } else if (start >= 0) {
                notifyItemRangeChanged(start, index - start, SelectionChanged)
                start = -1
            }
        }
        if (start >= 0) notifyItemRangeChanged(start, rows.size - start, SelectionChanged)
    }

    private fun toggleQueue(f: CameraFile) = setQueuedByPath(f.path, !isQueuedPath(f.path))

    fun isQueuedPath(path: String): Boolean = selected.containsKey(path)
    fun trimForPath(path: String): TrimRange? = selected[path]
    fun fileForPath(path: String): CameraFile? = all.firstOrNull { it.path == path }

    /** Apply the preview's add/remove + optional trim; [member] is the exact burst frame to queue (else lead). */
    fun setQueuedByPath(path: String, queued: Boolean, trim: TrimRange? = null, member: CameraFile? = null) {
        if (queued) {
            selected[path] = trim
            if (member != null) selectedMember[path] = member else selectedMember.remove(path)
        } else {
            selected.remove(path); selectedMember.remove(path)
        }
        val i = rowIndexOfPath(path)
        if (i >= 0) notifyItemChanged(i, SelectionChanged)
        onQueueChanged?.invoke()
    }

    /** Reflect a favorite toggle (from the grid long-press) on the ❤️ badge. */
    fun setStarredByPath(path: String, starred: Boolean) {
        val idx = all.indexOfFirst { it.path == path }
        if (idx < 0 || all[idx].starred == starred) return
        all[idx] = all[idx].copy(starred = starred)
        // A faved-only view may gain/lose this cell, so re-diff; otherwise just repaint its badge.
        if (favedOnly) { setRows(buildRows()); return }
        val i = rowIndexOfPath(path).takeIf { it >= 0 } ?: return
        // Row.Item holds a COPY of the file taken when buildRows() ran, so updating `all` alone leaves
        // the bound row stale and notifyItemChanged repaints the same ❤️-less cell. Replace the row too.
        rows = rows.toMutableList().also { it[i] = Row.Item(all[idx]) }
        notifyItemChanged(i)
    }

    /** The filtered items in display order (no headers) — the list the preview swipes through. */
    fun visibleFiles(): List<CameraFile> = rows.mapNotNull { (it as? Row.Item)?.file }
    fun visibleIndexOf(path: String): Int = visibleFiles().indexOfFirst { it.path == path }

    fun selectedEntries(): List<Pair<CameraFile, TrimRange?>> =
        selected.entries.map { (selectedMember[it.key] ?: fileForPath(it.key)!!) to it.value }
    /** The queue keys (cell paths) in the SAME order as [selectedEntries] — for mapping a job index back
     *  to the cell to dequeue after a successful download. */
    fun selectedKeys(): List<String> = selected.keys.toList()
    fun selectedCount() = selected.size
    fun totalFiles() = all.size
    fun allFilesSnapshot(): List<CameraFile> = all.toList()

    internal fun refreshOriginals() = notifySelectionChanges(downloaded)

    /** Drop the given cells from the queue (called after they successfully download). */
    fun dequeuePaths(paths: Collection<String>) {
        val removed = HashSet<String>()
        for (path in paths) if (selected.containsKey(path)) {
            selected.remove(path)
            selectedMember.remove(path)
            removed.add(path)
        }
        if (removed.isEmpty()) return
        notifySelectionChanges { it.path in removed }
        onQueueChanged?.invoke()
    }

    /** Append the next (older) page; queued set (path-keyed) is unaffected. New cells fade in via the diff. */
    fun append(more: List<CameraFile>) {
        if (more.isEmpty()) return
        all.addAll(more)
        sortNewestFirst()
        setRows(buildRows())
    }

    /**
     * Order the backing list by capture time, newest first.
     *
     * A single-store manifest already arrives sorted, which is why this never existed. A MULTI-store one
     * does not: the camera sends one list per store, so a Nano with a card in its dock emits its SD list
     * and then its internal list, and the two interleave by store rather than by date. Observed: an SD
     * clip shot 5 October landed between two internal clips shot 29 November, because it led its page.
     *
     * [CameraFile.timestamp] is the `YYYYMMDDHHMMSS` out of the filename, so a plain descending string
     * sort is chronological. Records without one (a drone's `DJI_0554.MP4` carries no timestamp) sort to
     * the end and keep their manifest order, the sort being stable.
     */
    private fun sortNewestFirst() {
        all.sortWith(compareByDescending { it.timestamp.ifEmpty { "0" } })
    }

    // ---- filter / mode toggles (driven by the toolbar chips) ----------------

    fun setTypeFilter(f: TypeFilter) {
        if (typeFilter == f) return
        typeFilter = f; setRows(buildRows())
    }

    fun setFavedOnly(on: Boolean) {
        if (favedOnly == on) return
        favedOnly = on; setRows(buildRows())
    }

    fun setSelectMode(on: Boolean) {
        if (selectMode == on) return
        selectMode = on
        // Queued checkboxes stay visible, but their click targets change with the mode.
        notifySelectionChanges { true }
    }

    /** Select-mode bulk helper (long-press the Select chip): queue / clear every currently-visible,
     *  non-burst cell. Bursts are skipped (they queue a specific frame via the preview). */
    fun toggleAllVisible() {
        val select = rows.any { it is Row.Item && !it.file.isBurst && !isQueuedPath(it.file.path) }
        notifySelectionChanges { file ->
            if (file.isBurst || isQueuedPath(file.path) == select) return@notifySelectionChanges false
            if (select) selected[file.path] = null
            else { selected.remove(file.path); selectedMember.remove(file.path) }
            true
        }
        onQueueChanged?.invoke()
    }

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_ITEM = 1
    }
}
