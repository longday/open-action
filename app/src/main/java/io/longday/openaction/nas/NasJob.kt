package io.longday.openaction.nas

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

    private companion object {
        val ORIGINAL = Regex("""DCIM/DJI_[0-9]{3}/DJI_[A-Za-z0-9_]+[.]MP4""")
    }
}
