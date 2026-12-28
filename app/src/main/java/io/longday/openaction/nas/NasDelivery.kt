package io.longday.openaction.nas

import io.longday.openaction.core.CameraFile
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One confirmed selection. Only an explicit start in Files may retry an interrupted attempt. */
internal class NasDelivery(val camera: String, val file: CameraFile) {
    enum class Stage { SELECTED, MEASURING, CONNECTING, RECEIVING, INTERRUPTED, SAVED }

    var stage = Stage.SELECTED
        private set
    private var previous: NasJob? = null
    var onReceiving: (() -> Unit)? = null

    suspend fun start(head: suspend (String) -> Long, begin: (NasBatch) -> Unit) {
        check(stage == Stage.SELECTED || stage == Stage.INTERRUPTED)
        stage = Stage.MEASURING
        try {
            val job = NasJob.measure(file, head)
            currentCoroutineContext().ensureActive()
            previous?.let {
                if (it.original.bytes != job.original.bytes || it.proxyBytes != job.proxyBytes) {
                    throw IOException("Selected recording changed")
                }
            }
            previous = job
            begin(NasBatch(listOf(job)))
            stage = Stage.CONNECTING
        } finally {
            if (stage == Stage.MEASURING) stage = Stage.INTERRUPTED
        }
    }

    fun receiving() {
        check(stage == Stage.CONNECTING)
        stage = Stage.RECEIVING
        onReceiving?.invoke()
    }

    fun finished(published: Boolean) {
        // A cleanup error must not offer a second copy of a published recording.
        stage = if (published) Stage.SAVED else Stage.INTERRUPTED
    }
}
