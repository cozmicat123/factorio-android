// Adapted from JulioFerrero/pocket-foundry@7bb35b37 (SettingsScreen.kt), GPL-3.0.
package io.github.cozmicat123.factorio.ui.screens.launcher

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.cozmicat123.factorio.LauncherActivity
import io.github.cozmicat123.factorio.core.drivers.DriverProbe
import io.github.cozmicat123.factorio.core.drivers.DriverStore
import io.github.cozmicat123.factorio.core.drivers.Gpu
import io.github.cozmicat123.factorio.core.system.DisplaySize
import io.github.cozmicat123.factorio.core.system.GITHUB
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.Phone
import io.github.cozmicat123.factorio.core.system.Settings
import io.github.cozmicat123.factorio.core.system.Settings.SpriteQuality
import io.github.cozmicat123.factorio.core.system.appVersion
import io.github.cozmicat123.factorio.ui.kit.BUTTON_HEIGHT
import io.github.cozmicat123.factorio.ui.kit.Choice
import io.github.cozmicat123.factorio.ui.kit.Dropdown
import io.github.cozmicat123.factorio.ui.kit.Factorio
import io.github.cozmicat123.factorio.ui.kit.Frame
import io.github.cozmicat123.factorio.ui.kit.FrameTabs
import io.github.cozmicat123.factorio.ui.kit.MATCH
import io.github.cozmicat123.factorio.ui.kit.SMALL_HEIGHT
import io.github.cozmicat123.factorio.ui.kit.WRAP
import io.github.cozmicat123.factorio.ui.kit.add
import io.github.cozmicat123.factorio.ui.kit.button
import io.github.cozmicat123.factorio.ui.kit.buttonBar
import io.github.cozmicat123.factorio.ui.kit.capped
import io.github.cozmicat123.factorio.ui.kit.checkBox
import io.github.cozmicat123.factorio.ui.kit.column
import io.github.cozmicat123.factorio.ui.kit.dpi
import io.github.cozmicat123.factorio.ui.kit.heading
import io.github.cozmicat123.factorio.ui.kit.keepScrollBar
import io.github.cozmicat123.factorio.ui.kit.label
import io.github.cozmicat123.factorio.ui.kit.link
import io.github.cozmicat123.factorio.ui.kit.panel
import io.github.cozmicat123.factorio.ui.kit.row
import io.github.cozmicat123.factorio.ui.kit.shown
import io.github.cozmicat123.factorio.ui.kit.stack
import io.github.cozmicat123.factorio.ui.kit.withNote
import io.github.cozmicat123.factorio.ui.screens.drivers.DriverDialog

class SettingsScreen(private val launcher: LauncherActivity) {
    private val settings = Settings(launcher)
    private val paths = Paths(launcher)
    private val phone = Phone.of(launcher)

    private val recommended = button(launcher, "Recommended", size = 15f) {
        val (nw, nh) = DisplaySize.nativeLandscape(launcher)
        val rec = DriverProbe.recommend(
            profile = launcher.deviceProfile(),
            settings = settings,
            installed = DriverStore.list(paths),
            ramGb = phone.ramGb,
            lowRam = phone.lowRam,
            nativeW = nw,
            nativeH = nh,
        )
        settings.backend = rec.backend
        settings.customDriverId = rec.customDriverId
        settings.resolutionScale = rec.resolutionScale
        settings.spriteQuality = rec.spriteQuality
        settings.lightGraphics = rec.lightGraphics
        settings.lightLoading = rec.lightLoading
        settings.astcCache = rec.astcCache
        update()
    }
    private val resolution = Dropdown(launcher, resolutionLabels()) {
        settings.resolutionScale = DisplaySize.SCALES[it]
    }
    private val sprites = Dropdown(launcher, SpriteQuality.entries.map { it.label }) {
        settings.spriteQuality = SpriteQuality.entries[it]
    }
    private val graphics = Choice(launcher, listOf("Full", "Light")) {
        settings.lightGraphics = it == 1
    }
    private val lightLoading = checkBox(launcher, settings.lightLoading) { settings.lightLoading = it }
    private val driverButton = button(launcher, "", size = 15f) { DriverDialog(launcher).show() }.capped(1).apply {
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setPadding(launcher.dpi(14), 0, launcher.dpi(14), 0)
    }

    private val fastStartLabel = label(launcher, FAST_START, 15f)
    private val fastStart = checkBox(launcher, settings.fastStart) {
        settings.fastStart = it
        if (!it) paths.atlasCache.delete()
        showFastStart()
    }
    private val bigCore = checkBox(launcher, settings.bigCoreAffinity) { settings.bigCoreAffinity = it }
    private val pauseInBg = checkBox(launcher, settings.pauseInBackground) { settings.pauseInBackground = it }
    private val detailedLogs = checkBox(launcher, settings.detailedLogs) { settings.detailedLogs = it }

    private val pages = listOf(graphicsPage(), otherPage())
    private val pageFrame = FrameLayout(launcher).apply { pages.forEach { add(it) } }
    private val tabs = FrameTabs(launcher, listOf("Graphics", "Other"), Frame.SHALLOW, vertical = true, ::open)

    init {
        open(0)
    }

    val view: View = panel(launcher, header()) {
        add(row(launcher, Gravity.TOP) {
            add(tabs)
            add(stack(launcher, Frame.SHALLOW, padding = 10) { add(pageFrame, height = MATCH) }, 0, MATCH, weight = 1f)
                .apply { (layoutParams as MarginLayoutParams).marginStart = -launcher.dpi(FrameTabs.OVERLAP) }
        }, height = 0, weight = 1f)
        add(buttonBar(launcher, "Back", { launcher.showSettings(false) }).apply {
            add(button(launcher, "Import game", size = 15f, onClick = launcher::pickGame), height = BUTTON_HEIGHT, start = 12)
        })
    }

    private fun header() = row(launcher) {
        add(heading(launcher, "Settings"), width = 0, weight = 1f)
        add(row(launcher) {
            add(label(launcher, "Factorio Android ${launcher.appVersion()} · GPL-3.0 · ", 13f, Factorio.FAINT))
            add(link(launcher, "GitHub", GITHUB, 13f))
        }, end = 4)
    }

    private fun open(tab: Int) {
        tabs.selected = tab
        pages.forEachIndexed { i, page -> page.shown = i == tab }
    }

    private fun graphicsPage() = page(
        setting(noteLabel("This phone", phone.summary(Gpu.name)),
                FrameLayout(launcher).apply { add(recommended, WRAP, 40, Gravity.END) }),
        setting("Resolution", resolution, CONTROL_WIDTH, SMALL_HEIGHT),
        setting("Sprite quality", sprites, CONTROL_WIDTH, SMALL_HEIGHT),
        setting("Graphics", graphics),
        noteSetting("Light loading", "less memory, slower to load", lightLoading),
        setting("Driver", driverButton, CONTROL_WIDTH, SMALL_HEIGHT),
    )

    private fun otherPage() = page(
        setting(fastStartLabel, fastStart, controlHeight = SMALL_HEIGHT),
        noteSetting("Big-core affinity", "pin renderer thread to fastest CPU core", bigCore),
        setting("Pause in background", pauseInBg, controlHeight = SMALL_HEIGHT),
        noteSetting("Detailed logs", "native loader and Zink diagnostics", detailedLogs),
    )

    private fun page(vararg rows: View) = ScrollView(launcher).apply {
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(launcher.dpi(24))
        keepScrollBar()
        addView(column(launcher, gap = 6) { rows.forEach { add(it) } })
    }

    private fun setting(text: String, control: View, controlWidth: Int = WRAP, controlHeight: Int = 40) =
        setting(label(launcher, text, 15f), control, controlWidth, controlHeight)

    private fun setting(name: TextView, control: View, controlWidth: Int = WRAP, controlHeight: Int = 40) =
        row(launcher) {
            add(name, width = 0, weight = 1f)
            add(control, controlWidth, controlHeight)
        }

    private fun noteLabel(text: String, note: String) =
        label(launcher, "", 15f).apply { this.text = withNote(text, note, Factorio.FAINT) }

    private fun noteSetting(text: String, note: String, control: View) =
        setting(noteLabel(text, note), control, controlHeight = SMALL_HEIGHT)

    private fun showFastStart() {
        val size = paths.atlasCache.length()
        fastStartLabel.text = if (size > 0) withNote(FAST_START, "${size / 1_000_000} MB", Factorio.FAINT) else FAST_START
    }

    private fun resolutionLabels(): List<CharSequence> {
        val (nw, nh) = DisplaySize.nativeLandscape(launcher)
        return DisplaySize.SCALES.map { scale ->
            val (w, h) = DisplaySize.scaled(nw, nh, scale)
            val size = "$w × $h"
            val note = when (scale) {
                100 -> "Native"
                DisplaySize.DEFAULT_SCALE -> "Default"
                50 -> "Half"
                else -> "$scale%"
            }
            withNote(size, note)
        }
    }

    fun update() {
        val custom = DriverStore.find(paths, settings.customDriverId)
        driverButton.text = if ((settings.backend == Settings.BackendChoice.ZINK_CUSTOM || settings.backend == Settings.BackendChoice.GL_CUSTOM) && custom != null) {
            custom.name
        } else {
            settings.backend.label
        }
        resolution.selected = DisplaySize.SCALES.indexOf(settings.resolutionScale).coerceAtLeast(0)
        sprites.selected = SpriteQuality.entries.indexOf(settings.spriteQuality).coerceAtLeast(0)
        graphics.selected = if (settings.lightGraphics) 1 else 0
        lightLoading.isChecked = settings.lightLoading
        fastStart.isChecked = settings.fastStart
        showFastStart()
        bigCore.isChecked = settings.bigCoreAffinity
        pauseInBg.isChecked = settings.pauseInBackground
        detailedLogs.isChecked = settings.detailedLogs
    }

    private companion object {
        const val CONTROL_WIDTH = 190
        const val FAST_START = "Fast start"
    }
}
