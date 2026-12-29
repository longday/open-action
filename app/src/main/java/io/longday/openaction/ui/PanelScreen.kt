package io.longday.openaction.ui

import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.appbar.MaterialToolbar
import io.longday.openaction.R

/** Shows [layout] in the dashboard's colors, clear of the system bars and the keyboard. */
internal fun AppCompatActivity.setPanelContent(layout: Int, root: Int, toolbar: Int) {
    // After the system's dynamic colors, which are applied before onCreate.
    theme.applyStyle(R.style.ThemeOverlay_OpenAction_Panel, true)
    setContentView(layout)
    ViewCompat.setOnApplyWindowInsetsListener(findViewById(root)) { view, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or
            WindowInsetsCompat.Type.ime())
        view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        insets
    }
    findViewById<MaterialToolbar>(toolbar).setNavigationOnClickListener { finish() }
}
