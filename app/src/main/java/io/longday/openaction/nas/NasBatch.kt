package io.longday.openaction.nas

import io.longday.openaction.core.CameraFile
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.FileVisitResult
import java.nio.file.NoSuchFileException
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** The manifest is approximate: capture the original's HTTP HEAD length before leaving camera Wi-Fi. */
internal class NasOriginal(val file: CameraFile, val bytes: Long) {
    init {
        require(file.isVideo && file.ext == "MP4" && bytes > 0)
    }
}

/** One owner, retained across retries. An acknowledged camera job is not a receipt. */
internal class NasBatch(selection: List<NasJob>) {
    private val pending = selection.associateByTo(linkedMapOf()) { it.original.file.name.lowercase() }
    init {
        require(selection.isNotEmpty() && pending.size == selection.size) { "Ambiguous NAS selection" }
    }

    val remaining: Collection<NasJob> get() = pending.values
    val complete get() = pending.isEmpty()

    // The largest staged video and its pending MediaStore copy coexist during publication.
    fun fits(available: Long): Boolean {
        var free = available
        var largest = 0L
        for (item in remaining) {
            if (item.proxyBytes > free) return false
            free -= item.proxyBytes
            if (item.original.bytes > free) return false
            free -= item.original.bytes
            largest = maxOf(largest, item.original.bytes)
        }
        return free >= largest
    }

    private val writes = mutableMapOf<String, Long>()
    private var lastActivity: Long? = null

    fun beginAttempt() {
        writes.clear()
        lastActivity = null
    }

    fun stalled(nowMs: Long): Boolean = lastActivity?.let { nowMs - it >= 120_000L } ?: false

    fun collect(inbox: Path, nowMs: Long, publish: (NasOriginal, InputStream) -> Unit) {
        if (complete) return
        if (lastActivity == null) lastActivity = nowMs
        val ready = mutableMapOf<String, Path>()
        val companions = mutableSetOf<String>()
        Files.walkFileTree(inbox, object : SimpleFileVisitor<Path>() {
            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                // A camera rename may race directory enumeration.
                if (exc is NoSuchFileException && file != inbox) return FileVisitResult.CONTINUE
                throw exc
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (!attrs.isRegularFile) return FileVisitResult.CONTINUE
                val name = file.fileName.toString().lowercase()
                val base = name.removeSuffix(".partial")
                val proxy = base.endsWith(".lrf")
                val key = if (proxy) base.removeSuffix(".lrf") + ".mp4" else base
                val job = pending[key] ?: return FileVisitResult.CONTINUE
                if (file.parent != inbox.resolve(job.folder)) throw IOException("Unexpected NAS folder")
                if (name != base) {
                    // Preallocated length does not prove progress.
                    val modified = attrs.lastModifiedTime().toMillis()
                    if (writes.put(name, modified) != modified) lastActivity = nowMs
                } else {
                    val expected = if (proxy) job.proxyBytes else job.original.bytes
                    // Some peers can write a preview under its final name. A short LRF is
                    // not a receipt; only growth extends the idle deadline.
                    if (proxy && attrs.size() < expected) {
                        if (attrs.size() > (writes[name] ?: -1L)) {
                            writes[name] = attrs.size()
                            lastActivity = nowMs
                        }
                        return FileVisitResult.CONTINUE
                    }
                    if (attrs.size() != expected) throw IOException("Incomplete incoming recording")
                    val unique = if (proxy) companions.add(key) else ready.put(key, file) == null
                    if (!unique) throw IOException("Duplicate incoming recording")
                    if (writes.put(name, expected) == null) lastActivity = nowMs
                }
                return FileVisitResult.CONTINUE
            }
        })
        for ((name, path) in ready) {
            if (name !in companions) continue
            val original = pending.getValue(name).original
            Files.newInputStream(path, NOFOLLOW_LINKS).use { publish(original, it) }
            pending.remove(name)
            lastActivity = null
            Files.deleteIfExists(path)
        }
    }
}
