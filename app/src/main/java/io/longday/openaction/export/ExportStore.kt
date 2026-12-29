package io.longday.openaction.export

import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import androidx.core.net.toUri
import org.json.JSONArray
import org.json.JSONObject

/** What to do with new recordings. It names no camera: the owner picks one at every start. */
internal data class Scenario(
    val id: String,
    val name: String,
    val usb: Boolean = false,
    val limitPercent: Int = 90,
    val process: Boolean = false,
    val partBytes: Long = 4 * GB,
    val folder: String? = null,
    val delete: Boolean = false,
) {
    val part get() = partBytes.takeIf { process }

    companion object {
        const val GB = 1_000_000_000L
        const val MIN_PART = GB / 10
    }
}

/** Scenarios and the state that must survive the app being stopped. Every write reaches storage before it returns. */
internal class ExportStore(context: Context) {
    private val prefs = context.getSharedPreferences("export", Context.MODE_PRIVATE)

    var scenarios: List<Scenario>
        get() {
            val saved = JSONArray(prefs.getString("scenarios", "[]"))
            return List(saved.length()) { index ->
                saved.getJSONObject(index).run {
                    Scenario(getString("id"), getString("name"), getBoolean("usb"), getInt("limit"), getBoolean("process"),
                        getLong("part"), optString("folder").ifEmpty { null }, getBoolean("delete"))
                }
            }
        }
        private set(value) = prefs.edit(commit = true) {
            putString("scenarios", JSONArray(value.map {
                JSONObject().put("id", it.id).put("name", it.name).put("usb", it.usb).put("limit", it.limitPercent)
                    .put("process", it.process).put("part", it.partBytes).put("folder", it.folder.orEmpty()).put("delete", it.delete)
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
        for ((uri, scenario) in queue()) if (scenario == id) processed(uri)
    }

    val records = ExportRecords({ prefs.getStringSet(it, null).orEmpty() }) { key, value ->
        prefs.edit(commit = true) { putStringSet(key, value) }
    }

    private fun partialKey(clip: Clip) = "partial|${clip.path}|${clip.bytes}"
    fun partial(clip: Clip): Uri? = prefs.getString(partialKey(clip), null)?.toUri()
    fun begin(clip: Clip, uri: Uri) = prefs.edit(commit = true) { putString(partialKey(clip), uri.toString()) }

    /** The file is on the phone. [scenario] is set when it has to be processed. */
    fun finish(clip: Clip, uri: Uri, digest: String, scenario: String?) {
        // Queued first: a repeated copy is better than an original nobody processes.
        if (scenario != null) prefs.edit(commit = true) { putString(QUEUE + uri, scenario) }
        records.add(clip, digest)
        prefs.edit(commit = true) { remove(partialKey(clip)) }
    }

    /** Originals to process with the scenario of each, oldest first. */
    fun queue(): List<Pair<Uri, String>> = prefs.all.filterKeys { it.startsWith(QUEUE) }
        .map { (key, id) -> key.removePrefix(QUEUE).toUri() to id as String }.sortedBy { PhoneFile.id(it.first) }

    fun processed(uri: Uri) = prefs.edit(commit = true) { remove(QUEUE + uri) }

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
    }
}
