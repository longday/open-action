package io.longday.openaction.nas

import io.longday.openaction.camera.PathAddressing
import io.longday.openaction.core.CameraFile
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Both lengths come from the selected camera objects, not the approximate album sizes. */
internal class NasJob(val original: NasOriginal, val proxyBytes: Long) {
    val folder = "OpenAction/Action6/" + original.file.path.substringBeforeLast('/').substringAfterLast('/')
    init {
        require(proxyBytes > 0)
        val path = original.file.path
        // Only the paired Action 6 MP4/LRF layout has been observed. Restrict both the
        // filesystem paths and JSON strings to this grammar before either is sent.
        require(ORIGINAL.matches(path))
        require(original.file.proxyPath == path.removeSuffix(".MP4") + ".LRF")
    }

    fun encode(): ByteArray = buildString {
        append("""{"files":[""")
        entry(original.file.path, original.bytes)
        append(',')
        entry(requireNotNull(original.file.proxyPath), proxyBytes)
        append("""],"extraData":{"productType":"223"}}""")
    }.toByteArray()

    private fun StringBuilder.entry(path: String, bytes: Long) {
        val name = path.substringAfterLast('/')
        val folder = path.substringBeforeLast('/').replace("/", "\\/")
        val kib = 1 + (bytes - 1) / 1024
        append("""{"type":2,"size":$kib,"status":0,"srcFs":"$folder","srcRemote":"$name",""")
        // The share is the profile's disk. Captured dstFs paths are three directories
        // inside that share, with the same hierarchy on the receiving filesystem.
        val destination = this@NasJob.folder.replace("/", "\\/")
        append(""""dstRemote":"$name","dstFs":"smb:\/$destination"}""")
    }

    companion object {
        /** Files offers delivery only for the layout observed on Action 6. */
        fun supports(file: CameraFile) = !file.isIndexed && ORIGINAL.matches(file.path)

        suspend fun measure(file: CameraFile, head: suspend (String) -> Long): NasJob {
            if (!supports(file)) throw IOException("Unsupported NAS recording")
            val proxy = file.path.removeSuffix(".MP4") + ".LRF"
            if (file.proxyPath != null && file.proxyPath != proxy) throw IOException("Unexpected NAS proxy")
            suspend fun length(path: String): Long {
                currentCoroutineContext().ensureActive()
                val bytes = head(PathAddressing.byPath(file.storage, path))
                if (bytes <= 0) throw IOException("Missing NAS object length")
                return bytes
            }
            val bytes = length(file.path)
            val proxyBytes = length(proxy)
            // Unlisted sidecars are eligible only after a successful HEAD on this mount.
            val measured = if (file.proxyPath == null) file.copy(proxyPath = proxy) else file
            return NasJob(NasOriginal(measured, bytes), proxyBytes)
        }
        private val ORIGINAL = Regex("""DCIM/DJI_[0-9]{3}/DJI_[A-Za-z0-9_]+[.]MP4""")
    }
}
