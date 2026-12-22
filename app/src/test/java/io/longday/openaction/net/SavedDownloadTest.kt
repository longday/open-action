package io.longday.openaction.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedDownloadTest {
    private val folder = "Movies/Open Action"
    private val stem = "DJI_20260329115359_0211_D"
    private val original = "$stem.MP4"
    private val numbered = "$stem (1).MP4"
    private val legacy = SavedDownload(original, folder, true, 100L, null)

    @Test fun upgradeRecognizesOldDownloadsWithoutAcceptingOtherCollections() {
        for (collection in listOf("Movies", "Pictures", "Download")) {
            val saved = SavedDownload(original, "$collection/Open Action", collection == "Movies", 100L, null)
            for (folder in listOf("Open Action", "Osmosis")) {
                assertTrue(saved.matches(1, original, "$collection/$folder/", false) { 100L })
                assertTrue(saved.matches(1, original, "$collection/$folder", false) { 100L })
                assertFalse(saved.matches(1, original, "$collection/$folder/Other/", false) { 100L })
                assertFalse(saved.matches(1, original, "$collection/$folder/", true) { 100L })
            }
        }
    }

    @Test fun unreadableOriginalDoesNotHideAnAccessibleNumberedCopy() {
        assertFalse(legacy.matches(1, original, folder, false) { null })
        assertTrue(legacy.matches(2, numbered, "$folder/", false) { 100L })
        assertTrue(legacy.matches(3, "$stem (12).MP4", folder, false) { 100L })
    }

    @Test fun onlyInferredCollisionRequiresPositiveMatchingManifestLength() {
        assertTrue(legacy.matches(1, original, folder, false) { 101L })
        assertFalse(legacy.matches(1, original, folder, false) { 0L })
        assertFalse(legacy.matches(2, numbered, folder, false) { 101L })
        val unknown = SavedDownload(original, folder, true, 0L, null)
        assertFalse(unknown.matches(2, numbered, folder, false) { 100L })
        assertFalse(unknown.matches(2, numbered, folder, false) { 0L })
    }

    @Test fun publishedCopySurvivesManifestDisagreementAndProviderNamingChanges() {
        for (name in listOf(numbered, "${stem}_copy.mp4")) {
            val saved = SavedDownload(original, folder, true, 100L, PublishedVideo(2, name, 101L))
            assertTrue(saved.matches(2, name, folder, false) { 101L })
            assertFalse(saved.matches(3, name, folder, false) { 101L })
            assertFalse(saved.matches(2, name, folder, false) { 100L })
            assertFalse(saved.matches(2, "${stem}_8-13s.MP4", folder, false) { 101L })
        }
    }

    @Test fun stalePublicationCannotCertifyDeletedPendingOrMovedRows() {
        val saved = SavedDownload(original, folder, true, 100L, PublishedVideo(2, numbered, 100L))
        assertFalse(saved.matches(2, numbered, folder, false) { null })
        assertFalse(saved.matches(2, numbered, folder, true) { 100L })
        for (path in listOf("$folder-old/", "$folder/Other/", "Download/Open Action/", null)) {
            assertFalse(saved.matches(2, numbered, path, false) { 100L })
        }
        assertTrue(saved.matches(3, "$stem (2).MP4", folder, false) { 100L })
    }

    @Test fun sameLengthIsNotProofForTrimsSimilarNamesOrOtherExtensions() {
        for (name in listOf("${stem}_8-13s.MP4", "${stem}_8-13s (1).MP4", "${stem}1 (1).MP4",
            "${stem.replace('_', 'X')} (1).MP4", "$stem (1).MOV", "$stem (0).MP4", "$stem (01).MP4",
            "$stem ().MP4", "$stem (-1).MP4", "$stem (1) (2).MP4", "$stem (1).MP4.bak")) {
            assertFalse(name, legacy.matches(2, name, folder, false) { 100L })
        }
    }

    @Test fun photosRemainExactNameOnly() {
        val photo = SavedDownload("DJI_0554.JPG", "Pictures/Open Action", false, 100L, null)
        assertTrue(photo.matches(1, "DJI_0554.JPG", "Pictures/Open Action/", false) { 101L })
        assertFalse(photo.matches(2, "DJI_0554 (1).JPG", "Pictures/Open Action/", false) { 100L })
    }
}
