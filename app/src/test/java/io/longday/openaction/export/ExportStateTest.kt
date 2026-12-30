package io.longday.openaction.export

import io.longday.openaction.export.FileProgress.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExportStateTest {
    private fun file(stage: Stage, processes: Boolean = true, processed: Long = 0) =
        FileProgress(stage.name, stage.name, 100, stage, processes = processes, processed = processed)

    @Test fun workCountsWhatIsProcessedAndWhatIsStillOnTheCamera() {
        val work = ExportState(files = listOf(
            file(Stage.DONE), file(Stage.UNPROCESSED), file(Stage.PROCESSING, processed = 40), file(Stage.POSTPONED),
            file(Stage.WAITING), file(Stage.DAMAGED), file(Stage.LEFT), file(Stage.DONE, processes = false),
        )).work()!!
        assertEquals(listOf(2L, 5L, 240L, 500L), listOf(work.doneFiles.toLong(), work.files.toLong(), work.doneBytes, work.bytes))
    }

    @Test fun plainCopiesHaveNoWork() {
        assertNull(ExportState(files = listOf(file(Stage.MOVING, processes = false))).work())
    }
}
