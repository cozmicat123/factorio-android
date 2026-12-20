// Adapted from JulioFerrero/pocket-foundry@7bb35b37 (WelcomeScreen.kt), GPL-3.0.
package io.github.cozmicat123.factorio.ui.screens.launcher

import android.net.Uri
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import io.github.cozmicat123.factorio.LauncherActivity
import io.github.cozmicat123.factorio.core.drivers.Gpu
import io.github.cozmicat123.factorio.core.game.GameImport
import io.github.cozmicat123.factorio.core.system.LauncherLog
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.TAG
import io.github.cozmicat123.factorio.core.system.Uris
import io.github.cozmicat123.factorio.core.system.background
import io.github.cozmicat123.factorio.ui.kit.Arrow
import io.github.cozmicat123.factorio.ui.kit.BUTTON_HEIGHT
import io.github.cozmicat123.factorio.ui.kit.Factorio
import io.github.cozmicat123.factorio.ui.kit.GuiSprites
import io.github.cozmicat123.factorio.ui.kit.Progress
import io.github.cozmicat123.factorio.ui.kit.Tone
import io.github.cozmicat123.factorio.ui.kit.add
import io.github.cozmicat123.factorio.ui.kit.button
import io.github.cozmicat123.factorio.ui.kit.capped
import io.github.cozmicat123.factorio.ui.kit.label
import io.github.cozmicat123.factorio.ui.kit.link
import io.github.cozmicat123.factorio.ui.kit.message
import io.github.cozmicat123.factorio.ui.kit.panel
import io.github.cozmicat123.factorio.ui.kit.row
import io.github.cozmicat123.factorio.ui.kit.shown
import io.github.cozmicat123.factorio.ui.kit.spacer
import io.github.cozmicat123.factorio.ui.screens.drivers.DriverDialog

class WelcomeScreen(private val launcher: LauncherActivity) {
    private val error = label(launcher, "", 14f, Factorio.ERROR).capped(3)
    private val gpuNote = label(launcher, "", 14f, Factorio.MUTED)
    private val importButton = button(launcher, "Import Factorio", Tone.GREEN, Arrow.RIGHT, onClick = launcher::pickGame)

    val view: View = panel(launcher, "Factorio Android") {
        val download = row(launcher, Gravity.TOP) {
            add(label(launcher, "The Linux arm64 .tar.xz from ", 14f, Factorio.MUTED))
            add(link(launcher, "factorio.com", "https://factorio.com/download"))
        }
        message("Your own Factorio, running on this phone.", null, download, gpuNote, error)
        add(row(launcher) {
            add(button(launcher, "Driver", size = 15f) { DriverDialog(launcher).show() }, height = BUTTON_HEIGHT)
            add(button(launcher, "Logs", size = 15f) { LogActivity.open(launcher) }, height = BUTTON_HEIGHT, start = 4)
            spacer()
            add(importButton, height = BUTTON_HEIGHT, start = 12)
        })
    }

    fun update(error: String?) {
        val gpu = Gpu.name
        gpuNote.text = if (gpu != null) "$gpu · ${Gpu.textureFormats.joinToString("/").ifEmpty { "GLES 3" }}" else ""
        gpuNote.shown = gpuNote.text.isNotEmpty()
        this.error.text = error
        this.error.shown = error != null
    }
}

class ImportScreen(private val launcher: LauncherActivity, private val onProgress: (Int) -> Unit) {
    private val progress = Progress(launcher).apply { text.ellipsize = TextUtils.TruncateAt.MIDDLE }
    private var file = ""

    val view: View = panel(launcher, "Importing Factorio") { add(progress.view) }

    fun start(uri: Uri, onFinished: (error: String?) -> Unit) {
        val paths = Paths(launcher)
        file = Uris.displayName(launcher, uri) ?: "Factorio"
        LauncherLog.write(paths.launcherLog, "Starting import of $file")
        show(0)
        background("import", {
            GameImport.import(launcher, uri) { percent ->
                launcher.runOnUiThread { show(percent) }
            }
        }) { result ->
            val failure = result.exceptionOrNull()
            if (failure != null) {
                Log.w(TAG, "Import failed", failure)
                LauncherLog.write(paths.launcherLog, "Import failed: ${failure.message}")
                return@background onFinished(failure.message ?: "The import failed.")
            }
            LauncherLog.write(paths.launcherLog, "Import complete: ${GameImport.installedVersion(launcher) ?: "ok"}")
            GuiSprites.reload()
            show(100)
            view.postDelayed({ onFinished(null) }, 1200)
        }
    }

    private fun show(value: Int) {
        progress.show(file, value / 100f)
        onProgress(value)
    }
}
