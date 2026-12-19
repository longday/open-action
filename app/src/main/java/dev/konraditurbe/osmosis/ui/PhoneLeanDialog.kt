package dev.konraditurbe.osmosis.ui

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import dev.konraditurbe.osmosis.R
import dev.konraditurbe.osmosis.core.PhoneLean
import kotlin.math.abs
import kotlin.math.roundToInt

/** Foreground only, with no permission, connection or service dependency. */
internal class PhoneLeanDialog(private val context: Context, private val model: PhoneLean) {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val gravity = manager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
    private val handler = Handler(Looper.getMainLooper())
    private var listener: SensorEventListener? = null
    private var unavailable = gravity == null
    private lateinit var dialog: AlertDialog
    private val angle = TextView(context).apply { textSize = 38f; gravity = Gravity.CENTER }
    private val status = TextView(context)
    private val peaks = TextView(context)
    private val zero = Button(context).apply { setText(R.string.phone_lean_zero) }
    private val ride = Button(context)
    private val stop = Button(context).apply { setText(R.string.phone_lean_stop) }
    private val tick = object : Runnable {
        override fun run() {
            render()
            if (listener != null) handler.postDelayed(this, 125)
        }
    }

    fun show() {
        fun dp(n: Int) = (n * context.resources.displayMetrics.density).roundToInt()
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(10), dp(22), dp(10))
            addView(angle)
            addView(status)
            addView(peaks, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            addView(TextView(context).apply { setText(R.string.phone_lean_explanation) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10); bottomMargin = dp(8) })
            addView(zero)
            addView(ride)
            addView(stop)
        }
        dialog = AlertDialog.Builder(context).setTitle(R.string.phone_lean_title)
            .setView(ScrollView(context).apply { addView(content) })
            .setPositiveButton(android.R.string.ok, null).create()
        zero.setOnClickListener { model.beginZero(SystemClock.elapsedRealtime()); render() }
        ride.setOnClickListener { model.startOrResetRide(SystemClock.elapsedRealtime()); render() }
        stop.setOnClickListener { model.stopRide(); render() }
        dialog.setOnDismissListener { pause() }
        dialog.show()
        resume()
    }

    fun resume() {
        if (!dialog.isShowing || listener != null) return
        val source = gravity
        if (source != null && manager != null) {
            val candidate = object : SensorEventListener {
                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                override fun onSensorChanged(event: SensorEvent) {
                    if (listener !== this || event.values.size < 3) return
                    val v = event.values
                    model.sample(event.timestamp / 1_000_000, SystemClock.elapsedRealtime(),
                        v[0].toDouble(), v[1].toDouble(), v[2].toDouble(),
                        event.accuracy != SensorManager.SENSOR_STATUS_UNRELIABLE)
                }
            }
            unavailable = !manager.registerListener(candidate, source, SensorManager.SENSOR_DELAY_GAME, handler)
            if (!unavailable) listener = candidate
        }
        tick.run()
    }

    fun pause() {
        listener?.let { manager?.unregisterListener(it) }
        listener = null
        handler.removeCallbacks(tick)
        model.suspendUpdates()
    }

    fun dismiss() { if (dialog.isShowing) dialog.dismiss() }

    private fun render() {
        val value = model.reading(SystemClock.elapsedRealtime())
        val dash = context.getString(R.string.phone_lean_no_reading)
        fun format(degrees: Double?) = degrees?.let {
            context.getString(R.string.phone_lean_degrees, abs(it).roundToInt())
        } ?: dash
        val roll = value.roll
        val direction = when {
            roll == null || abs(roll) < 0.5 -> null
            roll < 0 -> R.string.phone_lean_left
            else -> R.string.phone_lean_right
        }
        angle.text = if (direction == null) format(roll) else
            context.getString(R.string.phone_lean_directed, format(roll), context.getString(direction))
        status.setText(when {
            unavailable -> R.string.phone_lean_unavailable
            value.quality == PhoneLean.Quality.STALE -> R.string.phone_lean_stale
            value.quality == PhoneLean.Quality.POOR -> R.string.phone_lean_poor
            value.quality == PhoneLean.Quality.WAITING -> R.string.phone_lean_waiting
            value.zeroing -> R.string.phone_lean_hold
            value.riding -> R.string.phone_lean_ride
            value.calibrated -> R.string.phone_lean_calibrated
            else -> R.string.phone_lean_absolute
        })
        peaks.text = context.getString(R.string.phone_lean_peaks, format(value.leftMax), format(value.rightMax))
        val ready = !unavailable && value.quality == PhoneLean.Quality.TRACKING && !value.zeroing
        zero.isEnabled = ready && !value.riding
        ride.isEnabled = ready
        ride.setText(if (value.riding) R.string.phone_lean_reset else R.string.phone_lean_start)
        stop.isEnabled = value.riding
    }
}
