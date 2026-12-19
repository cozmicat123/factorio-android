// Adapted from JulioFerrero/pocket-foundry@7bb35b37 (LogActivity.kt), GPL-3.0.
// Strictly local logs only (separate Launcher vs Factorio tabs, Copy only, zero telemetry upload).
package io.github.cozmicat123.factorio.ui.screens.launcher

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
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
            setTextColor(Factorio.TEXT)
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
        val tabs = FrameTabs(this, listOf("Factorio log", "Launcher log"), Frame.DEEP, vertical = false) {
            tab = it
            reload()
        }

        val rootPanel = panel(this, "Logs") {
            add(tabs, WRAP, WRAP)
            add(stack(context, Frame.DEEP) { add(scroll, MATCH, MATCH) }, height = 0, weight = 1f)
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
        val file = if (tab == 0) paths.factorioLog else paths.launcherLog
        background("read-log", { file.readOrEmpty().takeLast(128 * 1024) }) { res ->
            val content = res.getOrDefault("").ifBlank { "(empty — ${file.name} has not been written yet)" }
            shownText = content
            text.text = content
            scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    companion object {
        fun open(context: Context) {
            context.startActivity(Intent(context, LogActivity::class.java))
        }
    }
}
