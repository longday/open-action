package io.longday.openaction.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import android.content.ActivityNotFoundException
import androidx.core.net.toUri
import io.longday.openaction.R
import io.longday.openaction.camera.CameraSession
import io.longday.openaction.core.BatteryHistory
import io.longday.openaction.core.BatterySeries
import io.longday.openaction.core.FileStep
import io.longday.openaction.duml.DjiMessage
import io.longday.openaction.export.ExportService
import io.longday.openaction.net.HttpClient
import io.longday.openaction.rsdk.GpsService
import io.longday.openaction.rsdk.GpsSyncState
import io.longday.openaction.ui.main.*
import io.longday.openaction.update.Updates
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity(), MainHost, MainNavigation {
    override val activity get() = this
    override val main = Handler(Looper.getMainLooper())
    override val isUiAlive get() = !isFinishing && !isDestroyed
    override var isForeground = false
        private set
    override val galleryVisible get() = views.gridGroup.isVisible

    override fun toast(s: String) {
        main.post { android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show() }
    }

    // Activity result keys depend on this registration order, including after process death.
    private val gallery = GalleryCoordinator(this)
    private val scan = ScanCoordinator(this)
    private val wifi = WifiDatalinkFlow(this)
    private val wake = CameraWakeController(this)
    /** Survives the video picker together with the activity's state. */
    private var videoTool: String? = null
    private val pickVideo = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val uri = result.data?.data
        if (uri?.scheme == "content") startActivity(Intent(this, VideoExportActivity::class.java).setData(uri).putExtra(VideoExportActivity.TOOL, videoTool))
        else toast(getString(R.string.video_export_failed))
    }

    private val http = HttpClient("192.168.2.1") { s -> logLine(s) }
    private val transfer = TransferGate()
    private lateinit var views: MainViews
    private lateinit var appearance: AppearanceController
    private lateinit var settings: SettingsDialogs
    private lateinit var connection: ConnectionCoordinator
    private lateinit var dashboard: RemoteDashboardCoordinator
    private lateinit var stream: RtmpCoordinator
    private lateinit var cameras: CameraListCoordinator
    private var streamPage: RtmpForm? = null
    private lateinit var banner: SessionLockBanner
    private lateinit var gps: GpsSyncCoordinator
    private lateinit var remoteDialog: CameraRemoteDialog
    private lateinit var download: DownloadCoordinator
    private lateinit var export: ExportCoordinator
    private var updates: UpdateController? = null
    private var closingApp = false

    private fun openPreparation(originals: ArrayList<Uri>) {
        if (!isForeground) {
            DownloadService.deliver(this, originals)
            return
        }
        startActivity(Intent(this, VideoExportActivity::class.java).apply {
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, originals)
        })
    }

    private fun busySnapshot(recentSleepReady: Boolean = false) = BusySnapshot(
        foreground = isForeground,
        uiAlive = isUiAlive,
        reopening = appearance.reopening,
        special = LaunchHooks.read(IntentExtras(intent)).special,
        dashboardVisible = dashboard.visible,
        controlsUnlocked = dashboard.controlsUnlocked,
        gpsLocked = GpsSyncState.locked,
        gpsPending = gps.permissionPending,
        connecting = connection.connecting,
        scanPending = scan.hasPendingScan,
        scanning = scan.isScanning,
        transferring = transfer.running || DownloadService.active != null || ExportService.holdsCamera,
        resumeOnRejoin = connection.resumePending,
        datalinkHeld = connection.datalink() != null,
        sessionInFlight = wifi.sessionInFlight,
        wifiUp = connection.wifiUp,
        joinerHeld = wifi.joinerHeld,
        gattHeld = connection.gattHeld,
        streamBusy = stream.rtmpBusy,
        streaming = stream.rtmpStreaming,
        recentSleepReady = recentSleepReady,
    )

    private val dashboardBatteryTick = object : Runnable {
        override fun run() {
            if (!dashboard.installed) return
            BatteryHistory.phone(this@MainActivity)
            if (GpsSyncState.locked && dashboard.visible) dashboard.refreshLibrary()
            appearance.updateIfIdle()
            main.postDelayed(this, BatterySeries.INTERVAL)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        appearance = AppearanceController(this) { busySnapshot() }
        appearance.beforeCreate()
        super.onCreate(savedInstanceState)
        // Launcher re-entry can stack a second home screen above an editor in a shortcut task.
        if (!isTaskRoot && intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            finish()
            return
        }
        appearance.afterCreate()
        setContentView(R.layout.activity_main)
        views = MainViews(this)
        appearance.updateMainSystemBars(views.root, null)
        // targetSdk 35+ forces edge-to-edge: android:statusBarColor/navigationBarColor in the theme are
        // ignored and the window draws under the bars. Pad the root by the bar + cutout insets so the
        // selector header and the bottom progress area stay clear of them.
        ViewCompat.setOnApplyWindowInsetsListener(views.root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        // targetSdk 36 turns predictive back on by default, and onBackPressed() is no longer called.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    streamPage != null -> showSelector()
                    galleryVisible && (transfer.running || connection.resumePending) -> toast(getString(R.string.download_running))
                    galleryVisible || views.selectorGroup.isVisible -> showSelector()
                    scan.cancelFiles() || dashboard.back() -> Unit
                    else -> {
                        isEnabled = false
                        try { onBackPressedDispatcher.onBackPressed() } finally { isEnabled = true }
                    }
                }
            }
        })

        val creationHooks = LaunchHooks.read(IntentExtras(intent))
        val guards = RowGuards(this) { stream.holdsLink }
        cameras = CameraListCoordinator(this, views.cameraList, views.rescan, scan, guards,
            CameraListCoordinator.Routes(
                scan = { scan.start(select = true) },
                connect = { connection.choose(it) },
                livestream = ::openStream,
                gps = { gps.onRowGps(it) },
                renderDashboard = { dashboard.render(); streamPage?.render() },
                updateScanStatus = scan::updateStatus,
            ))
        settings = SettingsDialogs(this, cameras, appearance, { busySnapshot() },
            { dashboard.remote }, { dashboard.render() })
        stream = RtmpCoordinator(this, guards, creationHooks.pin, RtmpCoordinator.Events(
            stateChanged = ::renderSession,
            readingsChanged = { streamPage?.renderReadings() },
            ended = scan::rediscoverAfterStream,
        ))
        remoteDialog = CameraRemoteDialog(this)
        banner = SessionLockBanner(this, views.lockBanner, views.rescan, cameras, stream, remoteDialog::show, ::openStream)
        gps = GpsSyncCoordinator(this, savedInstanceState, cameras, settings, guards, stream,
            GpsSyncCoordinator.Events(
                stateChanged = ::renderSession,
                teardown = { connection.teardown() },
                remoteStarted = { address ->
                    if (views.selectorGroup.isVisible) showSelector()
                    dashboard.showRemote(address)
                },
                anyRecording = { dashboard.remote?.recording() ?: (GpsSyncState.remoteStatus.recording == true) },
            ))
        wake.bind(cameras, ::busySnapshot)
        dashboard = RemoteDashboardCoordinator(this, cameras, scan, settings, gps,
            wake, stream) { scan.start(select = true) }
        val storage = MediaStorageResolver(http) { connection.model }
        connection = ConnectionCoordinator(this, this, scan, cameras, wifi, views.statusPill,
            ConnectionCoordinator.Events(
                mediaListed = { files, reached ->
                    if (!reached || !isForeground || !export.take(files)) {
                        connection.steps.finish(reached)
                        gallery.show(files, reached = reached)
                    }
                },
                opening = { showConnections(it) },
                networkChanged = {
                    connection.renderGalleryStatus()
                    download.onNetworkChanged()
                },
                selectorRequested = ::showSelector,
                linkLost = gallery::clear,
                keptLost = {
                    val address = connection.address
                    connection.teardown()
                    if (address != null && !export.openFiles(address, false)) showSelector()
                },
            ), creationHooks, storage)
        download = DownloadCoordinator(this, http, gallery, transfer, creationHooks.noJoin, { connection.model.isDrone }, connection::network, wifi::retryNetwork,
            gallery::updateBulkDeleteFab, views.overallBar, views.fileBar, views.overallText,
            views.fileText, views.progressArea, views.fabDownload, ::openPreparation)
        val remoteView = dashboard.setup(views.root)
        export = ExportCoordinator(this, this, cameras, connection, storage, gps)
        remoteView.onExport = { ExportActivity.open(this, null) }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { ExportService.state.collect(remoteView::renderExport) }
        }
        remoteView.library.supportsStream = { cameraRow(it)?.model?.livestream == true }
        remoteView.library.streamStatus = stream::statusFor
        remoteView.library.streamLive = stream::liveFor
        remoteView.library.onExport = { ExportActivity.open(this, it) }
        remoteView.library.onStream = { address -> cameraRow(address)?.let(::openStream) }
        remoteView.onContribute = {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Updates.PROJECT.toUri()))
            } catch (_: ActivityNotFoundException) {
                toast(Updates.PROJECT)
            }
        }
        remoteView.onCloseApp = {
            // Unlike Home or Back, explicit exit also ends the foreground remote session.
            scan.onDestroy()
            stream.shutdown {
                closingApp = true
                stopService(Intent(this, GpsService::class.java))
                download.closeApp { finishAndRemoveTask() }
            }
        }
        remoteView.onLocalVideo = {
            showChoices(this, getString(R.string.video_tools), R.string.video_tools_note, VideoExportActivity.Tool.entries.map { tool ->
                Choice(tool.title, tool.text) {
                    videoTool = tool.name
                    pickVideo.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "video/mp4"
                        putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                    })
                }
            })
        }
        remoteView.onMore = {
            scan.cancelFiles()
            dashboard.home()
            showConnections()
            if (!GpsSyncState.locked && !stream.holdsLink && !scan.isScanning) scan.start(select = true)
        }
        fun filesBlocker(): Int? = when {
            ExportService.holdsCamera -> R.string.export_active
            gps.permissionPending || stream.holdsLink -> R.string.remote_unavailable_camera_busy
            DownloadService.active != null || transfer.running || connection.resumePending -> R.string.download_running
            connection.connecting || galleryVisible -> R.string.remote_unavailable_camera_busy
            else -> null
        }
        fun filesAllowed(): Boolean {
            val reason = filesBlocker()
                ?: R.string.remote_unavailable_session_active.takeIf { GpsSyncState.locked }
                ?: return true
            toast(getString(reason))
            return false
        }
        fun browse(address: String) {
            val row = cameras.rows.firstOrNull { it.mac.equals(address, true) } ?: return
            if (!filesAllowed()) return
            if (!row.inRange || row.device == null) {
                guards.notInRange(row)
                return
            }
            cameras.onTap(row)
        }
        fun openFiles(address: String, justReleased: Boolean = false): Boolean {
            val row = cameras.rows.firstOrNull { it.mac.equals(address, true) }
            if (row == null || !filesAllowed()) return false
            dashboard.home()
            if (row.saved) {
                showConnections(row.name ?: row.model.name)
                if (connection.resume(address)) {
                    scan.cancelFiles()
                    return true
                }
                connection.steps.begin(address, FileStep.SEARCH)
                scan.openFiles(address, justReleased)
            } else {
                scan.cancelFiles()
                browse(address)
            }
            return true
        }
        remoteView.library.onFiles = { address ->
            if (GpsSyncState.locked && filesBlocker() == null) {
                gps.offerRelease(R.string.library_disconnect_offer) { openFiles(address, justReleased = true) }
            } else openFiles(address)
        }
        remoteView.library.onChooseFiles = { address, name ->
            showChoices(this, name, null, listOf(
                Choice(R.string.files_browse, R.string.files_browse_about) { remoteView.library.onFiles(address) },
                Choice(R.string.export_title, R.string.files_export_about) { ExportActivity.open(this, address) },
            ))
        }
        export.openFiles = ::openFiles
        gallery.bind(views.gallery, http, this, connection, transfer, GalleryCoordinator.Events(
                queueChanged = download::onQueueChanged,
                restore = download::restore,
                prepared = ::openPreparation,
                mediaListed = connection::onMediaListed,
                renderStatus = connection::renderGalleryStatus,
                unreachable = wifi::reportUnreachable,
            ), storage, creationHooks.pageAuto, views.loadMoreSpinner)
        LogExportController(this, remoteView.saveLogs)
        if (Updates.available(this)) updates = UpdateController(this, remoteView) {
            dashboard.resting && streamPage == null && !stream.holdsLink && !transfer.running &&
                DownloadService.active == null && !ExportService.active && GpsSyncState.remoteStatus.recording != true
        }
        scan.bind({ connection.connecting }, ScanCoordinator.Events(
            onScanStarting = connection::onScanStarting,
            onCamerasChanged = {
                cameras.rebuild()
                if (connection.steps.searching && scan.pendingFiles == null) showSelector()
            },
            onAutoPick = { connection.choose(it) },
            onShortcutCameraSeen = dashboard::onShortcutCameraSeen,
            onFilesReady = ::browse,
            canWatch = { streamPage == null && !busySnapshot().blocksDiscovery() && !stream.holdsLink },
            onPresence = { gps.connectEnabled(it, dashboard.remoteAddress) },
        ))

        logLine("Open Action $packageName started")
        selfTestDuml()

        // Test hooks: `--es pin <v>` overrides the pairing PIN; `--ez autoscan true` auto-starts
        // a scan (perms permitting) so device testing doesn't depend on tapping. Dormant otherwise.
        if (creationHooks.pin != null) logLine("Pairing PIN override supplied")
        // `--ez nojoin true`: phone is already on the AP via Android WiFi settings, so skip the join +
        // bindProcessToNetwork. Needed to capture our own session — see maybeStartOffload.
        if (creationHooks.noJoin) {
            logLine("nojoin: will use the current default network, no WiFi join")
        }
        // `--ez nowriterefresh true`: don't re-register before a write, so writes land on a session old
        // enough to have drifted. Needed to see whether the control window still loses them.
        if (creationHooks.noWriteRefresh) {
            CameraSession.debugNoWriteRefresh = true
            logLine("nowriterefresh: writes will go out on old sessions, no re-registration")
        }
        // Pagination evidence hooks (DEBUG): `--ez pageforce true` walks past a short page; `--ei pagesize N`
        // asks for N records per query; `--ez pageauto true` keeps loading older pages by itself until
        // the session says there are none, so a full walk needs no pulling.
        if (creationHooks.pageForce) {
            CameraSession.debugPageForce = true
            logLine("pageforce: paging ignores the short-page end test")
        }
        creationHooks.pageSize?.let {
            CameraSession.debugPageSize = it
            logLine("pagesize: asking for $it records per list query")
        }
        if (creationHooks.pageAuto) {
            logLine("pageauto: older pages load automatically")
        }
        if (creationHooks.autoScan) {
            main.postDelayed({ scan.start(select = true) }, 500)
        }
        // WiFi-only flow (AP already awake): `--ez wifi true --es ssid X --es pass <psk>`.
        if (creationHooks.wifi) {
            val ssid = creationHooks.ssid
            val pass = creationHooks.pass
            val owner = connection.network
            main.postDelayed({ if (owner === connection.network) wifi.startWifiFlow(ssid, pass) }, 500)
        }
        // Full offload (test): `--ez offload true [--es pick <name|brand>]` — auto-picks a camera.
        if (creationHooks.offload && DownloadService.active == null) {
            logLine("OFFLOAD (intent)")
            val pick = creationHooks.pick
            main.postDelayed({ scan.start(select = true, pick = pick) }, 500)
        }
        appearance.updateMainSystemBars(views.root, dashboard.surfaceColor)
        dashboard.restore(savedInstanceState)
        videoTool = savedInstanceState?.getString(VideoExportActivity.TOOL)
        cameras.rebuild()
        // Keep the launcher App Shortcuts in sync with the current paired-camera set on every launch.
        CameraShortcuts.refresh(this)
        // App Shortcut launch: the user long-pressed the app icon and picked a paired camera. Assume
        // it's powered on and advertising, so scan and auto-connect to that MAC — same path as a tap.
        val shortcutMac = creationHooks.shortcutMac.takeIf { savedInstanceState == null }
        if (shortcutMac != null) { scan.armShortcut(shortcutMac); logLine("shortcut: connect to $shortcutMac") }
        when {
            shortcutMac != null -> main.postDelayed({ scan.start(select = true) }, 300)
            !creationHooks.hookDriving -> {
                if (savedInstanceState == null && !intent.hasExtra(ExportActivity.SCENARIO)) dashboard.openOnLaunch()
                dashboard.render()
            }
        }
        // The radios' state is ready only after the screen has resumed.
        if (savedInstanceState == null) main.postDelayed({
            // A camera shortcut or an export has its own screen.
            if (!export.request(intent) && shortcutMac == null && !creationHooks.hookDriving) {
                if (dashboard.resting) updates?.onLaunch() else dashboard.onHome = { updates?.onLaunch() }
            }
        }, 300)
    }

    /**
     * A launcher App Shortcut was tapped while we were already running (singleTop). Tear down any live
     * session, return to the selector, and connect to the chosen camera by MAC — see [CameraShortcuts].
     */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dashboard.renderGuide()
        if (export.request(intent)) return
        val mac = LaunchHooks.read(IntentExtras(intent)).shortcutMac ?: return
        if (transfer.running || connection.resumePending) {
            toast(getString(R.string.download_running)); return
        }
        if (ExportService.holdsCamera) {
            toast(getString(R.string.export_active)); return
        }
        if (GpsSyncState.locked || stream.holdsLink) {
            toast(getString(R.string.remote_unavailable_session_active)); return
        }
        logLine("shortcut (running): connect to $mac")
        showSelector()
        scan.armShortcut(mac)
        scan.start(select = true)
    }

    override fun onResume() {
        super.onResume()
        if (ExportService.resume(this)) startActivity(Intent(this, ExportActivity::class.java))
        isForeground = true
        download.reattach()
        gallery.checkInterruptedBatch()
        scan.onResume()
        dashboard.remote?.expireStaleReadings()
        dashboard.render()
        dashboard.renderGuide()
        settings.resume()
        DownloadService.takeDelivery(this)?.let(::openPreparation)
    }

    override fun onPause() {
        isForeground = false
        scan.pauseWatch()
        settings.pause()
        wake.cancel()
        super.onPause()
    }

    override fun onDestroy() {
        if (!::views.isInitialized) return super.onDestroy()
        dashboard.destroy()
        settings.dismiss()
        remoteDialog.dismiss()
        updates?.dismiss()
        download.detach(connection)
        wifi.invalidate()
        super.onDestroy()
        // Deliberately NOT closing the log file here: GPS sync runs as a foreground service and the
        // user is usually out with the Activity long gone, so the file has to stay open for it. Every
        // line is flushed, so nothing is lost if the process dies; the toggle closes it explicitly.
        connection.closeSession()
        stream.stop()
        scan.onDestroy()
        connection.releaseRadios()
        gallery.shutdown()
        // Android otherwise keeps the process cached, including process-scoped reconnect state.
        if (closingApp) android.os.Process.killProcess(android.os.Process.myPid())
    }

    override fun onPostResume() {
        super.onPostResume()
        gps.onPostResume(dashboard.remoteAddress)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        dashboard.save(outState)
        gps.save(outState)
        super.onSaveInstanceState(outState)
        outState.putString(VideoExportActivity.TOOL, videoTool)
    }

    override fun onStart() {
        super.onStart()
        main.post(dashboardBatteryTick)
        gps.attach()
    }

    override fun onStop() {
        main.removeCallbacks(dashboardBatteryTick)
        dashboard.releaseBinding()
        super.onStop()
        gps.detach()
    }

    /**
     * We opt out of Activity recreation on rotation (manifest `configChanges`) so a flip keeps the live
     * camera session — BLE/datalink/WiFi and the loaded grid — instead of tearing it all down and bouncing
     * to the selector. The only thing that actually needs to change is the grid's column count, so re-span
     * the layout manager in place (scroll position, queue and connection all preserved).
     */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        connection.renderGalleryStatus()
        download.updateFab()
        appearance.updateIfIdle()
        gallery.onOrientationChanged()
    }

    private fun selfTestDuml() {
        try {
            val payload = io.longday.openaction.duml.DjiPairMessagePayload("love").encode()
            val msg = DjiMessage(target = 0x0702, id = 0x8092, type = 0x450740, payload = payload)
            val bytes = msg.encode()
            val decoded = DjiMessage.fromBytes(bytes)
            logLine("DUML self-test ok (${bytes.size} B): ${decoded.format()}")
        } catch (t: Throwable) {
            logLine("DUML self-test FAILED: ${t.message}")
        }
    }

    private fun cameraRow(address: String) = cameras.rows.firstOrNull { it.mac.equals(address, true) }

    private fun renderSession() {
        banner.render()
        dashboard.render()
        streamPage?.render()
    }

    private fun openStream(row: CamRow) {
        if (!row.model.livestream || streamPage != null) return
        scan.cancelFiles()
        dashboard.setVisible(false)
        views.selectorGroup.isVisible = false
        appearance.updateMainSystemBars(views.root, dashboard.surfaceColor)
        val page = RtmpForm(this, row, stream, ::cameraRow,
            { GpsSyncState.locked || gps.permissionPending },
            { released -> gps.offerRelease(R.string.stream_disconnect_offer, released) },
            { scan.isScanning }, { scan.start(select = true) }, { scan.rediscoverAfterStream(row.mac) }, ::showSelector)
        streamPage = page
        views.root.addView(page, -1, -1)
        if (!stream.holdsLink && !GpsSyncState.locked && !row.inRange && !scan.isScanning) {
            scan.start(select = true)
        }
    }

    private fun showConnections(target: String? = null) {
        dashboard.setVisible(false)
        views.selectorGroup.visibility = View.VISIBLE
        views.cameraList.visibility = if (target == null) View.VISIBLE else View.GONE
        views.rescan.visibility = views.cameraList.visibility
        views.selectorHint.visibility = views.cameraList.visibility
        findViewById<android.widget.TextView>(R.id.connectionTitle).text = if (target == null)
            getString(R.string.library_connections) else getString(R.string.library_connecting, target)
        appearance.updateMainSystemBars(views.root, if (target == null) null else dashboard.surfaceColor)
        banner.render()
    }

    override fun showGallery() {
        dashboard.setVisible(false)
        views.selectorGroup.visibility = View.GONE
        views.gridGroup.visibility = View.VISIBLE
        appearance.updateMainSystemBars(views.root, dashboard.surfaceColor)
    }

    override fun showSelector() {
        export.cancel()
        connection.steps.finish(false)
        scan.cancelFiles()
        streamPage?.let {
            it.hideKeyboard()
            views.root.removeView(it)
            streamPage = null
        }
        // Returning to the overview must release Bluetooth and its 1 Hz keepalive at once. Leaving the old GATT connected (+ keepalive pinging it) kept the
        // camera from re-advertising ("not available" on rescan) and wedged the next camera's connect on
        // its first GATT step. connection.leave is null-safe/idempotent, so redundant callers are fine.
        connection.leave()
        views.gridGroup.visibility = View.GONE
        views.selectorGroup.visibility = View.GONE
        dashboard.setVisible(true)
        appearance.updateMainSystemBars(views.root, dashboard.surfaceColor)
        dashboard.home()
    }
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            MainRequestCodes.REQ_GPS_PERMS -> gps.onPermissionResult()
            MainRequestCodes.REQ_PERMS -> scan.onPermissionResult(permissions, grantResults)
        }
    }
}
