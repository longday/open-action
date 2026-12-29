package io.longday.openaction.nas

import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** [remote] is the camera's own path: the backup mirrors the media folder under its own prefix. */
internal class Incoming(val path: Path, val remote: String, val bytes: Long, val complete: Boolean) {
    val name get() = remote.substringAfterLast('/')

    /** Previews can be made again from the original. */
    val original get() = name.substringAfterLast('.').uppercase() !in PREVIEWS

    private companion object {
        val PREVIEWS = setOf("LRF", "THM", "SCR")
    }
}

/** Action 6 writes NAME.MP4.<hash>.partial and renames it to NAME.MP4 when the copy is whole. */
internal class IncomingFiles(private val root: Path) {
    private var sizes = emptyMap<Path, Long>()

    /** A final name counts as complete once its size held still between two scans. */
    fun scan(): List<Incoming> {
        val found = ArrayList<Incoming>()
        val seen = HashMap<Path, Long>()
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                // A camera rename may race directory enumeration.
                if (exc is NoSuchFileException && file != root) return FileVisitResult.CONTINUE
                throw exc
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                // Links are never followed: a network peer can write here.
                if (!attrs.isRegularFile) return FileVisitResult.CONTINUE
                val match = NAME.matchEntire(file.fileName.toString()) ?: return FileVisitResult.CONTINUE
                val partial = match.groupValues[2].isNotEmpty()
                val size = attrs.size()
                seen[file] = size
                val remote = "DCIM/${file.parent.fileName}/${match.groupValues[1]}"
                found += Incoming(file, remote, size, !partial && size > 0 && sizes[file] == size)
                return FileVisitResult.CONTINUE
            }
        })
        sizes = seen
        return found
    }

    private companion object {
        val NAME = Regex("""([A-Za-z0-9_-]+\.[A-Za-z0-9]{2,4})((?:\.[0-9a-f]+)?\.partial)?""")
    }
}

/** Reception must leave this much of the phone free, whatever else fills it. */
internal class StorageLimit(total: Long, percent: Int) {
    init {
        require(percent in 1..99)
    }

    private val reserve = total - total / 100 * percent

    fun allows(usable: Long, needed: Long) = usable - reserve >= needed

    companion object {
        /**
         * Bytes still to come, plus copies of the largest file: one while it is published, and with
         * processing also its cut part and the results. [files] are received and expected lengths.
         */
        fun needed(files: List<Pair<Long, Long>>, processing: Boolean): Long =
            files.sumOf { (received, expected) -> maxOf(expected - received, 0) } +
                (files.maxOfOrNull { maxOf(it.first, it.second) } ?: 0) * if (processing) 3 else 1
    }
}
