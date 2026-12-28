package io.longday.openaction.ui.main

import android.content.res.ColorStateList
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.updateLayoutParams
import androidx.activity.result.contract.ActivityResultContracts
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.CircularProgressIndicator
import io.longday.openaction.R
import io.longday.openaction.core.CameraFile
import io.longday.openaction.core.DashboardPalette
import io.longday.openaction.core.TrimRange
import io.longday.openaction.net.HttpClient
import io.longday.openaction.net.ImageLoader
import io.longday.openaction.net.MetaLoader
import io.longday.openaction.ui.AppearanceSettings
import io.longday.openaction.ui.MediaGridAdapter
import io.longday.openaction.ui.MediaPreviewActivity

internal interface GalleryQueue {
    val listed: Boolean
    val cameraSource: String
    val downloadedOriginals: GalleryOriginals
    fun selectedCount(): Int
    fun selectedEntries(): List<Pair<CameraFile, TrimRange?>>
    fun selectedKeys(): List<String>
    fun dequeuePaths(paths: Collection<String>)
}

internal class GalleryCoordinator(private val host: MainHost) : GalleryQueue {
    override val downloadedOriginals = GalleryOriginals()

    class Events(
        val queueChanged: () -> Unit,
        val restore: (DownloadJournal.Snapshot) -> Unit,
        val prepared: (ArrayList<android.net.Uri>) -> Unit,
        val mediaListed: () -> Unit,
        val renderStatus: () -> Unit,
        val unreachable: () -> Unit,
        val receive: (CameraFile) -> Unit,
    )

    private var gridCols = 3   // current grid column count (3 portrait / 6 landscape); updated on rotation
    private var imageLoader: ImageLoader? = null
    private var metaLoader: MetaLoader? = null
    private var adapter: MediaGridAdapter? = null

    // Preview screen result: add/remove the previewed item (with optional trim) from the queue.
    private val previewLauncher = host.activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data ?: return@registerForActivityResult
        val ad = adapter ?: return@registerForActivityResult
        // Cells are identified by their (lead) path — stable across filtering/pagination.
        val leadPath = data.getStringExtra(MediaPreviewActivity.EXTRA_PATH) ?: return@registerForActivityResult
        val f = ad.fileForPath(leadPath) ?: return@registerForActivityResult
        val queued = data.getBooleanExtra(MediaPreviewActivity.EXTRA_QUEUED, false)
        val s = data.getLongExtra(MediaPreviewActivity.EXTRA_TRIM_START, -1L)
        val e = data.getLongExtra(MediaPreviewActivity.EXTRA_TRIM_END, -1L)
        // A burst preview queues the exact frame the user was viewing: the viewer hands back that frame's
        // own path/thumb (the grid never probed the group), so we rebuild it off the lead. Null → the lead.
        val selPath = data.getStringExtra(MediaPreviewActivity.EXTRA_GROUP_SEL_PATH)
        val member = selPath?.let {
            f.copy(path = it, thumbPath = data.getStringExtra(MediaPreviewActivity.EXTRA_GROUP_SEL_THUMB) ?: f.thumbPath)
        }
        ad.setQueuedByPath(leadPath, queued, if (s >= 0 && e > s) TrimRange(s, e) else null, member)
        // Favorite lives on the grid long-press now (see GalleryActions), not the preview — the preview
        // no longer touches the datalink, so it can't perturb the browse keep-alive.
    }

    private var restoreGeneration = 0
    private var offered = false

    fun checkInterruptedBatch() {
        val ad = adapter ?: return
        if (!nav.galleryVisible || offered || selectedCount() != 0 || DownloadService.active != null) return
        val source = cameraSource
        val journal = DownloadJournal(host.activity, source)
        val dl = session.datalink()
        val generation = ++restoreGeneration
        fun current() = generation == restoreGeneration && adapter === ad && cameraSource == source &&
            selectedCount() == 0 && DownloadService.active == null && host.isUiAlive
        DownloadWorker.io.execute {
            if (!journal.hasPending()) return@execute
            host.main.post {
                if (!current()) return@post
                val files = ad.allFilesSnapshot()
                DownloadWorker.io.execute read@{
                    val snapshot = try {
                        val ready = journal.preparedOriginals()
                        if (ready != null) {
                            host.main.post {
                                if (current()) {
                                    events.prepared(ready)
                                    DownloadWorker.io.execute { journal.clear() }
                                }
                            }
                            return@read
                        }
                        val leads = journal.burstLeads()
                        val members = if (dl == null || leads.isEmpty()) emptyList() else files
                            .filter { it.isBurst && it.path in leads }.flatMap { dl.expandBurstGroup(it) }
                        journal.restore(if (members.isEmpty()) files else files + members)
                    } catch (_: java.io.IOException) {
                        return@read
                    } catch (_: SecurityException) {
                        return@read
                    } ?: return@read
                    if (snapshot.jobs.isEmpty()) {
                        journal.clear()
                        return@read
                    }
                    host.main.post offer@{
                        if (!current() || !host.isForeground) return@offer
                        offered = true
                        androidx.appcompat.app.AlertDialog.Builder(host.activity)
                            .setMessage(R.string.transfer_recover)
                            .setNegativeButton(R.string.cancel) { _, _ -> DownloadWorker.io.execute { journal.clear() } }
                            .setPositiveButton(R.string.transfer_resume) { _, _ ->
                                if (current()) {
                                    snapshot.jobs.forEach { (key, job) ->
                                        ad.setQueuedByPath(key, true, job.trim, job.file.takeIf { it.path != key })
                                    }
                                    events.restore(snapshot)
                                }
                            }.show()
                    }
                }
            }
        }
    }

    private lateinit var pagination: GalleryPagination
    private lateinit var actions: GalleryActions
    private lateinit var grid: RecyclerView
    private lateinit var chipPhotos: MaterialButton
    private lateinit var chipVideos: MaterialButton
    private lateinit var chipFaved: MaterialButton
    private lateinit var chipSelect: MaterialButton
    private lateinit var fabDelete: MaterialButton
    private lateinit var http: HttpClient
    private lateinit var nav: MainNavigation
    private lateinit var session: CameraSessionInfo
    private lateinit var transfer: TransferGate
    private lateinit var events: Events

    fun bind(
        views: GalleryViews,
        http: HttpClient,
        nav: MainNavigation,
        session: CameraSessionInfo,
        transfer: TransferGate,
        events: Events,
        storage: MediaStorageResolver,
        pageAuto: Boolean,
        spinner: View,
    ) {
        grid = views.grid
        chipPhotos = views.chipPhotos
        chipVideos = views.chipVideos
        chipFaved = views.chipFaved
        chipSelect = views.chipSelect
        fabDelete = views.fabDelete
        this.http = http
        this.nav = nav
        this.session = session
        this.transfer = transfer
        this.events = events
        pagination = GalleryPagination(host, grid, spinner, session, storage, pageAuto, ::checkInterruptedBatch) { adapter }
        actions = GalleryActions(host, session, this,
            { path, starred -> adapter?.setStarredByPath(path, starred) }, ::removeFromGrid, transfer, events.receive)
        fabDelete.setOnClickListener { actions.onBulkDeleteClicked() }
        styleGallery(spinner)
        wireGalleryChips()
    }

    private fun styleGallery(spinner: View) {
        val palette = DashboardPalette.forMode(AppearanceSettings.dark(grid.resources.configuration))
        host.activity.requireViewById<View>(R.id.gridGroup).setBackgroundColor(palette.background)
        host.activity.requireViewById<View>(R.id.galleryFooter).setBackgroundColor(palette.panel)
        arrangeFooter()
        (spinner as CircularProgressIndicator).setIndicatorColor(palette.blue)

        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        val fill = ColorStateList(states, intArrayOf(palette.blue, palette.panel))
        val label = ColorStateList(states, intArrayOf(palette.onBlue, palette.ink))
        val ripple = ColorStateList.valueOf(palette.ripple)
        for (chip in arrayOf(chipPhotos, chipVideos, chipFaved, chipSelect)) {
            chip.backgroundTintList = fill
            chip.setTextColor(label)
            chip.rippleColor = ripple
        }
        fabDelete.backgroundTintList = ColorStateList.valueOf(palette.recording)
        fabDelete.setTextColor(palette.warning)
        fabDelete.iconTint = ColorStateList.valueOf(palette.warning)
        fabDelete.rippleColor = ripple
    }

    private val anonymousSource = java.util.UUID.randomUUID().toString()
    override val cameraSource get() = session.address ?: anonymousSource
    override val listed get() = adapter != null
    override fun selectedCount() = adapter?.selectedCount() ?: 0
    override fun selectedEntries() = adapter?.selectedEntries().orEmpty()
    override fun selectedKeys() = adapter?.selectedKeys().orEmpty()
    override fun dequeuePaths(paths: Collection<String>) {
        adapter?.dequeuePaths(paths)
        adapter?.refreshOriginals()
    }

    fun clear() {
        grid.adapter = null
        adapter = null
    }

    fun shutdown() {
        imageLoader?.shutdown()
        metaLoader?.shutdown()
    }

    // In landscape, stacking both progress bars above the actions can leave less than one grid cell.
    private fun arrangeFooter() {
        val footer = host.activity.requireViewById<LinearLayout>(R.id.galleryFooter)
        val landscape = grid.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        footer.orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        for (i in 0 until footer.childCount) {
            footer.getChildAt(i).updateLayoutParams<LinearLayout.LayoutParams> {
                width = if (landscape) 0 else LinearLayout.LayoutParams.MATCH_PARENT
                weight = if (landscape) 1f else 0f
                if (i == 0) {
                    val gap = (6 * grid.resources.displayMetrics.density).toInt()
                    bottomMargin = if (landscape) 0 else gap
                    marginEnd = if (landscape) gap else 0
                }
            }
        }
    }

    fun onOrientationChanged() {
        arrangeFooter()
        val cols = gridColumns()
        if (cols == gridCols) return
        gridCols = cols
        (grid.layoutManager as? GridLayoutManager)?.let { lm ->
            lm.spanCount = cols
            lm.spanSizeLookup.invalidateSpanIndexCache()
            grid.invalidateItemDecorations()
            grid.requestLayout()
        }
    }

    /** @param reached false when the datalink never handshook, so an empty [files] means "unreachable",
     *  not "empty camera". */
    fun show(files: List<CameraFile>, preserveFilters: Boolean = false, reached: Boolean = true) {
        // Reaching here = pairing + WiFi + datalink all worked → remember this camera, show the grid.
        events.mediaListed()
        nav.showGallery()
        events.renderStatus()
        if (!preserveFilters) resetGalleryChips()      // a fresh camera list starts unfiltered
        if (files.isEmpty()) {
            // Clear the grid before returning. The pill above has already been repainted with the
            // new camera's name, so leaving the previous camera's adapter in place shows one camera's
            // files under another camera's header — which reads as "this camera holds those videos".
            // An empty camera has to look empty.
            adapter = null
            grid.adapter = null
            imageLoader?.shutdown(); imageLoader = null
            metaLoader?.shutdown(); metaLoader = null
            events.queueChanged()        // nothing to download; drop any queue carried from the old camera
            if (!reached) { events.unreachable(); return }
            // "No media" and "media the camera will not list" look identical on screen, and the
            // camera itself can tell them apart: it reports each store's used space in the same
            // session. Real content behind a zero-length list is a card the camera is not indexing —
            // typically one written by another body, or not formatted in this one — and saying so is
            // the difference between a user checking their card and filing a bug against us.
            val st = session.status
            val usedMb = maxOf(st.sdTotalMb - st.sdFreeMb, 0) +
                maxOf(st.internalTotalMb - st.internalFreeMb, 0)
            if (usedMb > EMPTY_LIST_USED_MB) {
                logLine("No media listed, yet the camera reports ${usedMb / 1024} GB in use — the " +
                    "card may have been written by another camera, or may need formatting in this one.")
            } else {
                logLine("No media found on camera.")
            }
            host.toast(host.activity.getString(R.string.no_media_found, session.pillName()))
            return
        }
        imageLoader?.shutdown()
        metaLoader?.shutdown()
        val loader = ImageLoader(http, ::logLine)
        val ml = MetaLoader(http)
        imageLoader = loader
        metaLoader = ml
        gridCols = gridColumns()
        val ad = MediaGridAdapter(host.activity, files, loader, ml, gridCols, downloadedOriginals::contains,
            onOpen = { openPreview(it) }, onLongPress = { actions.onGridLongPress(it) })
        adapter = ad
        ad.onQueueChanged = { events.queueChanged() }
        // Bridge the live queue into the preview so swiping between items toggles it directly (see PreviewNav).
        io.longday.openaction.net.PreviewNav.originalSaved = downloadedOriginals::contains
        io.longday.openaction.net.PreviewNav.shooting = io.longday.openaction.net.PreviewShootingDetails(
            session.modelId, loader.jpegHeads, http::getRange)
        io.longday.openaction.net.PreviewNav.isQueued = { p -> ad.isQueuedPath(p) }
        io.longday.openaction.net.PreviewNav.trimFor = { p -> ad.trimForPath(p) }
        io.longday.openaction.net.PreviewNav.setQueued = { p, q, t, m -> ad.setQueuedByPath(p, q, t, m) }
        val lm = GridLayoutManager(host.activity, gridCols)
        // Reads the mutable gridCols so rotation can re-span without rebuilding the adapter (see
        // onConfigurationChanged) — headers span the full row at whatever the current column count is.
        lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) = if (ad.isHeader(position)) gridCols else 1
        }
        grid.layoutManager = lm
        installGridSpacing()
        grid.adapter = ad
        offered = false
        checkInterruptedBatch()
        applyChipsToAdapter()                          // re-apply any active filter to the fresh adapter
        events.queueChanged()                            // queue survives rebuilds (path-keyed) → reflect it
        pagination.installPullToLoadMore()
        logLine("Grid ready: ${files.size} files. Tap a cell to preview + queue, then Download. Long-press a cell to delete.")
    }

    /** 3 columns portrait, 6 landscape — matches the old GridView numColumns. */
    private fun gridColumns() =
        if (host.activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) 6 else 3

    // Only one spacing decoration is ever attached; re-created if the column count changes.
    private var gridSpacer: RecyclerView.ItemDecoration? = null

    /** Even ~6dp gaps between cells (a touch more than the old 2dp), full-bleed date headers. */
    private fun installGridSpacing() {
        gridSpacer?.let { grid.removeItemDecoration(it) }
        val gap = (host.activity.resources.displayMetrics.density * 3f).toInt()   // 3dp per edge → ~6dp between cells
        val dec = object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(outRect: android.graphics.Rect, view: View,
                                        parent: RecyclerView, state: RecyclerView.State) {
                val pos = parent.getChildAdapterPosition(view)
                if (pos != RecyclerView.NO_POSITION && adapter?.isHeader(pos) == true) {
                    outRect.set(0, gap, 0, 0)          // headers span full width; just breathe above
                } else {
                    outRect.set(gap, gap, gap, gap)
                }
            }
        }
        gridSpacer = dec
        grid.addItemDecoration(dec)
    }

    /** Wire the Photos/Videos/Faved/Select chips. Called once in onCreate; the chips act on whatever
     *  adapter is current (null before the first grid, which can't be reached without one). */
    private fun wireGalleryChips() {
        chipPhotos.setOnClickListener { if (chipPhotos.isChecked) chipVideos.isChecked = false; applyChipsToAdapter() }
        chipVideos.setOnClickListener { if (chipVideos.isChecked) chipPhotos.isChecked = false; applyChipsToAdapter() }
        chipFaved.setOnClickListener { adapter?.setFavedOnly(chipFaved.isChecked) }
        chipSelect.setOnClickListener { adapter?.setSelectMode(chipSelect.isChecked); events.queueChanged() }
        chipSelect.setOnLongClickListener {
            val ad = adapter ?: return@setOnLongClickListener true
            if (!chipSelect.isChecked) { chipSelect.isChecked = true; ad.setSelectMode(true) }
            ad.toggleAllVisible()
            true
        }
    }

    fun updateBulkDeleteFab(showCancel: Boolean) {
        val n = selectedCount()
        val show = n > 0 && chipSelect.isChecked && !showCancel
        if (show) fabDelete.text = host.activity.getString(R.string.delete_selected, n)
        fabDelete.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun resetGalleryChips() {
        chipPhotos.isChecked = false; chipVideos.isChecked = false
        chipFaved.isChecked = false; chipSelect.isChecked = false
    }

    /** Push the chips' current state onto the active adapter. */
    private fun applyChipsToAdapter() {
        val ad = adapter ?: return
        ad.setTypeFilter(when {
            chipPhotos.isChecked -> MediaGridAdapter.TypeFilter.PHOTOS
            chipVideos.isChecked -> MediaGridAdapter.TypeFilter.VIDEOS
            else -> MediaGridAdapter.TypeFilter.ALL
        })
        ad.setFavedOnly(chipFaved.isChecked)
        ad.setSelectMode(chipSelect.isChecked)
    }

    /** Open the full-screen preview for the tapped cell; queue changes flow back via the launcher. For a
     *  burst/interval group, first enumerate its frames off-UI (DUML group-expand, no probing) so the
     *  viewer opens with the thumbnail strip ready. */
    private fun openPreview(f: CameraFile) {
        val dl = session.datalink()
        if (f.isBurst && dl != null) {
            host.toast(host.activity.getString(if (f.isVideo) R.string.loading_chapters else R.string.loading_burst))
            Thread {
                val frames = runCatching { dl.expandBurstGroup(f) }.getOrElse { listOf(f) }
                host.main.post { launchPreview(f, frames) }
            }.start()
        } else launchPreview(f, emptyList())
    }

    private fun launchPreview(f: CameraFile, group: List<CameraFile>) {
        val ad = adapter ?: return
        // Hand the preview the current filtered list + the tapped item's index so it can swipe prev/next.
        io.longday.openaction.net.PreviewNav.items = ad.visibleFiles()
        val startIndex = ad.visibleIndexOf(f.path)
        previewLauncher.launch(MediaPreviewActivity.intent(
            host.activity, "192.168.2.1", f, startIndex, ad.isQueuedPath(f.path), ad.trimForPath(f.path), group, cameraSource))
    }

    /**
     * Drop one cell after a confirmed delete by rebuilding the grid without it.
     *
     * The surviving files keep their handles. This used to zero them all, on the worry that a delete
     * might shift the camera's object table and leave us holding a handle that now points at a
     * different file — which for an irreversible command is the worst possible failure. A Mimo capture
     * settles it: across two deletes, the second file's handle was byte-identical before and after the
     * first was destroyed. Mimo does re-list after each delete, but to refresh what it *shows*, not
     * because the handles moved. Zeroing them made every delete after the first look unavailable.
     */
    private fun removeFromGrid(paths: Set<String>) {
        val ad = adapter ?: return
        // Drop them from the queue as well, or the Download FAB keeps counting files that no longer
        // exist and a later download tries to fetch them.
        ad.dequeuePaths(paths)
        show(ad.allFilesSnapshot().filter { it.path !in paths }, preserveFilters = true)
    }

    private companion object {
        /** Used space that makes an empty media list worth questioning rather than reporting.
         *  Comfortably above the few hundred MB of thumbnails, logs and settings a camera keeps
         *  on a card it considers empty. */
        private const val EMPTY_LIST_USED_MB = 2_000
    }
}
