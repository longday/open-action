package io.longday.openaction.update

import org.junit.Assert.*
import org.junit.Test

class UpdatesTest {
    @Test fun versionsAreOrderedWithPreviewsBeforeTheFinishedOne() {
        val ordered = listOf("0.2.0-review.1", "v0.2.0-review.2", "0.2.0-review.10", "0.2.0-review.10.1", "0.2.0", "0.2.1", "v0.10.0", "1.0.0-1", "1.0.0-rc", "1.0.0")
            .map { AppVersion.parse(it)!! }
        assertEquals(ordered, ordered.shuffled(java.util.Random(1)).sorted())
        for ((older, newer) in ordered.zipWithNext()) assertTrue(older < newer)
        assertEquals(0, AppVersion.parse("v1.2.3")!!.compareTo(AppVersion.parse("1.2.3")!!))
        for (bad in listOf("", "1.2", "nightly", "1.2.3 beta", "99999999999.0.0")) assertNull(bad, AppVersion.parse(bad))
    }

    @Test fun onlyCopiesInstalledOutsideAStoreUpdateThemselves() {
        for (installer in listOf(null, "com.android.shell", "com.google.android.packageinstaller", "com.miui.packageinstaller"))
            assertTrue(installer, Updates.sideloaded(installer, store = false))
        for (installer in listOf("com.android.vending", "org.fdroid.fdroid", "com.sec.android.app.samsungapps", "ru.vk.store"))
            assertFalse(installer, Updates.sideloaded(installer, store = false))
        assertFalse(Updates.sideloaded("com.miui.packageinstaller", store = true))
    }
}
