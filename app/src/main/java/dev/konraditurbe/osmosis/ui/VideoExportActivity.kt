package dev.konraditurbe.osmosis.ui

import android.content.ContentResolver
import android.content.OperationApplicationException
import android.net.Uri
import android.os.Bundle
import android.os.RemoteException
import android.text.format.DateUtils
import android.view.View
import android.widget.TextView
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
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.net.LocalVideo
import dev.konraditurbe.osmosis.net.LocalVideo.Result
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.NumberFormat

class VideoExportActivity : AppCompatActivity() {
    private val model by viewModels<VideoExportModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_video_export)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.exportRoot)) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or
                WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        findViewById<MaterialToolbar>(R.id.exportToolbar).setNavigationOnClickListener { finish() }
        val input = findViewById<TextInputLayout>(R.id.splitInput)
        val seconds = findViewById<TextView>(R.id.splitSeconds)
        val status = findViewById<TextView>(R.id.exportStatus)
        val cancel = findViewById<View>(R.id.exportCancel)
        val resolver = applicationContext.contentResolver
        findViewById<View>(R.id.exportLocation).setOnClickListener {
            input.error = null
            model.export(resolver, null)
        }
        findViewById<View>(R.id.exportSplit).setOnClickListener {
            val video = model.video ?: return@setOnClickListener
            val point = seconds.text.toString().toLongOrNull()
            if (point == null || point <= 0 || point * 1000 >= video.durationMs) {
                status.isVisible = false
                input.error = getString(R.string.video_invalid_position)
            } else {
                input.error = null
                model.export(resolver, point * 1_000_000)
            }
        }
        cancel.setOnClickListener { model.cancel() }
        model.state.observe(this) { state ->
            val video = model.video
            findViewById<TextView>(R.id.exportName).text = video?.name
            findViewById<TextView>(R.id.exportDuration).text = video?.let { DateUtils.formatElapsedTime(it.durationMs / 1000) }
            if (state.busy) {
                WindowCompat.getInsetsController(window, seconds).hide(WindowInsetsCompat.Type.ime())
                seconds.clearFocus()
            }
            findViewById<View>(R.id.exportProgress).isVisible = state.busy
            findViewById<View>(R.id.exportActions).isVisible = video != null && !state.busy
            cancel.isVisible = state.busy && video != null
            status.text = when {
                state.splitUs != null -> getString(R.string.video_parts_saved,
                    NumberFormat.getNumberInstance().format(state.splitUs / 1_000_000.0))
                state.message != null -> getString(state.message)
                else -> null
            }
            status.isVisible = status.text.isNotEmpty()
        }
        model.load(resolver, requireNotNull(intent.data))
    }
}

internal class VideoExportModel : ViewModel() {
    data class State(val busy: Boolean = false, val message: Int? = null, val splitUs: Long? = null)
    val state = MutableLiveData<State>()
    var video: LocalVideo? = null
        private set
    @Volatile private var cancelled = false

    fun load(resolver: ContentResolver, uri: Uri) {
        if (state.value != null) return
        runTask {
            video = withContext(Dispatchers.IO) { LocalVideo.read(resolver, uri) }
            State()
        }
    }

    fun cancel() { cancelled = true }

    fun export(resolver: ContentResolver, splitUs: Long?) {
        val selected = video ?: return
        if (state.value?.busy == true) return
        cancelled = false
        runTask {
            val result = withContext(Dispatchers.IO) {
                selected.export(resolver, splitUs) {
                    ensureActive()
                    if (cancelled) throw CancellationException()
                }
            }
            when (result) {
                Result.Located -> State(message = R.string.video_location_saved)
                Result.NoLocation -> State(message = R.string.video_no_fix)
                Result.NoKeyframe -> State(message = R.string.video_no_keyframe)
                is Result.Split -> State(splitUs = result.boundaryUs)
            }
        }
    }

    private fun runTask(task: suspend () -> State) {
        state.value = State(busy = true)
        viewModelScope.launch {
            val failure = State(message = R.string.video_export_failed)
            state.value = try {
                task()
            } catch (e: CancellationException) {
                ensureActive()
                State(message = R.string.video_cancelled)
            } catch (_: IOException) {
                failure
            } catch (_: RemoteException) {
                failure
            } catch (_: OperationApplicationException) {
                failure
            } catch (_: RuntimeException) {
                // Extractors, codecs and document providers signal malformed or unavailable media here.
                failure
            }
        }
    }
}
