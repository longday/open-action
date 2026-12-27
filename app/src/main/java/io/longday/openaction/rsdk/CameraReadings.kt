package io.longday.openaction.rsdk

import android.content.SharedPreferences
import androidx.core.content.edit
import java.util.Locale

/** Only measurements belong here. Recording state, elapsed time and command readiness are live-only. */
internal class CameraReadings(private val prefs: SharedPreferences, address: String) {
    enum class Field { BATTERY, SPACE, MODE, FORMAT, PHOTOS, TIME_LEFT, TEMPERATURE }
    data class Reading(val value: String, val at: Long)

    private val prefix = prefix(address)
    private val samples = linkedMapOf<Field, Reading>()
    var freshFields = emptySet<Field>()
        private set
    private val numericFields = java.util.EnumSet.noneOf(Field::class.java)
    private val textFields = java.util.EnumSet.noneOf(Field::class.java)
    private val current = java.util.EnumSet.noneOf(Field::class.java)

    private fun updateFreshFields() {
        current.clear()
        current.addAll(numericFields)
        current.addAll(textFields)
        if (current != freshFields) freshFields = current.clone()
    }

    fun expireNumeric() {
        numericFields.clear()
        updateFreshFields()
        flush()
    }

    private var lastWrite = 0L
    private var changed = false

    private fun put(field: Field, value: String?, at: Long) {
        if (value.isNullOrBlank()) return
        val old = samples[field]
        current.add(field)
        if (old?.value != value) changed = true
        samples[field] = Reading(value, at)
    }

    fun numeric(status: RsdkProtocol.CameraStatus, at: Long = System.currentTimeMillis()) {
        current.clear()
        if (Field.MODE in textFields && !samples[Field.MODE]?.value.equals(status.modeName, ignoreCase = true)) {
            textFields.clear()
        }
        put(Field.BATTERY, status.battery?.toString(), at)
        put(Field.SPACE, status.sdRemainingMb?.toString(), at)
        if (!status.modeName.startsWith("Mode 0x")) put(Field.MODE, status.modeName, at)
        if (status.videoResolution != null && status.framesPerSecond != null) {
            val details = CaptureFormat.fromNumeric(status, null).details
            if (!details.isNullOrBlank() && details != samples[Field.FORMAT]?.value) textFields.remove(Field.FORMAT)
            put(Field.FORMAT, details, at)
        }
        if (status.photoMode) put(Field.PHOTOS, status.remainPhotos?.toString(), at)
        else put(Field.TIME_LEFT, status.remainRecordingS?.toString(), at)
        put(Field.TEMPERATURE, status.temperature?.toString(), at)
        numericFields.clear()
        numericFields.addAll(current)
        updateFreshFields()
        checkpoint(at)
    }

    fun mode(info: RsdkProtocol.ModeInfo, at: Long = System.currentTimeMillis()) {
        current.clear()
        put(Field.MODE, info.name, at)
        put(Field.FORMAT, info.param, at)
        textFields.clear()
        textFields.addAll(current)
        updateFreshFields()
        checkpoint(at)
    }

    private fun checkpoint(now: Long) {
        if (changed || now - lastWrite >= 10_000L) flush()
    }

    fun flush() {
        if (samples.isEmpty()) return
        prefs.edit {
            for ((field, sample) in samples) {
                val key = prefix + field.name
                putString(key, sample.value)
                putLong("${key}_at", sample.at)
            }
        }
        lastWrite = samples.values.maxOf { it.at }
        changed = false
    }

    companion object {
        private fun prefix(address: String) = "last_${address.uppercase(Locale.ROOT)}_"

        fun load(prefs: SharedPreferences, address: String): Map<Field, Reading> {
            val prefix = prefix(address)
            return buildMap {
                for (field in Field.entries) {
                    val key = prefix + field.name
                    val value = prefs.getString(key, null) ?: continue
                    put(field, Reading(value, prefs.getLong("${key}_at", 0L)))
                }
            }
        }

        fun forget(edit: SharedPreferences.Editor, address: String) {
            val prefix = prefix(address)
            for (field in Field.entries) {
                val key = prefix + field.name
                edit.remove(key).remove("${key}_at")
            }
        }
    }
}
