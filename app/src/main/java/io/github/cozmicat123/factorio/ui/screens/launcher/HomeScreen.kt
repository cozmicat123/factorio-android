// Adapted from JulioFerrero/pocket-foundry@7bb35b37 (HomeScreen.kt), GPL-3.0.
package io.github.cozmicat123.factorio.ui.screens.launcher

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import io.github.cozmicat123.factorio.LauncherActivity
import io.github.cozmicat123.factorio.core.drivers.DriverStore
import io.github.cozmicat123.factorio.core.game.GameImport
import io.github.cozmicat123.factorio.core.saves.GameFilesProvider
import io.github.cozmicat123.factorio.core.saves.Saves
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.Settings
import io.github.cozmicat123.factorio.ui.kit.BUTTON_HEIGHT
import io.github.cozmicat123.factorio.ui.kit.Factorio
import io.github.cozmicat123.factorio.ui.kit.Frame
import io.github.cozmicat123.factorio.ui.kit.MATCH
import io.github.cozmicat123.factorio.ui.kit.Tone
import io.github.cozmicat123.factorio.ui.kit.add
import io.github.cozmicat123.factorio.ui.kit.button
import io.github.cozmicat123.factorio.ui.kit.capped
import io.github.cozmicat123.factorio.ui.kit.groove
import io.github.cozmicat123.factorio.ui.kit.heading
import io.github.cozmicat123.factorio.ui.kit.label
import io.github.cozmicat123.factorio.ui.kit.pad
import io.github.cozmicat123.factorio.ui.kit.panel
import io.github.cozmicat123.factorio.ui.kit.row
import io.github.cozmicat123.factorio.ui.kit.shown
import io.github.cozmicat123.factorio.ui.kit.spacer
import io.github.cozmicat123.factorio.ui.kit.stack
import io.github.cozmicat123.factorio.ui.kit.withNote

class HomeScreen(private val launcher: LauncherActivity) {
    private val paths = Paths(launcher)
    private val settings = Settings(launcher)
    private val title = heading(launcher, "Factorio Android")
    private val continueSave = button(launcher, "Continue", Tone.GREEN, size = 17f) {
        Saves.newest(paths)?.let(launcher::play)
    }
    private val mainMenu = button(launcher, "Main menu", Tone.GREEN) { launcher.play(null) }
    private val settingsBtn = button(launcher, "Settings") { launcher.showSettings(true) }
    private val files = button(launcher, "Files") { GameFilesProvider.open(launcher) }
    private val logs = button(launcher, "Logs") { LogActivity.open(launcher) }
    private val safeModeBanner = button(launcher, "Safe Mode: Reset Graphics", Tone.ORANGE) {
        launcher.resetGraphicsSafeMode()
    }
    private val groove = groove(launcher)
    private val footerLeft = label(launcher, "", 13f, Factorio.MUTED, weight = 600).capped(2)
    private val footerRight = label(launcher, "", 13f, Factorio.FAINT, weight = 600)
    private val footer = stack(launcher, Frame.SHALLOW) {
        add(row(launcher) {
            pad(horizontal = 8, vertical = 6)
            add(footerLeft, width = 0, weight = 1f)
            add(footerRight, start = 6)
        })
    }

    val view: View = FrameLayout(launcher).apply {
        add(panel(launcher, title) {
            add(stack(launcher, Frame.DEEP, padding = 8, gap = 4) {
                add(continueSave, height = BUTTON_HEIGHT)
                add(groove, height = 3)
                add(mainMenu, height = 40)
                add(settingsBtn, height = 40)
                add(files, height = 40)
                add(logs, height = 40)
                add(safeModeBanner, height = 40, top = 4)
                spacer()
            }, height = 0, weight = 1f)
            add(footer)
        }, 288, MATCH, Gravity.START, start = 24, top = 16, bottom = 16)
    }

    fun update(safeModePrompt: Boolean, error: String?) {
        val newest = Saves.newest(paths)
        continueSave.shown = newest != null
        groove.shown = newest != null
        if (newest != null) {
            continueSave.text = withNote("Continue  ", newest.nameWithoutExtension, Tone.GREEN.dark, 14, gap = "")
            mainMenu.tone = Tone.GREY
        } else {
            mainMenu.tone = Tone.GREEN
        }
        safeModeBanner.shown = safeModePrompt
        val version = GameImport.installedVersion(launcher)
        val activeDriver = if (settings.backend == Settings.BackendChoice.ZINK_CUSTOM || settings.backend == Settings.BackendChoice.GL_CUSTOM) {
            DriverStore.find(paths, settings.customDriverId)?.name ?: settings.backend.label
        } else {
            settings.backend.label
        }
        footerLeft.text = error ?: activeDriver
        footerLeft.setTextColor(if (error != null) Factorio.ERROR else Factorio.MUTED)
        footerRight.text = version?.let { "v$it" }.orEmpty()
    }
}
