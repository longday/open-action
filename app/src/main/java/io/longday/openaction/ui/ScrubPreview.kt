package io.longday.openaction.ui

import android.app.Activity
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import io.longday.openaction.R

internal fun mmss(ms: Long): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }

/** The frame under the thumb, floated above [seekBar] during a drag. */
internal class ScrubPreview(activity: Activity, private val seekBar: SeekBar, log: (String) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val root = activity.findViewById<View>(android.R.id.content)
    private val bubble = activity.findViewById<View>(R.id.scrubPreview)
    private val image = activity.findViewById<ImageView>(R.id.scrubImage)
    private val time = activity.findViewById<TextView>(R.id.scrubTime)
    private val frames = ScrubFrames(log)
    private var opening: Runnable? = null

    var dragging = false
        private set

    /** Newest status-bar/cutout inset: the bubble stays below it. */
    var topInset = 0

    /** Once the thumb stops moving, pull the keyframe actually under it (debounced from the drag). */
    private val refine = Runnable { if (dragging) frames.request(seekBar.progress.toLong()) }

    /**
     * Start decoding preview frames for the clip we're actually streaming (see [ScrubFrames]): a
     * coarse grid up front so the bubble is never empty, then sharper frames on demand as the thumb
     * settles. Short clips get none — the whole thing fits in a flick of the bar.
     *
     * Deliberately *after* the player is prepared, and delayed on top of that, so the extra decoder
     * isn't competing with the player's initial buffering for the camera's link.
     */
    fun open(url: String, durationMs: Long) {
        close()
        if (durationMs < MIN_CLIP_MS) return
        val cellW = image.layoutParams.width
        val cellH = image.layoutParams.height
        opening = Runnable {
            frames.open(url, cellW, cellH) { ms, bmp ->
                // Only the frame for where the thumb *is* right now — anything else has been
                // overtaken by the drag, and the grid arriving mid-playback isn't shown at all.
                if (dragging && ms == seekBar.progress.toLong()) show(bmp)
            }
            frames.prefetch(durationMs, GRID_CELLS)
        }.also { main.postDelayed(it, 600) }
    }

    fun close() {
        opening?.let(main::removeCallbacks)
        opening = null
        frames.close()
    }

    fun begin(posMs: Int) {
        dragging = true
        show(posMs)
    }

    fun moveTo(posMs: Int) {
        show(posMs)
        main.removeCallbacks(refine)
        main.postDelayed(refine, 140)   // sharpen only once the thumb settles
    }

    fun end() {
        dragging = false
        hide()
    }

    fun hide() {
        main.removeCallbacks(refine)
        bubble.visibility = View.GONE
        image.setImageBitmap(null)
    }

    /** Float the bubble over the thumb at [posMs] with the closest frame we have so far. */
    private fun show(posMs: Int) {
        time.text = mmss(posMs.toLong())
        show(frames.nearest(posMs.toLong()))
        bubble.visibility = View.VISIBLE
        place(posMs)
    }

    /** Null (nothing decoded yet, or the source never opened) collapses the bubble to a time chip
     *  rather than leaving an empty grey rectangle hanging over the bar. */
    private fun show(bmp: Bitmap?) {
        image.setImageBitmap(bmp)
        image.visibility = if (bmp != null) View.VISIBLE else View.GONE
    }

    /** Centre the bubble on the thumb, clamped inside the screen, sitting just above the bar.
     *  Measured against the root because the bar is nested a few layouts deep in the bottom overlay. */
    private fun place(posMs: Int) {
        val barAt = IntArray(2).also { seekBar.getLocationInWindow(it) }
        val rootAt = IntArray(2).also { root.getLocationInWindow(it) }
        val track = seekBar.width - seekBar.paddingLeft - seekBar.paddingRight
        val frac = if (seekBar.max > 0) posMs.toFloat() / seekBar.max else 0f
        val thumbX = barAt[0] - rootAt[0] + seekBar.paddingLeft + track * frac

        if (bubble.width == 0) bubble.measure(0, 0)   // first show, never laid out yet
        val w = bubble.width.takeIf { it > 0 } ?: bubble.measuredWidth
        val h = bubble.height.takeIf { it > 0 } ?: bubble.measuredHeight
        val margin = 8 * root.resources.displayMetrics.density
        val maxX = (root.width - w - margin).coerceAtLeast(margin)
        bubble.translationX = (thumbX - w / 2f).coerceIn(margin, maxX)
        // Floor at the status-bar inset, not at 0: the root runs edge-to-edge, so a bubble pushed to
        // the top of the window (short screen, tall bubble) would otherwise land under the clock.
        bubble.translationY = (barAt[1] - rootAt[1] - h - margin).coerceAtLeast(topInset.toFloat())
    }

    private companion object {
        /** Below this the whole clip fits in a flick of the bar, so a scrub preview earns nothing. */
        const val MIN_CLIP_MS = 6_000L
        /** Coarse grid decoded up front — enough that any thumb position has a frame within a few
         *  percent of the clip, without a long stall on the camera's link before the first drag. */
        const val GRID_CELLS = 12
    }
}
