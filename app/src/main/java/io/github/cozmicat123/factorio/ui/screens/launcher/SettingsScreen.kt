// Adapted from JulioFerrero/pocket-foundry@7bb35b37 (SettingsScreen.kt), GPL-3.0.
// Hybrid PocketFoundry gameplay/memory options + MojoLauncher native backend/driver plumbing.
package io.github.cozmicat123.factorio.ui.screens.launcher

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import android.widget.FrameLayout
import android.widget.ScrollView
import io.github.cozmicat123.factorio.LauncherActivity
import io.github.cozmicat123.factorio.core.drivers.DriverCatalog.Vendor
import io.github.cozmicat123.factorio.core.drivers.DriverStore
import io.github.cozmicat123.factorio.core.drivers.Gpu
import io.github.cozmicat123.factorio.core.saves.GameFilesProvider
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
import io.github.cozmicat123.factorio.ui.kit.spacer
import io.github.cozmicat123.factorio.ui.kit.stack
import io.github.cozmicat123.factorio.ui.kit.withNote
import io.github.cozmicat123.factorio.ui.screens.drivers.DriverDialog

class SettingsScreen(private val launcher: LauncherActivity) {
    private val settings = Settings(launcher)
    private val paths = Paths(launcher)
    private val phone = Phone.of(launcher)

    private val driverButton = button(launcher, "", size = 15f) { DriverDialog(launcher).show() }.capped(1).apply {
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setPadding(launcher.dpi(14), 0, launcher.dpi(14), 0)
    }
    private val resolution = Dropdown(launcher, Settings.RESOLUTION_SCALES.map { "$it%" }) {
        settings.resolutionScale = Settings.RESOLUTION_SCALES[it]
    }
    private val sprites = Dropdown(launcher, SpriteQuality.entries.map { it.label }) {
        settings.spriteQuality = SpriteQuality.entries[it]
    }
    private val graphics = Choice(launcher, listOf("Full", "Light")) {
        settings.lightGraphics = it == 1
    }
    private val lightLoading = checkBox(launcher, settings.lightLoading) { settings.lightLoading = it }
    private val astcCache = checkBox(launcher, settings.astcCache) { settings.astcCache = it }
    private val fastStart = checkBox(launcher, settings.fastStart) { settings.fastStart = it }
    private val bigCore = checkBox(launcher, settings.bigCoreAffinity) { settings.bigCoreAffinity = it }
    private val freedrenoSysmem = checkBox(launcher, settings.freedrenoSysmem) { settings.freedrenoSysmem = it }
    private val freedrenoUbwc = checkBox(launcher, settings.freedrenoUbwcFix) { settings.freedrenoUbwcFix = it }
    private val pauseInBg = checkBox(launcher, settings.pauseInBackground) { settings.pauseInBackground = it }
    private val detailedLogs = checkBox(launcher, settings.detailedLogs) { settings.detailedLogs = it }
    private val recommended = button(launcher, "Recommended", size = 15f) {
        settings.applyAutoPresets(phone.ramGb, phone.lowRam, "BC" in Gpu.textureFormats, onlyUnset = false)
        settings.backend = Settings.BackendChoice.AUTO
        update()
    }

    private val adrenoRows = column(launcher, gap = 8) {
        add(setting(noteLabel("Freedreno sysmem", "render directly into system memory (KGSL)"), freedrenoSysmem))
        add(setting(noteLabel("Adreno 740 UBWC hint", "enable tp_ubwc_flag_hint (keep OFF on A750)"), freedrenoUbwc))
    }

    private val graphicsPage = column(launcher, gap = 8) {
        add(setting(noteLabel("This phone", phone.summary(Gpu.name)), recommended))
        add(setting(label(launcher, "Graphics backend", 15f), driverButton, width = 260))
        add(setting(label(launcher, "Resolution scale", 15f), resolution, width = 140))
        add(setting(label(launcher, "Sprite quality", 15f), sprites, width = 140))
        add(setting(label(launcher, "Graphics", 15f), graphics))
        add(setting(noteLabel("Light loading", "smaller atlases, 1 loader thread (less RAM)"), lightLoading))
        add(setting(noteLabel("ASTC 4x4 cache", "on-disk compressed sprites for non-BCn GPUs"), astcCache))
        add(adrenoRows)
    }

    private val systemPage = column(launcher, gap = 8) {
        add(setting(noteLabel("Fast start", "cache sprite atlases across launches"), fastStart))
        add(setting(noteLabel("Big-core affinity", "pin renderer thread to highest-clock CPU core"), bigCore))
        add(setting(noteLabel("Pause in background", "pause simulation when switching apps"), pauseInBg))
        add(setting(noteLabel("Detailed loader logs", "verbose native Bionic loader diagnostics"), detailedLogs))
    }

    private val pages = listOf(graphicsPage, systemPage).map { content ->
        ScrollView(launcher).apply {
            keepScrollBar()
            addView(content)
        }
    }
    private val tabs = FrameTabs(launcher, listOf("Graphics", "System"), Frame.DEEP, vertical = true) { showTab(it) }

    val view: View = panel(
        launcher,
        row(launcher) {
            add(heading(launcher, "Settings"))
            spacer()
            add(label(launcher, "Factorio Android ${launcher.appVersion()} · GPL-3.0 · ", 13f, Factorio.FAINT))
            add(link(launcher, "GitHub", GITHUB, 13f))
        },
    ) {
        add(row(launcher, Gravity.TOP) {
            add(tabs, WRAP, WRAP)
            add(stack(launcher, Frame.DEEP, padding = 10) {
                for (p in pages) add(p, MATCH, MATCH)
            }, width = 0, height = MATCH, weight = 1f).apply {
                (layoutParams as MarginLayoutParams).marginStart = -launcher.dpi(FrameTabs.OVERLAP)
            }
        }, height = 0, weight = 1f)
        add(
            buttonBar(
                launcher,
                "Back",
                { launcher.showSettings(false) },
                button(launcher, "Files", size = 15f) { GameFilesProvider.open(launcher) },
                button(launcher, "Import game", size = 15f, onClick = launcher::pickGame),
            ),
        )
    }

    init {
        showTab(0)
    }

    private fun showTab(index: Int) {
        tabs.selected = index
        pages.forEachIndexed { i, p -> p.shown = i == index }
    }

    fun update() {
        val custom = DriverStore.find(paths, settings.customDriverId)
        driverButton.text = if (settings.backend == Settings.BackendChoice.ZINK_CUSTOM && custom != null) {
            "Zink · ${custom.name}"
        } else {
            settings.backend.label
        }
        resolution.selected = Settings.RESOLUTION_SCALES.indexOf(settings.resolutionScale).coerceAtLeast(0)
        sprites.selected = SpriteQuality.entries.indexOf(settings.spriteQuality).coerceAtLeast(0)
        graphics.selected = if (settings.lightGraphics) 1 else 0
        lightLoading.isChecked = settings.lightLoading
        astcCache.isChecked = settings.astcCache
        fastStart.isChecked = settings.fastStart
        bigCore.isChecked = settings.bigCoreAffinity
        freedrenoSysmem.isChecked = settings.freedrenoSysmem
        freedrenoUbwc.isChecked = settings.freedrenoUbwcFix
        pauseInBg.isChecked = settings.pauseInBackground
        detailedLogs.isChecked = settings.detailedLogs
        adrenoRows.shown = launcher.deviceVendor() == Vendor.ADRENO
    }

    private fun noteLabel(title: String, note: String) =
        label(launcher, withNote(title, note, Factorio.FAINT, 12), 15f)

    private fun setting(left: View, right: View, width: Int = WRAP) = row(launcher) {
        add(left, width = 0, weight = 1f, end = 12)
        add(right, width = width, height = if (width == WRAP) WRAP else SMALL_HEIGHT)
    }
}
