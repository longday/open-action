package io.longday.openaction.export

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * One file on the camera. [path] starts at DCIM on both connections; [location] is where the
 * source reads it. A clip without [handle] must stay on the camera. [previewOf] is the location of
 * the original that this low-resolution copy belongs to.
 */
internal class Clip(val path: String, val bytes: Long, val location: String, val handle: Long = 0, val previewOf: String? = null) {
    /** On the phone. Galleries do not know the camera's extension for previews, which are MP4 too. */
    val name = path.substringAfterLast('/').let { if (previewOf == null) it else "${it.substringBeforeLast('.')}_preview.mp4" }
    val video get() = name.endsWith(".mp4", ignoreCase = true)

    /** Names carry the recording time, but owners can change the text before it. */
    private val recorded get() = TIME.find(name)?.value.orEmpty()

    /** When the camera started recording, in its own time zone. */
    val time: LocalDateTime? get() = try {
        LocalDateTime.parse(recorded, FORMAT)
    } catch (_: DateTimeParseException) {
        null
    }

    companion object {
        private val FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss", Locale.ROOT)
        private val TIME = Regex("""\d{14}""")
        /** A preview goes before its original: deleting the original from the camera can take the preview along. */
        val oldestFirst = compareBy<Clip>({ it.recorded }, { it.path.substringBeforeLast('.') }, { it.previewOf == null }, { it.path })
    }
}

/** Space the app may use before the phone is as full as the owner allows. */
internal class StorageLimit(total: Long, percent: Int) {
    init {
        require(percent in 1..99)
    }

    private val reserve = total - total / 100 * percent

    fun room(usable: Long) = usable - reserve
}

/**
 * What fits. [clips] are oldest first. [exported] ones are already saved, with the time if it is known. [partial] holds bytes already on the phone by location.
 * [reserve] is the space to process one clip. Each original is removed before the next one starts, so
 * only the largest reserve counts.
 */
internal class ExportPlan(
    val clips: List<Clip>, private val partial: Map<String, Long>, val room: Long, private val reserve: (Clip) -> Long,
    val exported: Map<String, Long?> = emptyMap(),
) {
    val fresh = clips.filter { it.location !in exported }

    /** Locations the owner has chosen so far. Null until the choice is shown. */
    var picked: Set<String>? = null

    fun needed(selected: Collection<Clip>): Long = selected.sumOf(::remaining) + temporary(selected)

    /** Processing takes this much besides the copies and then frees it. */
    fun temporary(selected: Collection<Clip>): Long = selected.maxOfOrNull(reserve) ?: 0

    /** The longest run of the oldest new clips. Skipping a large one would postpone it forever. */
    fun proposal(): List<Clip> {
        var bytes = 0L
        var largest = 0L
        return fresh.takeWhile {
            bytes += remaining(it)
            largest = maxOf(largest, reserve(it))
            bytes + largest <= room
        }
    }

    private fun remaining(clip: Clip) = maxOf(clip.bytes - (partial[clip.location] ?: 0), 0)
}
