package io.longday.openaction.ui.main

import android.content.Context
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import io.longday.openaction.R
import io.longday.openaction.rsdk.PulsePreferences
import io.longday.openaction.rsdk.PulseSettings

internal fun showRecordingVibration(context: Context) {
    val store = PulsePreferences(context)
    val current = store.read()
    val builder = AlertDialog.Builder(context).setTitle(R.string.recording_vibration)
    val panel = LinearLayout(builder.context).apply {
        orientation = LinearLayout.VERTICAL
        val inset = (24 * resources.displayMetrics.density).toInt()
        setPadding(inset, inset / 2, inset, 0)
    }
    val enabled = SwitchCompat(panel.context).apply {
        setText(R.string.pulse_enabled)
        isChecked = current.enabled
        minHeight = (48 * resources.displayMetrics.density).toInt()
    }
    panel.addView(enabled)
    fun field(label: Int, value: Int): EditText {
        val input = EditText(panel.context).apply {
            id = View.generateViewId()
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(String.format(resources.configuration.locales[0], "%d", value))
            setSelectAllOnFocus(true)
        }
        panel.addView(TextView(panel.context).apply { setText(label); labelFor = input.id })
        panel.addView(input)
        return input
    }
    val duration = field(R.string.pulse_duration, current.durationMs)
    val interval = field(R.string.pulse_interval, current.intervalSeconds)
    val dialog = builder.setView(ScrollView(panel.context).apply { addView(panel) })
        .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.save, null).show()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val next = PulseSettings.parse(enabled.isChecked, duration.text.toString(), interval.text.toString())
        if (next == null) {
            val invalid = if ((interval.text.toString().toIntOrNull() ?: 0) <= 0) interval else duration
            invalid.requestFocus()
            invalid.error = context.getString(R.string.pulse_invalid)
        } else {
            store.save(next)
            dialog.dismiss()
        }
    }
}
