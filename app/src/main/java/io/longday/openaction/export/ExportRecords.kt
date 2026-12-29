package io.longday.openaction.export

import java.io.IOException
import java.security.MessageDigest

/** Start, middle and end identify a clip. Reading it back whole would repeat the transfer. */
internal object Samples {
    private const val SIZE = 64 * 1024

    fun digest(bytes: Long, read: (Long, Int) -> ByteArray): String {
        val sha = MessageDigest.getInstance("SHA-256")
        for (offset in listOf(0, (bytes - SIZE) / 2, bytes - SIZE)) {
            val start = maxOf(offset, 0)
            sha.update(read(start, minOf(SIZE.toLong(), bytes - start).toInt()))
        }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }
}

/**
 * Originals that were completely saved on the phone at some time. The card and internal memory can
 * hold different clips under one path, so a record counts only for the same content.
 */
internal class ExportRecords(private val load: (String) -> Set<String>, private val save: (String, Set<String>) -> Unit) {
    private fun key(clip: Clip) = "exported|${clip.path}|${clip.bytes}"

    fun contains(clip: Clip, read: (Long, Int) -> ByteArray): Boolean {
        val known = load(key(clip))
        if (known.isEmpty()) return false
        return try {
            Samples.digest(clip.bytes, read) in known
        } catch (e: SourceLost) {
            throw e
        } catch (_: IOException) {
            false
        }
    }

    fun add(clip: Clip, digest: String) = save(key(clip), load(key(clip)) + digest)
}
