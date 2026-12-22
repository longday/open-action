package io.longday.openaction.ui

import android.bluetooth.BluetoothDevice
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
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
import io.longday.openaction.core.swipeTiles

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

/**
 * The camera selector list. Swiping a row's card left reveals its actions on a [SwipeRevealLayout]:
 * an RTMP livestream on a streaming-capable camera in range, GPS sync on the models DJI's R-SDK
 * supports, Delete on a saved camera. A row with none of them doesn't swipe. At most one row is open at a time. Rows are
 * diffed by MAC, so the scan's frequent rebuilds leave an open or mid-drag row alone instead of
 * re-inflating it. While GPS sync or a livestream holds the camera's link the rows lock: dimmed and
 * unswipeable, except the streaming camera's, which stays bright under its LIVE tag.
 */
class CameraListAdapter(private val actions: Actions) : RecyclerView.Adapter<CameraListAdapter.Holder>() {

    interface Actions {
        fun onTap(r: CamRow)
        fun onLivestream(r: CamRow)
        fun onGpsSync(r: CamRow)
        fun onDelete(r: CamRow)
    }

    class Holder(v: View) : RecyclerView.ViewHolder(v) {
        val swipe = v as SwipeRevealLayout
        val card: View = v.findViewById(R.id.camCard)
        val type: TextView = v.findViewById(R.id.camType)
        val name: TextView = v.findViewById(R.id.camName)
        val state: TextView = v.findViewById(R.id.camState)
        val tag: TextView = v.findViewById(R.id.camTag)
        val liveTag: TextView = v.findViewById(R.id.camLive)
        val status: ImageView = v.findViewById(R.id.camStatus)
        val stream: View = v.findViewById(R.id.actionStream)
        val gps: View = v.findViewById(R.id.actionGps)
        val delete: View = v.findViewById(R.id.actionDelete)
        var row: CamRow? = null
        // The card's TalkBack actions, mirroring whichever tiles the row shows; 0 = not added.
        var streamAction = 0
        var gpsAction = 0
        var deleteAction = 0
    }

    private var rows: List<CamRow> = emptyList()
    private var openMac: String? = null
    private var list: RecyclerView? = null

    /** While GPS sync or a livestream owns the BLE no row swipes open; a tap still reaches [Actions.onTap], which says why. */
    var locked = false
        set(value) {
            field = value
            if (value) openMac = null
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
        if (newRows.none { it.mac == openMac }) openMac = null
        diff.dispatchUpdatesTo(this)
    }

    /** Close the open row, if any: on a scroll, and when the Delete dialog goes away. */
    fun closeOpen() {
        val mac = openMac ?: return
        openMac = null
        holderFor(mac)?.swipe?.close()
    }

    /** Slide the open row out of view, then run [then], which takes it out of the list. */
    fun dismissOpen(then: () -> Unit) {
        val h = openMac?.let(::holderFor)
        openMac = null
        if (h != null) h.swipe.dismiss(then) else then()
    }

    override fun getItemCount() = rows.size

    override fun onAttachedToRecyclerView(rv: RecyclerView) { list = rv }

    override fun onDetachedFromRecyclerView(rv: RecyclerView) { list = null }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val h = Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_camera, parent, false))
        h.card.setOnClickListener {
            val r = h.row ?: return@setOnClickListener
            // With another row open, a tap elsewhere only closes it, like tapping outside a menu.
            if (openMac != null) closeOpen() else actions.onTap(r)
        }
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
        h.stream.setOnClickListener {
            val r = h.row ?: return@setOnClickListener
            h.swipe.close()
            actions.onLivestream(r)
        }
        h.gps.setOnClickListener {
            val r = h.row ?: return@setOnClickListener
            h.swipe.close()
            actions.onGpsSync(r)
        }
        // Delete leaves the row open behind its confirm dialog, so it's plain which camera is going.
        h.delete.setOnClickListener { h.row?.let(actions::onDelete) }
        h.swipe.listener = object : SwipeRevealLayout.Listener {
            override fun onSwipeStart() {
                if (openMac != h.row?.mac) closeOpen()
            }

            override fun onOpenChanged(open: Boolean) {
                val mac = h.row?.mac ?: return
                if (open) openMac = mac else if (openMac == mac) openMac = null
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
        // Keep the card opaque so the swipe tray does not show through.
        val dim = if (r.availability == Availability.NOT_FOUND) 0.5f else 1f
        h.name.alpha = dim
        h.type.alpha = dim
        h.status.alpha = dim
        val tiles = swipeTiles(r.saved, r.model.livestream, r.model.gpsSync, r.availability)
        h.stream.visibility = if (tiles.stream) View.VISIBLE else View.GONE
        h.gps.visibility = if (tiles.gps) View.VISIBLE else View.GONE
        h.delete.visibility = if (tiles.delete) View.VISIBLE else View.GONE
        h.streamAction = syncAction(h, h.streamAction, tiles.stream, R.string.hint_tile_stream, actions::onLivestream)
        h.gpsAction = syncAction(h, h.gpsAction, tiles.gps, R.string.hint_tile_gps, actions::onGpsSync)
        h.deleteAction = syncAction(h, h.deleteAction, tiles.delete, R.string.delete, actions::onDelete)
        applyLock(h)
        if (!h.swipe.isDragging) h.swipe.snap(open = r.mac == openMac)
    }

    /** A locked row doesn't swipe and sits dimmed, except the live camera's, which keeps its LIVE tag lit. */
    private fun applyLock(h: Holder) {
        val live = liveMac != null && h.row?.mac == liveMac
        h.swipe.swipeEnabled = !locked
        h.card.alpha = if (locked && !live) LOCKED_ALPHA else 1f
        h.liveTag.visibility = if (live) View.VISIBLE else View.GONE
    }

    /** Add or remove one of the card's TalkBack actions to match [wanted]; returns its id, 0 if absent. */
    private fun syncAction(h: Holder, id: Int, wanted: Boolean, label: Int, run: (CamRow) -> Unit): Int = when {
        wanted && id == 0 ->
            ViewCompat.addAccessibilityAction(h.card, h.itemView.context.getString(label)) { _, _ ->
                h.row?.let(run)
                true
            }
        !wanted && id != 0 -> {
            ViewCompat.removeAccessibilityAction(h.card, id)
            0
        }
        else -> id
    }

    private fun holderFor(mac: String): Holder? {
        val i = rows.indexOfFirst { it.mac == mac }
        return if (i < 0) null else list?.findViewHolderForAdapterPosition(i) as? Holder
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
