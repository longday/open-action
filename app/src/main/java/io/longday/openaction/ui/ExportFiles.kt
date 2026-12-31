package io.longday.openaction.ui

import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.TextView
import androidx.core.view.isVisible
import com.google.android.material.progressindicator.LinearProgressIndicator
import io.longday.openaction.R
import io.longday.openaction.export.FileProgress
import io.longday.openaction.export.FileProgress.Stage
import java.text.NumberFormat

/** Shows every original of the run with its own progress. [scrolls] tells that the screen around the list scrolls too. */
internal class ExportFiles(private val list: ListView, private val scrolls: Boolean) : BaseAdapter() {
    private var files = emptyList<FileProgress>()
    private var moving = -1
    private val percent = NumberFormat.getPercentInstance(list.resources.configuration.locales[0])

    init {
        list.adapter = this
        // A finger that reaches the end of the list goes on to scroll the screen.
        list.isNestedScrollingEnabled = scrolls
    }

    fun show(next: List<FileProgress>) {
        list.isVisible = next.isNotEmpty()
        if (next == files) return
        files = next
        notifyDataSetChanged()
        if (scrolls && next.isNotEmpty()) fit()
        val now = next.indexOfFirst { it.stage == Stage.MOVING }
        // Once per file, so the owner can look at the others.
        if (now >= 0 && now != moving) list.post { list.smoothScrollToPosition(now) }
        moving = now
    }

    /** A scrolling screen gives the list no height. It takes what the files need, up to half of the screen. */
    private fun fit() {
        val row = getView(0, null, list).apply { measure(0, 0) }.measuredHeight
        val height = minOf(row * files.size, list.resources.displayMetrics.heightPixels / 2)
        if (list.layoutParams.height != height) list.layoutParams = list.layoutParams.apply { this.height = height }
    }

    override fun getCount() = files.size
    override fun getItem(position: Int) = files[position]
    override fun getItemId(position: Int) = position.toLong()
    override fun areAllItemsEnabled() = false
    override fun isEnabled(position: Int) = false

    override fun getView(position: Int, reused: View?, parent: ViewGroup): View {
        val row = reused ?: LayoutInflater.from(parent.context).inflate(R.layout.item_export_file, parent, false)
        val file = files[position]
        val context = parent.context
        val bytes = if (file.stage == Stage.PROCESSING) file.processed else file.done
        val part = if (file.bytes == 0L) 0.0 else bytes.toDouble() / file.bytes
        row.findViewById<TextView>(R.id.fileName).text = file.name
        row.findViewById<TextView>(R.id.fileKind).apply {
            // An original needs the mark only next to its preview.
            isVisible = file.preview || files.any { it.preview && it.name.startsWith(file.name.substringBeforeLast('.') + "_preview.") }
            setText(if (file.preview) R.string.export_kind_preview else R.string.export_kind_original)
            setTextColor(context.getColor(if (file.preview) R.color.panel_muted else R.color.panel_accent))
        }
        row.findViewById<TextView>(R.id.fileSize).text = Formatter.formatShortFileSize(context, file.bytes)
        row.findViewById<LinearProgressIndicator>(R.id.fileProgress).apply { setProgressCompat((part * max).toInt(), false) }
        row.findViewById<TextView>(R.id.fileStage).apply {
            text = if (file.preview && file.stage == Stage.POSTPONED) context.getString(R.string.export_file_waits_original)
                else if (file.stage == Stage.PROCESSING && file.processed == 0L) context.getString(R.string.export_file_preparing)
                else context.getString(file.stage.label, percent.format(part))
            val failed = file.stage == Stage.DAMAGED || file.stage == Stage.UNPROCESSED
            setTextColor(context.getColor(if (failed) R.color.panel_warning else R.color.panel_muted))
        }
        return row
    }
}
