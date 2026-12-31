package io.longday.openaction.export

import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import androidx.core.net.toUri
import io.longday.openaction.R
import io.longday.openaction.net.GpsFix
import io.longday.openaction.net.SizedDelivery
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** What to do with new recordings. It names no camera and no connection: the owner picks them at every start. */
internal data class Scenario(
    val id: String,
    /** Empty until the owner names it. */
    val name: String,
    val limitPercent: Int = 90,
    /** Null means Open Action in the phone's Movies and Pictures. */
    val folder: String? = null,
    val gps: Boolean = false,
    /** Largest part of a video, or null to keep videos whole. */
    val partBytes: Long? = null,
    val delete: Boolean = false,
    /** Largest distance between two fixes to estimate a place between them, or null not to estimate. */
    val gapMeters: Int? = null,
    val files: Files = Files.ORIGINALS,
    /** Whether an original that is deleted from the camera takes its preview along. */
    val deletePreviews: Boolean = true,
) {
    enum class Files { ORIGINALS, PREVIEWS, BOTH }

    /** Deleting is only for originals that were copied. */
    val deletes get() = delete && files != Files.PREVIEWS

    /** Whether the camera has to be asked for previews: to copy them or to keep them there. */
    val needsPreviews get() = files != Files.ORIGINALS || deletes && !deletePreviews

    fun copies(clip: Clip) = when (files) {
        Files.ORIGINALS -> clip.previewOf == null
        Files.PREVIEWS -> clip.previewOf != null
        Files.BOTH -> true
    }
    private fun cuts(clip: Clip) = clip.video && partBytes != null && SizedDelivery.splits(clip.bytes, partBytes)

    /** Whether the phone original is only a source for the result. Otherwise it is the result. */
    fun processes(clip: Clip) = folder != null || clip.video && gps || cuts(clip)

    /** Space for the results of [clip] and one cut part, besides its original. */
    fun reserve(clip: Clip): Long =
        if (!processes(clip)) 0 else clip.bytes + if (cuts(clip)) partBytes ?: 0 else 0

    companion object {
        const val DEFAULT_GAP = 1000
        const val MAX_GAP = 100_000
        const val DEFAULT_PART = 4_000_000_000L
        const val GB = 1_000_000_000L
        const val MIN_PART = GB / 10
    }
}

/** Scenarios and the state that must survive the app being stopped. Every write reaches storage before it returns. */
internal class ExportStore(context: Context) {
    private val connections = setOf(context.getString(R.string.export_wifi), context.getString(R.string.export_usb))
    private val prefs = context.getSharedPreferences("export", Context.MODE_PRIVATE)

    var scenarios: List<Scenario>
        get() {
            val saved = JSONArray(prefs.getString("scenarios", "[]"))
            return List(saved.length()) { index ->
                saved.getJSONObject(index).run {
                    // Earlier one switch turned on the folder, GPS and cutting together.
                    val process = optBoolean("process", true)
                    // Then a scenario was for one connection and got its name by default.
                    val name = getString("name").takeUnless { has("usb") && it in connections }.orEmpty()
                    Scenario(getString("id"), name, getInt("limit"),
                        optString("folder").ifEmpty { null }.takeIf { process }, optBoolean("gps", process),
                        optLong("part").takeIf { it > 0 && process }, getBoolean("delete"),
                        optInt("gap").takeIf { it > 0 },
                        optString("files").ifEmpty { null }?.let(Scenario.Files::valueOf) ?: Scenario.Files.ORIGINALS,
                        optBoolean("deletePreviews", true))
                }
            }
        }
        private set(value) = prefs.edit(commit = true) {
            putString("scenarios", JSONArray(value.map {
                JSONObject().put("id", it.id).put("name", it.name).put("limit", it.limitPercent)
                    .put("folder", it.folder.orEmpty()).put("gps", it.gps).put("part", it.partBytes ?: 0).put("delete", it.delete)
                    .put("gap", it.gapMeters ?: 0).put("files", it.files.name).put("deletePreviews", it.deletePreviews)
            }).toString())
        }

    fun scenario(id: String?) = scenarios.firstOrNull { it.id == id }

    fun save(scenario: Scenario) {
        val saved = scenarios
        scenarios = if (saved.any { it.id == scenario.id }) saved.map { if (it.id == scenario.id) scenario else it } else saved + scenario
    }

    /** Originals that still wait for this scenario stay in the inbox. */
    fun remove(id: String) {
        scenarios = scenarios.filter { it.id != id }
        for ((uri, scenario) in queued()) if (scenario == id) processed(uri)
    }

    val history = ExportHistory(File(context.noBackupFilesDir, "export-history"))

    val records = ExportRecords({ prefs.getStringSet(it, null).orEmpty() }) { key, value ->
        prefs.edit(commit = true) { putStringSet(key, value) }
    }

    private fun key(clip: Clip) = "${clip.path}|${clip.bytes}"
    private fun partialKey(clip: Clip) = "partial|${key(clip)}"
    fun partial(clip: Clip): Uri? = prefs.getString(partialKey(clip), null)?.toUri()
    fun begin(clip: Clip, uri: Uri) = prefs.edit(commit = true) { putString(partialKey(clip), uri.toString()) }

    /** The file is on the phone. [scenario] is set when it has to be processed, [original] when it is a preview to process with that clip. */
    fun finish(clip: Clip, uri: Uri, digest: String, scenario: String?, original: Clip? = null) {
        // Queued first: a repeated copy is better than an original nobody processes.
        if (scenario != null) prefs.edit(commit = true) {
            putString(QUEUE + uri, scenario)
            if (clip.previewOf != null) putString(PAIR + uri, original?.let(::key).orEmpty())
            else for ((preview, of) in pairs()) if (of == key(clip)) putString(preview, uri.toString())
        }
        records.add(clip, digest)
        prefs.edit(commit = true) { remove(partialKey(clip)) }
    }

    /** Everything that waits for processing with the scenario of each, oldest first. */
    fun queued(): List<Pair<Uri, String>> = prefs.all.filterKeys { it.startsWith(QUEUE) }
        .map { (key, id) -> key.removePrefix(QUEUE).toUri() to id as String }.sortedBy { PhoneFile.id(it.first) }

    /** [queued] without the previews that are processed with an original in it. */
    fun queue(): List<Pair<Uri, String>> {
        val queued = queued()
        val originals = queued.mapTo(HashSet()) { it.first.toString() }
        val pairs = pairs()
        return queued.filter { pairs[PAIR + it.first] !in originals }
    }

    /** For each waiting preview: its original's address on the phone, or path and size while that is on the camera, or nothing. */
    private fun pairs() = prefs.all.filterKeys { it.startsWith(PAIR) }.mapValues { it.value as String }

    fun isPreview(uri: Uri) = prefs.contains(PAIR + uri)

    /** The preview of this original that waits for processing with it. */
    fun preview(original: Uri): Uri? =
        pairs().entries.firstOrNull { it.value == original.toString() }?.key?.removePrefix(PAIR)?.toUri()

    /** Whether the original of this preview was still on the camera when the preview was copied, and has not come. */
    fun expectsOriginal(preview: Uri) = prefs.getString(PAIR + preview, null).orEmpty().startsWith("DCIM")

    fun processed(uri: Uri) = prefs.edit(commit = true) {
        remove(QUEUE + uri)
        remove(FIX + uri)
        remove(PAIR + uri)
        // 0.3.7 kept one place for all files, even after they were gone.
        remove("last_fix")
    }

    /** [uri] waits for a later recording. The known place before it is kept only as long as it waits. */
    fun wait(uri: Uri, before: GpsFix) = prefs.edit(commit = true) { putString(FIX + uri, before.run { "$lat $lon $atMs" }) }

    /** Known places before the waiting originals. */
    fun fixes(): List<GpsFix> = prefs.all.filterKeys { it.startsWith(FIX) }.values.map { saved ->
        (saved as String).split(' ').let { GpsFix(it[0].toDouble(), it[1].toDouble(), it[2].toLong()) }
    }

    /** Android stops the app when a drive it reads is unplugged. */
    var transferring: Boolean
        get() = prefs.getBoolean("transferring", false)
        set(value) = prefs.edit(commit = true) { putBoolean("transferring", value) }

    /** Processing was running and goes on by itself when the app returns. */
    var processing: Boolean
        get() = prefs.getBoolean("processing", false)
        set(value) = prefs.edit(commit = true) { putBoolean("processing", value) }

    /** Output that must be deleted if the app stops before it is finished. */
    var unfinished: Set<String>
        get() = prefs.getStringSet("unfinished", null).orEmpty()
        set(value) = prefs.edit(commit = true) { putStringSet("unfinished", value) }

    private companion object {
        const val QUEUE = "queue|"
        const val FIX = "fix|"
        const val PAIR = "pair|"
    }
}
