package io.longday.openaction.export

import io.longday.openaction.export.ExportState.Failure
import io.longday.openaction.export.FileProgress.Place
import io.longday.openaction.export.FileProgress.Stage
import java.io.File
import java.io.FileOutputStream
import org.json.JSONArray
import org.json.JSONObject

/** One run as the history keeps it. */
internal class HistoryRun(
    val id: Long,
    val startedMs: Long,
    /** Null while the run goes on, and forever when Android stopped the app. */
    val endedMs: Long?,
    val scenario: String,
    val usb: Boolean?,
    val failure: Failure?,
    val stopped: Boolean,
    val copiedBytes: Long,
    val copyMs: Long,
    val files: List<FileProgress>,
)

/** Every run that moved or processed files, one file per run in [folder]. */
internal class ExportHistory(private val folder: File) {
    /** Writes the run again as it goes on, so it is known even if the app is stopped. */
    fun save(state: ExportState, endedMs: Long?) {
        // Files that only waited are no work of this run.
        if (state.count == 0 && state.files.all { it.stage == Stage.MOVED || it.stage == Stage.POSTPONED }) return
        folder.mkdirs()
        val saved = File(folder, "${state.id}.json")
        val fresh = File(folder, "${state.id}.tmp")
        FileOutputStream(fresh).use {
            it.write(json(state, endedMs).toString().toByteArray())
            it.fd.sync()
        }
        check(fresh.renameTo(saved))
    }

    /** Newest first. */
    fun runs(): List<HistoryRun> = folder.listFiles { file -> file.extension == "json" }.orEmpty()
        .map { run(JSONObject(it.readText())) }.sortedByDescending { it.id }

    fun run(id: Long): HistoryRun = run(JSONObject(File(folder, "$id.json").readText()))

    /** When each clip was last copied, by [key]. */
    fun exported(): Map<String, Long> = buildMap {
        for (run in runs().asReversed()) for (file in run.files) {
            if (file.path != null && file.copyMs != null) put(key(file.path, file.bytes), run.startedMs)
        }
    }

    private fun json(state: ExportState, endedMs: Long?) = JSONObject()
        .put("id", state.id).put("started", state.startedMs).put("ended", endedMs)
        .put("scenario", state.scenario).put("usb", state.usb).put("failure", state.failure?.name).put("stopped", state.stopped)
        .put("copied", state.copiedBytes).put("copyMs", state.copyMs)
        .put("files", JSONArray(state.files.map {
            JSONObject().put("name", it.name).put("path", it.path).put("bytes", it.bytes).put("stage", it.stage.name)
                .put("copied", it.copied).put("copyMs", it.copyMs).put("processMs", it.processMs)
                .put("parts", it.parts).put("place", it.place?.name).put("preview", it.preview)
        }))

    private fun run(saved: JSONObject) = saved.run {
        val files = getJSONArray("files")
        HistoryRun(getLong("id"), getLong("started"), long("ended"), getString("scenario"),
            if (has("usb")) getBoolean("usb") else null, text("failure")?.let(Failure::valueOf), getBoolean("stopped"),
            getLong("copied"), getLong("copyMs"),
            List(files.length()) { index ->
                files.getJSONObject(index).run {
                    FileProgress("", getString("name"), getLong("bytes"), Stage.valueOf(getString("stage")), path = text("path"),
                        copied = getLong("copied"), copyMs = long("copyMs"), processMs = getLong("processMs"),
                        parts = getInt("parts"), place = text("place")?.let(Place::valueOf), preview = optBoolean("preview"))
                }
            })
    }

    private fun JSONObject.long(name: String) = if (has(name)) getLong(name) else null
    private fun JSONObject.text(name: String) = if (has(name)) getString(name) else null

    companion object {
        fun key(path: String, bytes: Long) = "$path|$bytes"
    }
}
