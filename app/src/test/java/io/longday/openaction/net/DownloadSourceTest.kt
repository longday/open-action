package io.longday.openaction.net

import io.longday.openaction.core.CameraFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class DownloadSourceTest {
    @Test fun identicalDisplayPathsCannotResumeAnotherCameraStorageRecordingOrSegment() {
        val file = CameraFile("DCIM/clip.MP4", "", sizeBytes = 4096, fileIndex = 45, mtimeEpoch = 8)
        val expected = file.downloadSource("one")
        assertNotEquals(expected, file.downloadSource("two"))
        for (other in listOf(file.copy(storage = 1), file.copy(fileIndex = 46), file.copy(segSubIndex = 1),
            file.copy(mtimeEpoch = 9), file.copy(sizeBytes = 8192), file.copy(path = "other/clip.MP4"))) {
            assertNotEquals(expected, other.downloadSource("one"))
        }
        assertEquals(expected, file.copy(starred = true, thumbPath = "new").downloadSource("one"))
        assertNotEquals(file.path, expected)
    }

    @Test fun crashBetweenPublicationAndAcknowledgementNeverReopensAPublishedFileForWriting() {
        assertEquals(ResumeRow.PENDING, resumeRow(true, -1, null))
        assertEquals(ResumeRow.PUBLISHED, resumeRow(false, 900, 900))
        assertEquals(ResumeRow.CHANGED, resumeRow(false, 900, 899))
        assertEquals(ResumeRow.UNVERIFIED, resumeRow(false, 900, -1))
        assertEquals(ResumeRow.UNVERIFIED, resumeRow(false, 900, null))
        assertEquals(ResumeRow.CHANGED, resumeRow(false, -1, 900))
        assertEquals(ResumeRow.MISSING, resumeRow(null, 900, null))
    }
}
