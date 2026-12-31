package io.longday.openaction.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View

internal fun Context.dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()

internal fun Context.rounded(color: Int, radius: Int) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radius).toFloat()
}

internal fun Context.pressable(ripple: Int, color: Int, radius: Int) =
    RippleDrawable(ColorStateList.valueOf(ripple), rounded(color, radius), null)

internal fun View.dp(n: Int) = context.dp(n)
internal fun View.rounded(color: Int, radius: Int) = context.rounded(color, radius)
internal fun View.pressable(ripple: Int, color: Int, radius: Int) = context.pressable(ripple, color, radius)
