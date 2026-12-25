package io.longday.openaction.ui

import android.bluetooth.BluetoothDevice
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import io.longday.openaction.R
import io.longday.openaction.ble.CameraModel
import io.longday.openaction.ble.CapabilityHints
import io.longday.openaction.ble.Limit
import io.longday.openaction.core.Availability
import io.longday.openaction.core.StatusIcon
import io.longday.openaction.core.statusIcon
import io.longday.openaction.core.cameraActions

/**
 * Only a live scan hit provides a [device] to connect to. [availability] distinguishes
 * an unfinished search from an unsuccessful one.
 */
data class CamRow(
    val mac: String,
    val name: String?,
    val model: CameraModel,
    val inRange: Boolean,
    val saved: Boolean,
    val device: BluetoothDevice?,
    val availability: Availability,
)

internal fun Availability.label(): Int? = when (this) {
    Availability.IN_RANGE -> R.string.saved_camera_state_in_range
    Availability.SEARCHING -> R.string.saved_camera_state_searching
    Availability.NOT_FOUND -> R.string.saved_camera_state_not_found
    Availability.UNKNOWN -> null
}

class CameraListAdapter(private val actions: Actions) : RecyclerView.Adapter<CameraListAdapter.Holder>() {

    interface Actions {
        fun onTap(r: CamRow)
        fun onLivestream(r: CamRow)
        fun onGpsSync(r: CamRow)
        fun onDelete(r: CamRow)
    }

    class Holder(v: View) : RecyclerView.ViewHolder(v) {
        val buttons: View = v.findViewById(R.id.cameraActions)
        val gap: View = v.findViewById(R.id.actionGap)
        val card: View = v.findViewById(R.id.camCard)
        val type: TextView = v.findViewById(R.id.camType)
        val name: TextView = v.findViewById(R.id.camName)
        val state: TextView = v.findViewById(R.id.camState)
        val tag: TextView = v.findViewById(R.id.camTag)
        val liveTag: TextView = v.findViewById(R.id.camLive)
        val status: ImageView = v.findViewById(R.id.camStatus)
        val stream: View = v.findViewById(R.id.actionStream)
        val gps: View = v.findViewById(R.id.actionGps)
        val menu: View = v.findViewById(R.id.cameraMenu)
        var row: CamRow? = null
    }

    private var rows: List<CamRow> = emptyList()
    private var list: RecyclerView? = null

    /** A tap on the camera name still explains why the session is locked. */
    var locked = false
        set(value) {
            field = value
            forEachHolder { applyLock(it) }
        }

    /** The livestreaming camera's MAC: its row stays bright in the locked list and wears the LIVE tag. */
    var liveMac: String? = null
        set(value) {
            field = value
            forEachHolder { applyLock(it) }
        }

    fun submit(newRows: List<CamRow>) {
        val old = rows
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = newRows.size
            override fun areItemsTheSame(o: Int, n: Int) = old[o].mac == newRows[n].mac
            override fun areContentsTheSame(o: Int, n: Int) = old[o] == newRows[n]
        })
        rows = newRows
        diff.dispatchUpdatesTo(this)
    }

    override fun getItemCount() = rows.size

    override fun onAttachedToRecyclerView(rv: RecyclerView) { list = rv }

    override fun onDetachedFromRecyclerView(rv: RecyclerView) { list = null }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val h = Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_camera, parent, false))
        h.card.setOnClickListener { h.row?.let(actions::onTap) }
        val ctx = h.itemView.context
        h.stream.contentDescription = ctx.getString(R.string.rtmp_start)
        h.stream.tooltipText = ctx.getString(R.string.hint_tile_stream)
        h.gps.tooltipText = ctx.getString(R.string.hint_tile_gps)
        h.card.setOnLongClickListener {
            val model = h.row?.model ?: return@setOnLongClickListener false
            val limits = CapabilityHints.unavailable(model)
            val message = when {
                // Consume the hold even without a hint, or release also connects the camera.
                limits.isEmpty() -> return@setOnLongClickListener true
                limits.size == 2 -> R.string.hint_unavailable_both
                Limit.LIVESTREAM in limits -> R.string.hint_unavailable_livestream
                else -> R.string.hint_unavailable_gps
            }
            Toast.makeText(ctx, ctx.getString(message, model.name), Toast.LENGTH_SHORT).show()
            true
        }
        h.stream.setOnClickListener { h.row?.let(actions::onLivestream) }
        h.gps.setOnClickListener { h.row?.let(actions::onGpsSync) }
        h.menu.setOnClickListener { anchor ->
            val row = h.row ?: return@setOnClickListener
            PopupMenu(ctx, anchor).apply {
                menu.add(R.string.delete)
                setOnMenuItemClickListener {
                    if (!locked && h.row?.mac == row.mac && row.saved) actions.onDelete(row)
                    true
                }
                show()
            }
        }
        return h
    }

    override fun onBindViewHolder(h: Holder, position: Int) {
        val r = rows[position]
        val ctx = h.itemView.context
        h.row = r
        h.type.text = r.model.name
        // An unverified model gets the flask after its name (compound drawable, sized to the 16sp row).
        if (!r.model.verified) {
            val d = ContextCompat.getDrawable(ctx, R.drawable.ic_unverified_model)!!.mutate()
            val s = (16 * ctx.resources.displayMetrics.density).toInt()
            d.setBounds(0, 0, s, s)
            h.type.setCompoundDrawablesRelative(null, null, d, null)
            h.type.compoundDrawablePadding = (6 * ctx.resources.displayMetrics.density).toInt()
        } else {
            h.type.setCompoundDrawablesRelative(null, null, null, null)
        }
        h.name.text = r.name ?: r.mac
        val label = if (r.saved) r.availability.label()?.let(ctx::getString) else null
        h.state.text = label
        h.state.visibility = if (label == null) View.GONE else View.VISIBLE
        ViewCompat.setStateDescription(h.card, label)
        val icon = statusIcon(r.saved, r.availability)
        h.status.visibility = if (icon == StatusIcon.NONE) View.INVISIBLE else View.VISIBLE
        h.status.importantForAccessibility = if (icon == StatusIcon.NONE) View.IMPORTANT_FOR_ACCESSIBILITY_NO
            else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        when (icon) {
            StatusIcon.IN_RANGE -> h.status.setImageResource(R.drawable.ic_signal_in_range)
            StatusIcon.OUT_OF_RANGE -> h.status.setImageResource(R.drawable.ic_signal_out_of_range)
            StatusIcon.NONE -> h.status.setImageDrawable(null)
        }
        h.tag.visibility = if (r.saved) View.GONE else View.VISIBLE
        val dim = if (r.availability == Availability.NOT_FOUND) 0.5f else 1f
        h.name.alpha = dim
        h.type.alpha = dim
        h.status.alpha = dim
        val tiles = cameraActions(r.saved, r.model.livestream, r.model.gpsSync, r.availability)
        h.buttons.visibility = if (tiles.stream || tiles.gps) View.VISIBLE else View.GONE
        h.stream.visibility = if (tiles.stream) View.VISIBLE else View.GONE
        h.gps.visibility = if (tiles.gps) View.VISIBLE else View.GONE
        h.gap.visibility = if (tiles.stream && tiles.gps) View.INVISIBLE else View.GONE
        h.menu.visibility = if (tiles.delete) View.VISIBLE else View.GONE
        h.menu.contentDescription = ctx.getString(R.string.camera_menu, h.name.text)
        applyLock(h)
    }

    private fun applyLock(h: Holder) {
        val live = liveMac != null && h.row?.mac == liveMac
        h.stream.isEnabled = !locked
        h.gps.isEnabled = !locked
        h.menu.isEnabled = !locked
        h.itemView.alpha = if (locked && !live) LOCKED_ALPHA else 1f
        h.liveTag.visibility = if (live) View.VISIBLE else View.GONE
    }

    private fun forEachHolder(f: (Holder) -> Unit) {
        val rv = list ?: return
        for (i in 0 until rv.childCount) (rv.getChildViewHolder(rv.getChildAt(i)) as? Holder)?.let(f)
    }

    private companion object {
        /** A locked row's opacity, matching the selector's other locked controls. */
        const val LOCKED_ALPHA = 0.4f
    }
}
