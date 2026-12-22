package io.longday.openaction.net

/** Evidence recorded only after a whole video was successfully published. */
internal data class PublishedVideo(val id: Long, val name: String?, val bytes: Long)

internal class SavedDownload(
    private val name: String,
    folder: String,
    private val video: Boolean,
    private val manifestBytes: Long,
    private val published: PublishedVideo?,
) {
    // MediaStore may return either spelling of a relative path. Never move existing media.
    private val legacy = "${folder.substringBeforeLast('/')}/Osmosis"
    val folders = listOf(folder, "$folder/", legacy, "$legacy/")

    /** Probe the actual file only after checking the cursor metadata. A stale row can still
     * report a plausible MediaStore SIZE even though its bytes are gone or inaccessible. */
    fun matches(id: Long, displayName: String?, path: String?, pending: Boolean, readableBytes: () -> Long?): Boolean {
        if (pending || displayName == null || path !in folders) return false
        val known = published?.takeIf { it.id == id }
        if (known?.name != null) {
            if (displayName != known.name) return false
        } else if (displayName != name && (!video || !numberedSibling(displayName))) return false

        val bytes = readableBytes() ?: return false
        if (bytes <= 0) return false
        // Manifest lengths are approximate. Require equality only when inferring a collision
        // without a publication record; for our own URI use the verified transfer length.
        return if (known != null) bytes == known.bytes else displayName == name || bytes == manifestBytes
    }

    private fun numberedSibling(candidate: String): Boolean {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || !candidate.startsWith(name.substring(0, dot) + " (") ||
            !candidate.endsWith(")" + name.substring(dot))) return false
        val start = dot + 2
        val end = candidate.length - (name.length - dot) - 1
        return start < end && candidate[start] in '1'..'9' && (start until end).all { candidate[it] in '0'..'9' }
    }
}
