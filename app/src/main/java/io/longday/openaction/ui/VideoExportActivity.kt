package io.longday.openaction.ui

import android.content.ContentResolver
import android.content.Intent
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.content.OperationApplicationException
import android.net.Uri
import android.os.Bundle
import android.os.RemoteException
import android.text.format.DateUtils
import android.view.View
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.IntentCompat
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.textfield.TextInputLayout
import io.longday.openaction.R
import io.longday.openaction.net.PreparedMedia
import io.longday.openaction.net.LocalVideo.Result
import io.longday.openaction.net.VideoCut
import com.google.android.material.button.MaterialButtonToggleGroup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.NumberFormat
import kotlin.coroutines.coroutineContext

class VideoExportActivity : AppCompatActivity() {
    /** What the owner wants from a video on the phone. Files from the gallery come without a choice. */
    internal enum class Tool(val title: Int, val text: Int) {
        TRIM(R.string.video_trim_mode, R.string.video_trim_about),
        SPLIT(R.string.video_split_mode, R.string.video_split_about),
        LOCATION(R.string.video_location_mode, R.string.video_location_about),
    }

    private val model by viewModels<VideoExportModel>()
    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) model.chooseFolder(tree)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_video_export)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.exportRoot)) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or
                WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        val tool = intent.getStringExtra(TOOL)?.let(Tool::valueOf)
        findViewById<MaterialToolbar>(R.id.exportToolbar).apply {
            setNavigationOnClickListener { finish() }
            tool?.let { setTitle(it.title) }
        }
        val input = findViewById<TextInputLayout>(R.id.splitInput)
        val seconds = findViewById<TextView>(R.id.splitSeconds)
        val status = findViewById<TextView>(R.id.exportStatus)
        val cancel = findViewById<View>(R.id.exportCancel)
        val resolver = applicationContext.contentResolver
        val modes = findViewById<MaterialButtonToggleGroup>(R.id.cutMode)
        val endInput = findViewById<TextInputLayout>(R.id.endInput)
        val endSeconds = findViewById<TextView>(R.id.endSeconds)
        val save = findViewById<TextView>(R.id.exportSplit)
        fun showMode(trim: Boolean) {
            input.error = null
            input.hint = getString(if (trim) R.string.video_start else R.string.video_position)
            endInput.isVisible = trim
            findViewById<TextView>(R.id.cutHint).setText(if (trim) R.string.video_trim_hint else R.string.video_split_hint)
            save.setText(if (trim) R.string.video_trim_save else R.string.video_split)
        }
        modes.addOnButtonCheckedListener { _, id, checked -> if (checked) showMode(id == R.id.trimMode) }
        modes.isVisible = tool == null
        findViewById<View>(R.id.cutDivider).isVisible = tool == null
        if (tool == Tool.TRIM) modes.check(R.id.trimMode)
        showMode(tool == Tool.TRIM)
        val folder = findViewById<TextView>(R.id.exportFolder)
        val whole = findViewById<TextView>(R.id.exportLocation)
        val all = findViewById<View>(R.id.exportAll)
        folder.setOnClickListener { folderPicker.launch(model.folder ?: PHONE_FOLDER) }
        all.setOnClickListener { model.export(resolver, cacheDir, null, all = true) }
        whole.setOnClickListener {
            input.error = null
            model.export(resolver, cacheDir, null)
        }
        save.setOnClickListener {
            val video = model.item?.video ?: return@setOnClickListener
            val start = seconds.text.toString().toLongOrNull()?.times(1_000_000)
            val end = endSeconds.text.toString().toLongOrNull()?.times(1_000_000)
            val duration = video.durationMs * 1000
            val trim = modes.checkedButtonId == R.id.trimMode
            val cut = when {
                start == null -> null
                trim -> VideoCut.Trim(start, end).takeIf { it.valid(duration) }
                start > 0 && start < duration -> VideoCut.Split(start)
                else -> null
            }
            if (cut == null) {
                status.isVisible = false
                input.error = getString(if (trim) R.string.video_invalid_range else R.string.video_invalid_position)
            } else {
                input.error = null
                model.export(resolver, cacheDir, cut)
            }
        }
        cancel.setOnClickListener { model.cancel() }
        val locates = tool == null || tool == Tool.LOCATION
        model.state.observe(this) { state ->
            val item = model.item
            val target = model.folder
            val choosing = model.fromGallery && target == null
            val video = item?.video
            findViewById<TextView>(R.id.exportName).text = item?.name
            findViewById<TextView>(R.id.exportDuration).text = video?.let { DateUtils.formatElapsedTime(it.durationMs / 1000) }
            folder.text = target?.let { getString(R.string.prep_target, DocumentsContract.getTreeDocumentId(it).substringAfterLast('/')) }
                ?: getString(R.string.prep_folder)
            findViewById<View>(R.id.exportNotice).isVisible = model.fromGallery || target != null
            findViewById<View>(R.id.exportCuts).isVisible = video != null && !choosing && tool != Tool.LOCATION
            findViewById<View>(R.id.exportLocationHint).isVisible = !model.fromGallery && target == null && locates
            whole.isVisible = !choosing && locates
            whole.setText(if (target == null) R.string.video_location else R.string.prep_save)
            all.isVisible = target != null && model.remaining > 1
            if (state.completed > 0) {
                seconds.text = ""
                endSeconds.text = ""
                input.error = null
            }
            if (state.busy) {
                WindowCompat.getInsetsController(window, seconds).hide(WindowInsetsCompat.Type.ime())
                currentFocus?.clearFocus()
            }
            findViewById<View>(R.id.exportProgress).isVisible = state.busy
            findViewById<View>(R.id.exportActions).isVisible = item != null && !state.busy
            cancel.isVisible = state.busy && item != null
            status.text = when {
                state.trimmed != null -> getString(R.string.video_trim_saved,
                    formatSeconds(state.trimmed.startUs), formatSeconds(state.trimmed.endUs))
                state.splitUs != null -> getString(R.string.video_parts_saved, formatSeconds(state.splitUs))
                state.completed > 0 || state.failed.isNotEmpty() -> buildString {
                    append(getString(R.string.prep_done, state.completed, if (model.fromGallery) model.remaining else 0))
                    if (state.failed.isNotEmpty()) append("\n").append(getString(R.string.prep_skipped, state.failed.joinToString()))
                    if (state.missing.isNotEmpty()) append("\n").append(getString(R.string.prep_missing, state.missing.joinToString()))
                    state.message?.let { append("\n").append(getString(it)) }
                }
                state.message != null -> getString(state.message)
                else -> null
            }
            status.isVisible = status.text.isNotEmpty()
        }
        val files = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        model.load(resolver, files ?: listOf(requireNotNull(intent.data)), files != null)
    }

    private fun formatSeconds(us: Long) = NumberFormat.getNumberInstance().format(us / 1_000_000.0)

    companion object {
        const val TOOL = "video_tool"
    }
}

internal class VideoExportModel : ViewModel() {
    data class State(val busy: Boolean = false, val message: Int? = null, val splitUs: Long? = null,
                     val trimmed: Result.Trimmed? = null, val completed: Int = 0,
                     val missing: List<String> = emptyList(), val failed: List<String> = emptyList())
    private val skipped = mutableListOf<String>()
    private val unlocated = mutableListOf<String>()
    private var saved = 0

    private fun report(message: Int? = null) =
        State(message = message, completed = saved, missing = unlocated.toList(), failed = skipped.toList())
    val state = MutableLiveData<State>()
    private lateinit var files: List<Uri>
    private var index = 0
    val remaining get() = files.size - index
    var folder: Uri? = null
        private set
    var item: PreparedMedia? = null
        private set
    var fromGallery = false
        private set
    @Volatile private var cancelled = false

    fun chooseFolder(tree: Uri) {
        folder = tree
        state.value = report()
    }

    fun load(resolver: ContentResolver, uris: List<Uri>, gallery: Boolean) {
        if (state.value != null) return
        files = uris
        fromGallery = gallery
        runTask {
            loadNext(resolver)
            report()
        }
    }

    private suspend fun loadNext(resolver: ContentResolver) {
        item = null
        while (remaining > 0) {
            val uri = files[index]
            try {
                item = withContext(Dispatchers.IO) { PreparedMedia.read(resolver, uri, fromGallery) }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                if (!fromGallery) throw e
            } catch (e: RuntimeException) {
                // A malformed input can also be rejected by MediaMetadataRetriever.
                if (!fromGallery) throw e
            }
            val name = withContext(Dispatchers.IO) {
                try {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    }
                } catch (_: SecurityException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                }
            }
            skipped.add(name ?: "#${index + 1}")
            index++
        }
    }

    fun cancel() { cancelled = true }

    fun export(resolver: ContentResolver, cache: File, cut: VideoCut?, all: Boolean = false) {
        val selected = item ?: return
        if (state.value?.busy == true) return
        cancelled = false
        runTask {
            val context = coroutineContext
            val checkpoint = {
                context.ensureActive()
                if (cancelled) throw CancellationException()
            }
            val tree = folder
            if (tree != null) {
                if (!fromGallery) {
                    saved = 0
                    unlocated.clear()
                }
                do {
                    val current = requireNotNull(item)
                    val names = withContext(Dispatchers.IO) { current.deliver(resolver, tree, cache, cut, checkpoint) }
                        ?: return@runTask report(R.string.video_no_keyframe)
                    unlocated.addAll(names)
                    saved++
                    if (fromGallery) {
                        index++
                        loadNext(resolver)
                    }
                } while (all && remaining > 0)
                return@runTask report()
            }
            val result = withContext(Dispatchers.IO) {
                requireNotNull(selected.video).export(resolver, cut, checkpoint)
            }
            when (result) {
                Result.Located -> State(message = R.string.video_location_saved)
                Result.NoLocation -> State(message = R.string.video_no_fix)
                Result.NoKeyframe -> State(message = R.string.video_no_keyframe)
                is Result.Split -> State(splitUs = result.boundaryUs)
                is Result.Trimmed -> State(trimmed = result)
            }
        }
    }

    private fun runTask(task: suspend () -> State) {
        state.value = State(busy = true)
        viewModelScope.launch {
            fun failure() = report(if (fromGallery || folder != null) R.string.prep_failed else R.string.video_export_failed)
            state.value = try {
                task()
            } catch (e: CancellationException) {
                ensureActive()
                report(R.string.video_cancelled)
            } catch (_: IOException) {
                failure()
            } catch (_: RemoteException) {
                failure()
            } catch (_: OperationApplicationException) {
                failure()
            } catch (_: RuntimeException) {
                // Extractors, codecs and document providers signal malformed or unavailable media here.
                failure()
            }
        }
    }
}
