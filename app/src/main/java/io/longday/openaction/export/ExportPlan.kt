package io.longday.openaction.export

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * One original on the camera. [path] starts at DCIM on both connections; [location] is where the
 * source reads it. A clip without [handle] must stay on the camera.
 */
internal class Clip(val path: String, val bytes: Long, val location: String, val handle: Long = 0) {
    val name get() = path.substringAfterLast('/')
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
        val oldestFirst = compareBy<Clip>({ it.recorded }, { it.path })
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
 * What fits. [clips] are new and oldest first, [partial] holds bytes already on the phone by location and
 * [partBytes] is null when originals are not processed.
 */
internal class ExportPlan(
    val clips: List<Clip>, private val partial: Map<String, Long>, val room: Long, private val partBytes: Long?,
) {
    fun needed(selected: Collection<Clip>): Long =
        selected.sumOf(::remaining) + processing(selected.maxOfOrNull { it.bytes } ?: 0, partBytes)

    /** The longest run of the oldest clips. Skipping a large one would postpone it forever. */
    fun proposal(): List<Clip> {
        var bytes = 0L
        var largest = 0L
        return clips.takeWhile {
            bytes += remaining(it)
            largest = maxOf(largest, it.bytes)
            bytes + processing(largest, partBytes) <= room
        }
    }

    private fun remaining(clip: Clip) = maxOf(clip.bytes - (partial[clip.location] ?: 0), 0)

    companion object {
        /** Results of the largest original plus one cut part. Each original is removed before the next one starts. */
        fun processing(largest: Long, partBytes: Long?): Long =
            if (partBytes == null) 0 else largest + if (largest > partBytes) partBytes else 0
    }
}
