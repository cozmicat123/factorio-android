// Adapted from MojoLauncher/MojoLauncher@803b104c (LoggerView.java & view_logger.xml), LGPL-3.0.
package io.github.cozmicat123.factorio.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.widget.Button
import android.widget.ImageButton
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import io.github.cozmicat123.factorio.R
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.WindowInsetsHelper
import io.github.cozmicat123.factorio.core.system.background
import io.github.cozmicat123.factorio.core.system.readOrEmpty

class LogActivity : AppCompatActivity() {
    private val paths by lazy { Paths(this) }
    private var activeTab = 0
    private var shownText = ""

    private lateinit var logView: TextView
    private lateinit var scrollView: ScrollView
    private lateinit var tabButtons: List<Button>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_logs)
        WindowInsetsHelper.apply(
            this,
            fullscreen = false,
            ignoreNotch = false,
            barColor = ContextCompat.getColor(this, R.color.background_status_bar),
        )

        logView = findViewById(R.id.content_log_view)
        scrollView = findViewById(R.id.content_log_scroll)
        logView.setTextColor(TEXT_COLOR)

        findViewById<ImageButton>(R.id.log_view_back).setOnClickListener { finish() }
        findViewById<Button>(R.id.log_btn_refresh).setOnClickListener { reload() }
        findViewById<Button>(R.id.log_btn_copy).setOnClickListener {
            val cm = getSystemService(ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText("Factorio Android log", shownText))
            Toast.makeText(this, "Copied to clipboard", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.log_btn_share).setOnClickListener {
            val intent = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, shownText)
            startActivity(Intent.createChooser(intent, getString(R.string.logs_title)))
        }

        tabButtons = listOf(
            findViewById(R.id.log_tab_factorio),
            findViewById(R.id.log_tab_launcher),
            findViewById(R.id.log_tab_driver),
        )
        tabButtons.forEachIndexed { idx, btn ->
            btn.setOnClickListener { selectTab(idx) }
        }
        selectTab(savedInstanceState?.getInt(STATE_TAB, 0) ?: 0)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, activeTab)
    }

    private fun selectTab(idx: Int) {
        activeTab = idx
        val accent = ContextCompat.getColor(this, R.color.minebutton_color)
        val muted = ContextCompat.getColor(this, R.color.secondary_text)
        tabButtons.forEachIndexed { i, btn ->
            btn.setTextColor(if (i == idx) accent else muted)
        }
        reload()
    }

    private fun reload() {
        val file = when (activeTab) {
            0 -> paths.factorioLog
            1 -> paths.launcherLog
            else -> paths.driverCheckLog
        }
        background("read-log", { file.readOrEmpty().takeLast(128 * 1024) }) { res ->
            if (isFinishing || isDestroyed) return@background
            val content = res.getOrDefault("").ifBlank { "(empty — ${file.name} has not been written yet)" }
            shownText = content
            logView.text = colorize(content)
            scrollView.post { scrollView.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    private fun colorize(raw: String): CharSequence {
        val out = SpannableStringBuilder()
        val accent = ContextCompat.getColor(this, R.color.minebutton_color)
        for (line in raw.lines()) {
            val start = out.length
            val end = start + line.length
            out.append(line).append('\n')
            fun span(what: Any) = out.setSpan(what, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            when {
                line.startsWith("── ") -> {
                    span(ForegroundColorSpan(accent))
                    span(StyleSpan(Typeface.BOLD))
                }
                ERROR_RE.containsMatchIn(line) -> span(ForegroundColorSpan(RED))
                WARN_RE.containsMatchIn(line) -> span(ForegroundColorSpan(AMBER))
            }
        }
        return out
    }

    companion object {
        fun open(context: Context) {
            context.startActivity(Intent(context, LogActivity::class.java))
        }

        private const val STATE_TAB = "active_tab"
        private val TEXT_COLOR = Color.rgb(0xD5, 0xD9, 0xE0)
        private val AMBER = Color.rgb(0xE6, 0xB4, 0x50)
        private val RED = Color.rgb(0xFF, 0x6B, 0x6B)
        private val WARN_RE = Regex("[Ww]arning|WARN")
        private val ERROR_RE = Regex("\\b(Error|error|ERROR|FATAL|Failed|failed|gated off|DEVICE LOST)\\b")
    }
}
