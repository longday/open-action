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
internal class NasBatch(selection: List<NasOriginal>) {
    private val pending = selection.associateByTo(linkedMapOf()) { it.file.name.lowercase() }
    init {
        require(selection.isNotEmpty() && pending.size == selection.size) { "Ambiguous NAS selection" }
    }

    val remaining: Collection<NasOriginal> get() = pending.values
    val complete get() = pending.isEmpty()

    // The largest staged video and its pending MediaStore copy coexist during publication.
    fun fits(available: Long): Boolean {
        var free = available
        var largest = 0L
        for (item in remaining) {
            if (item.bytes > free) return false
            free -= item.bytes
            largest = maxOf(largest, item.bytes)
        }
        return free >= largest
    }

    private val writes = mutableMapOf<String, Long>()
    private var lastActivity: Long? = null

    fun stalled(nowMs: Long): Boolean = lastActivity?.let { nowMs - it >= 120_000L } ?: false

    fun collect(inbox: Path, nowMs: Long, publish: (NasOriginal, InputStream) -> Unit) {
        if (complete) return
        if (lastActivity == null) lastActivity = nowMs
        val ready = mutableMapOf<String, Path>()
        Files.walkFileTree(inbox, object : SimpleFileVisitor<Path>() {
            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                // A camera rename may race directory enumeration.
                if (exc is NoSuchFileException && file != inbox) return FileVisitResult.CONTINUE
                throw exc
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (!attrs.isRegularFile) return FileVisitResult.CONTINUE
                val name = file.fileName.toString().lowercase()
                if (name.endsWith(".partial")) {
                    // Partial files are preallocated. Only writes to this selection extend the lease.
                    val base = name.removeSuffix(".partial")
                    val key = if (base.endsWith(".lrf")) base.removeSuffix(".lrf") + ".mp4" else base
                    val modified = attrs.lastModifiedTime().toMillis()
                    if (key in pending && writes.put(name, modified) != modified) lastActivity = nowMs
                } else {
                    val original = pending[name] ?: return FileVisitResult.CONTINUE
                    if (ready.put(name, file) != null) throw IOException("Duplicate incoming recording")
                    if (attrs.size() != original.bytes) throw IOException("Incomplete incoming recording")
                }
                return FileVisitResult.CONTINUE
            }
        })
        for ((name, path) in ready) {
            val original = pending.getValue(name)
            Files.newInputStream(path, NOFOLLOW_LINKS).use { publish(original, it) }
            pending.remove(name)
            lastActivity = null
            Files.deleteIfExists(path)
        }
    }
}
