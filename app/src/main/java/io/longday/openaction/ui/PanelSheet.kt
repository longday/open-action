package io.longday.openaction.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import io.longday.openaction.R
import io.longday.openaction.core.DashboardPalette

/** A sheet from the bottom edge in the colors of the main screen. */
internal class PanelSheet(private val context: Context) {
    val palette = DashboardPalette.forMode(AppearanceSettings.dark(context.resources.configuration))
    val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(20), dp(20), dp(20))
    }
    val dialog = BottomSheetDialog(context)

    fun title(text: String) = content.addView(label(18f, palette.ink, true).apply {
        this.text = text
        isAccessibilityHeading = true
    })

    fun show() {
        dialog.setContentView(NestedScrollView(context).apply {
            background = GradientDrawable().apply {
                setColor(palette.panel)
                val radius = dp(24).toFloat()
                cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            }
            addView(content)
        })
        dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.setBackgroundColor(Color.TRANSPARENT)
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
    }

    fun dp(n: Int) = (n * context.resources.displayMetrics.density + .5f).toInt()
    fun spaced(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }
    fun shape(color: Int, radius: Int) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(color)
    }
    fun pressable(color: Int, radius: Int) = RippleDrawable(ColorStateList.valueOf(palette.ripple), shape(color, radius), null)
    fun label(size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }
}

/** One of several actions, with what it does and when to use it. */
internal class Choice(val title: Int, val text: Int, val action: () -> Unit)

internal fun showChoices(context: Context, title: String, note: Int?, choices: List<Choice>) = PanelSheet(context).run {
    title(title)
    if (note != null) content.addView(label(14f, palette.muted).apply { setText(note) }, spaced(6))
    for (choice in choices) content.addView(LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = pressable(palette.background, 16)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        addView(label(16f, palette.ink, true).apply {
            setText(choice.title)
            val arrow = AppCompatResources.getDrawable(context, R.drawable.ic_remote_chevron)?.mutate()
            arrow?.setTint(palette.blue)
            setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, arrow, null)
        })
        addView(label(14f, palette.muted).apply { setText(choice.text) }, spaced(2))
        setOnClickListener {
            dialog.dismiss()
            choice.action()
        }
    }, spaced(12))
    show()
}
