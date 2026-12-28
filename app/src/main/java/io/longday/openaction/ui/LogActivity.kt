package io.longday.openaction.ui

import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.ListView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.appbar.MaterialToolbar
import io.longday.openaction.R
import io.longday.openaction.core.FileLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Live view of what the app has logged since it started. Follows new lines while at the bottom. */
class LogActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_log)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.logRoot)) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        findViewById<MaterialToolbar>(R.id.logToolbar).setNavigationOnClickListener { finish() }
        val lines = ArrayAdapter<String>(this, R.layout.item_log_line)
        findViewById<ListView>(R.id.logLines).adapter = lines
        lifecycleScope.launch {
            var seen = 0L
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val (fresh, total) = FileLog.since(seen)
                    if (total != seen) {
                        seen = total
                        lines.addAll(fresh)
                    }
                    delay(500)
                }
            }
        }
    }
}
