package io.longday.openaction.ui

import android.content.Context
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import io.longday.openaction.core.ShootingDetails
import java.text.NumberFormat
import kotlin.math.abs
import kotlin.math.round

internal fun ShootingDetails.text(context: Context): String {
    val locale = context.resources.configuration.locales[0]
    val number = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 3 }
    val units = MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.NARROW)
    return buildList {
        iso?.let { add("ISO $it") }
        shutterSeconds?.let { seconds ->
            val inverse = 1.0 / seconds
            val reciprocal = seconds < 1 && abs(inverse - round(inverse)) < 0.01
            val amount = if (reciprocal) round(inverse) else seconds
            val time = units.format(Measure(amount, MeasureUnit.SECOND))
            add(if (reciprocal) "1/$time" else time)
        }
        fNumber?.let { add("f/${number.format(it)}") }
        exposureBiasEv?.let { add("${number.format(it)} EV") }
        focalLengthMm?.let { add(units.format(Measure(it, MeasureUnit.MILLIMETER))) }
    }.joinToString("  ·  ")
}
