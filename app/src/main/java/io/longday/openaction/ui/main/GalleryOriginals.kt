package io.longday.openaction.ui.main

import io.longday.openaction.core.CameraFile
import io.longday.openaction.net.MediaDownloader.Result as DownloadResult

/** Main-thread state for one camera gallery, independent of its selection and grid adapter. */
internal class GalleryOriginals {
    private data class Member(val storage: Int, val path: String, val index: Long, val segment: Int)
    private fun CameraFile.member() = Member(storage, path, fileIndex, segSubIndex)
    private val saved = HashSet<Member>()

    operator fun contains(file: CameraFile) = saved.isNotEmpty() && file.member() in saved

    // After retirement, use all published results, not just keys still selected for dequeueing.
    fun record(run: DownloadRecovery.Run) {
        for ((key, result) in run.completed) {
            if (result == DownloadResult.Original) saved.add(run.jobs.getValue(key).file.member())
        }
    }

    fun clear() = saved.clear()
}
