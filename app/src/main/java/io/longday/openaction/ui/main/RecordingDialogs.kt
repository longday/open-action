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
import io.longday.openaction.rsdk.NoticeSettings
import io.longday.openaction.rsdk.PulsePreferences
import io.longday.openaction.rsdk.PulseSettings
import io.longday.openaction.rsdk.RecordingNotices

internal fun showRecordingVibration(context: Context) {
    val store = PulsePreferences(context)
    val current = store.read()
    val form = RecordingForm(context, R.string.recording_vibration)
    val enabled = form.switch(R.string.pulse_enabled, current.enabled)
    val duration = form.field(R.string.pulse_duration, current.durationMs)
    val interval = form.field(R.string.pulse_interval, current.intervalSeconds)
    form.show {
        val next = PulseSettings.parse(enabled.isChecked, duration.text.toString(), interval.text.toString())
        if (next != null) store.save(next)
        else form.reject(if ((interval.text.toString().toIntOrNull() ?: 0) <= 0) interval else duration, R.string.pulse_invalid)
        next != null
    }
}

internal fun showRecordingNotices(context: Context) {
    // Lets other apps find the channel before the first recording.
    RecordingNotices.createChannel(context)
    val store = PulsePreferences(context)
    val current = store.notices()
    val form = RecordingForm(context, R.string.notices_title)
    form.note(R.string.notices_note)
    val enabled = form.switch(R.string.notices_enabled, current.enabled)
    val interval = form.field(R.string.notices_interval, current.intervalSeconds)
    form.show {
        val next = NoticeSettings.parse(enabled.isChecked, interval.text.toString())
        if (next != null) store.save(next) else form.reject(interval, R.string.notices_invalid)
        next != null
    }
}

private class RecordingForm(private val context: Context, title: Int) {
    private val builder = AlertDialog.Builder(context).setTitle(title)
    private val panel = LinearLayout(builder.context).apply {
        orientation = LinearLayout.VERTICAL
        val inset = (24 * resources.displayMetrics.density).toInt()
        setPadding(inset, inset / 2, inset, 0)
    }

    fun note(text: Int) = panel.addView(TextView(panel.context).apply { setText(text) })

    fun switch(label: Int, checked: Boolean) = SwitchCompat(panel.context).apply {
        setText(label)
        isChecked = checked
        minHeight = (48 * resources.displayMetrics.density).toInt()
        panel.addView(this)
    }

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

    fun reject(field: EditText, reason: Int) {
        field.requestFocus()
        field.error = context.getString(reason)
    }

    /** [save] returns false to keep the dialog open. */
    fun show(save: () -> Boolean) {
        val dialog = builder.setView(ScrollView(panel.context).apply { addView(panel) })
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.save, null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { if (save()) dialog.dismiss() }
    }
}
