package io.longday.openaction.rsdk

import android.content.SharedPreferences
import io.longday.openaction.rsdk.CameraReadings.Field
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class CameraReadingsTest {
    private val saved = mutableMapOf<String, Any?>()
    private val prefs = Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,
        arrayOf(SharedPreferences::class.java)) { _, method, args ->
        when (method.name) {
            "edit" -> Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader,
                arrayOf(SharedPreferences.Editor::class.java)) { editor, op, params ->
                when (op.name) {
                    "putString", "putLong" -> { saved[params[0] as String] = params[1]; editor }
                    "apply" -> null
                    else -> error(op.name)
                }
            }
            "getString", "getLong" -> saved[args[0]] ?: args[1]
            else -> error(method.name)
        }
    } as SharedPreferences

    private val readings = CameraReadings(prefs, "A")
    private val video = RsdkProtocol.parseCameraStatus(byteArrayOf(1, 3, 103, 5, 3, 10, 0))!!

    @Test fun newNumericModeCannotInheritFreshnessFromThePreviousTextMode() {
        readings.mode(RsdkProtocol.ModeInfo("VIDEO", "4K48 HS"), 100)
        val slow = video.copy(mode = 0, battery = 68)
        readings.numeric(slow, 200)
        val live = readings.freshFields
        readings.expireNumeric()
        assertTrue(Field.MODE in live && Field.BATTERY in live)
        assertTrue(readings.freshFields.isEmpty())
        val history = CameraReadings.load(prefs, "A")
        assertEquals(CameraReadings.Reading(slow.modeName, 200), history[Field.MODE])
        assertEquals(CameraReadings.Reading("68", 200), history[Field.BATTERY])
    }

    @Test fun sameModeIgnoresCaseButReplacedFormatExpires() {
        readings.mode(RsdkProtocol.ModeInfo(video.modeName.uppercase(), "1080p30"), 100)
        readings.numeric(video, 200)
        readings.expireNumeric()
        assertEquals(setOf(Field.MODE), readings.freshFields)
        readings.mode(RsdkProtocol.ModeInfo("VIDEO", "4K48 HS"), 300)
        assertEquals(setOf(Field.MODE, Field.FORMAT), readings.freshFields)
    }
}
