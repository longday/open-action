package io.longday.openaction.ui.main

import android.view.View
import androidx.recyclerview.widget.RecyclerView
import io.longday.openaction.ui.MediaGridAdapter

internal class GalleryPagination(
    private val host: MainHost,
    private val grid: RecyclerView,
    private val spinner: View,
    private val session: CameraSessionInfo,
    private val storage: MediaStorageResolver,
    private val pageAuto: Boolean,
    private val onPage: () -> Unit,
    private val adapter: () -> MediaGridAdapter?,
) {
    private var loadingMore = false

    /**
     * Pull-up-to-load-more: while the grid is scrolled to the very bottom and there are more pages, an
     * upward drag raises + fades in the bottom spinner; releasing past the threshold spins it and fetches
     * the next (older) page. We only OBSERVE touches (never consume them) so normal scrolling/taps still
     * work — the grid absorbs the scroll, and any extra past the bottom is our "pull".
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    fun installPullToLoadMore() {
        loadingMore = false
        val armPx = host.activity.resources.displayMetrics.density * 88f       // drag distance to arm the load
        var lastY = 0f
        var pull = 0f
        fun render() {
            if (loadingMore) return
            val p = (pull / armPx).coerceIn(0f, 1f)
            if (p <= 0f) { spinner.visibility = View.GONE; return }
            spinner.visibility = View.VISIBLE
            spinner.alpha = p
            spinner.scaleX = 0.6f + 0.4f * p; spinner.scaleY = spinner.scaleX
            spinner.translationY = (1f - p) * armPx * 0.5f       // rises from below as you pull
        }
        grid.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { lastY = ev.y; pull = 0f }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dy = lastY - ev.y; lastY = ev.y
                    val more = session.datalink()?.moreAvailable == true
                    if (!loadingMore && more && !grid.canScrollVertically(1) && dy > 0f)
                        pull = (pull + dy).coerceAtMost(armPx * 1.4f)
                    else if (pull > 0f && dy < 0f)
                        pull = (pull + dy).coerceAtLeast(0f)
                    render()
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    if (!loadingMore && pull >= armPx) loadMorePages()
                    else if (!loadingMore) spinner.animate().alpha(0f).setDuration(150)
                        .withEndAction { spinner.visibility = View.GONE }.start()
                    pull = 0f
                }
            }
            false   // never consume — grid keeps handling scroll + cell taps
        }
    }

    /** Fetch + append the next older page (guarded against re-entrancy); spinner spins meanwhile. */
    private fun loadMorePages() {
        val dl = session.datalink() ?: return
        if (loadingMore || !dl.moreAvailable) return
        loadingMore = true
        spinner.apply {
            visibility = View.VISIBLE; alpha = 1f; scaleX = 1f; scaleY = 1f; translationY = 0f
        }
        Thread {
            val more = runCatching {
                storage.applyStorageAndSort(dl.fetchNextPage())
            }.getOrElse { emptyList() }
            host.main.post {
                adapter()?.append(more)
                if (more.isNotEmpty()) onPage()
                spinner.animate()?.alpha(0f)?.setDuration(180)
                    ?.withEndAction { spinner.visibility = View.GONE }?.start()
                if (more.isNotEmpty()) logLine("Loaded ${more.size} older (${adapter()?.totalFiles() ?: 0} total)")
                else logLine("No more media to load.")
                loadingMore = false
                if (pageAuto && dl.moreAvailable) host.main.postDelayed({ loadMorePages() }, 400)
            }
        }.start()
    }
}
