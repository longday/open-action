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

/** Shows every original of the run with its own progress. */
internal class ExportFiles(private val list: ListView) : BaseAdapter() {
    private var files = emptyList<FileProgress>()
    private var moving = -1
    private val percent = NumberFormat.getPercentInstance(list.resources.configuration.locales[0])

    init { list.adapter = this }

    fun show(next: List<FileProgress>) {
        list.isVisible = next.isNotEmpty()
        if (next == files) return
        files = next
        notifyDataSetChanged()
        val now = next.indexOfFirst { it.stage == Stage.MOVING }
        // Once per file, so the owner can look at the others.
        if (now >= 0 && now != moving) list.post { list.smoothScrollToPosition(now) }
        moving = now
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
        val part = if (file.bytes == 0L) 0.0 else file.done.toDouble() / file.bytes
        row.findViewById<TextView>(R.id.fileName).text = file.name
        row.findViewById<TextView>(R.id.fileSize).text = Formatter.formatShortFileSize(context, file.bytes)
        row.findViewById<LinearProgressIndicator>(R.id.fileProgress).apply { setProgressCompat((part * max).toInt(), false) }
        row.findViewById<TextView>(R.id.fileStage).apply {
            text = context.getString(file.stage.label, percent.format(part))
            val failed = file.stage == Stage.DAMAGED || file.stage == Stage.UNPROCESSED
            setTextColor(context.getColor(if (failed) R.color.panel_warning else R.color.panel_muted))
        }
        return row
    }
}
