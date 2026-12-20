// Adapted from JulioFerrero/pocket-foundry@7bb35b37 (LogActivity.kt), GPL-3.0.
// Local logs only (Factorio, Launcher, Driver check tabs; Copy only, zero network reporting).
package io.github.cozmicat123.factorio.ui.screens.launcher

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.ViewGroup.MarginLayoutParams
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.background
import io.github.cozmicat123.factorio.core.system.mainHandler
import io.github.cozmicat123.factorio.core.system.readOrEmpty
import io.github.cozmicat123.factorio.ui.kit.FButton
import io.github.cozmicat123.factorio.ui.kit.Factorio
import io.github.cozmicat123.factorio.ui.kit.Frame
import io.github.cozmicat123.factorio.ui.kit.FrameTabs
import io.github.cozmicat123.factorio.ui.kit.FullScreenActivity
import io.github.cozmicat123.factorio.ui.kit.MATCH
import io.github.cozmicat123.factorio.ui.kit.WRAP
import io.github.cozmicat123.factorio.ui.kit.add
import io.github.cozmicat123.factorio.ui.kit.button
import io.github.cozmicat123.factorio.ui.kit.buttonBar
import io.github.cozmicat123.factorio.ui.kit.copy
import io.github.cozmicat123.factorio.ui.kit.dpi
import io.github.cozmicat123.factorio.ui.kit.pad
import io.github.cozmicat123.factorio.ui.kit.padForCutout
import io.github.cozmicat123.factorio.ui.kit.panel
import io.github.cozmicat123.factorio.ui.kit.stack

class LogActivity : FullScreenActivity() {
    private val paths by lazy { Paths(this) }
    private var tab = 0
    private var shownText = ""

    private val text by lazy {
        TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextColor(TEXT)
            setLineSpacing(0f, 1.15f)
            setTextIsSelectable(true)
            pad(12)
        }
    }
    private val scroll by lazy { ScrollView(this).apply { addView(text) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lateinit var copyBtn: FButton
        val resetCopy = Runnable { copyBtn.text = "Copy" }
        copyBtn = button(this, "Copy", size = 15f) {
            copy("Factorio Android logs", shownText)
            copyBtn.text = "Copied"
            mainHandler.removeCallbacks(resetCopy)
            mainHandler.postDelayed(resetCopy, 2000)
        }.apply { minWidth = dpi(110) }

        val refreshBtn = button(this, "Refresh", size = 15f) { reload() }
        val tabs = FrameTabs(this, listOf("Factorio", "Launcher", "Driver check"), Frame.DEEP, vertical = false) {
            tab = it
            reload()
        }

        val rootPanel = panel(this, "Logs") {
            add(tabs, WRAP, WRAP)
            add(stack(context, Frame.DEEP) { add(scroll, MATCH, MATCH) }, height = 0, weight = 1f).apply {
                (layoutParams as MarginLayoutParams).topMargin = -dpi(FrameTabs.OVERLAP)
            }
            add(buttonBar(context, "Back", ::finish, refreshBtn, copyBtn))
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Factorio.BODY)
            padForCutout()
            add(rootPanel, start = 24, top = 16, end = 24, bottom = 16)
        })
        reload()
    }

    private fun reload() {
        val file = when (tab) {
            0 -> paths.factorioLog
            1 -> paths.launcherLog
            else -> paths.driverCheckLog
        }
        background("read-log", { file.readOrEmpty().takeLast(128 * 1024) }) { res ->
            val content = res.getOrDefault("").ifBlank { "(empty — ${file.name} has not been written yet)" }
            shownText = content
            text.text = colorize(content)
            scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    private fun colorize(raw: String): CharSequence {
        val out = SpannableStringBuilder()
        for (line in raw.lines()) {
            val start = out.length
            val end = start + line.length
            out.append(line).append('\n')
            fun span(what: Any) = out.setSpan(what, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            when {
                line.startsWith("── ") -> {
                    span(ForegroundColorSpan(Factorio.HEADING))
                    span(StyleSpan(Typeface.BOLD))
                }
                ERROR.containsMatchIn(line) -> span(ForegroundColorSpan(RED))
                WARNING.containsMatchIn(line) -> span(ForegroundColorSpan(AMBER))
            }
        }
        return out
    }

    companion object {
        fun open(context: Context) {
            context.startActivity(Intent(context, LogActivity::class.java))
        }

        private val TEXT = Color.rgb(0xD5, 0xD9, 0xE0)
        private val AMBER = Color.rgb(0xE6, 0xB4, 0x50)
        private val RED = Color.rgb(0xFF, 0x6B, 0x6B)
        private val WARNING = Regex("""[Ww]arning|WARN""")
        private val ERROR = Regex("""\b(Error|error|ERROR|FATAL|Failed|failed|gated off|DEVICE LOST)\b""")
    }
}
