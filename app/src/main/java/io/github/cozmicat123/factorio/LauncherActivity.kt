// Adapted from JulioFerrero/pocket-foundry@7bb35b37 (LauncherActivity.kt), GPL-3.0.
package io.github.cozmicat123.factorio

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import io.github.cozmicat123.factorio.core.drivers.DriverCatalog.Vendor
import io.github.cozmicat123.factorio.core.drivers.Gpu
import io.github.cozmicat123.factorio.core.game.GameImport
import io.github.cozmicat123.factorio.core.runtime.BootSentinel
import io.github.cozmicat123.factorio.core.runtime.FactorioNative
import io.github.cozmicat123.factorio.core.saves.Saves
import io.github.cozmicat123.factorio.core.system.LauncherLog
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.Phone
import io.github.cozmicat123.factorio.core.system.Settings
import io.github.cozmicat123.factorio.ui.kit.Backdrop
import io.github.cozmicat123.factorio.ui.kit.DialogHost
import io.github.cozmicat123.factorio.ui.kit.Dropdown
import io.github.cozmicat123.factorio.ui.kit.Factorio
import io.github.cozmicat123.factorio.ui.kit.FullScreenActivity
import io.github.cozmicat123.factorio.ui.kit.MATCH
import io.github.cozmicat123.factorio.ui.kit.MaxWidth
import io.github.cozmicat123.factorio.ui.kit.WRAP
import io.github.cozmicat123.factorio.ui.kit.add
import io.github.cozmicat123.factorio.ui.kit.onBack
import io.github.cozmicat123.factorio.ui.kit.padForCutout
import io.github.cozmicat123.factorio.ui.kit.shown
import io.github.cozmicat123.factorio.ui.screens.launcher.HomeScreen
import io.github.cozmicat123.factorio.ui.screens.launcher.ImportScreen
import io.github.cozmicat123.factorio.ui.screens.launcher.SettingsScreen
import io.github.cozmicat123.factorio.ui.screens.launcher.WelcomeScreen
import java.io.File

class LauncherActivity : FullScreenActivity() {
    private val paths by lazy { Paths(this) }
    private val settings by lazy { Settings(this) }
    val host = DialogHost(this, onClosed = { refresh() })

    private val backdrop by lazy { Backdrop(this) }
    private val welcome by lazy { WelcomeScreen(this) }
    private val importing by lazy { ImportScreen(this) }
    private val home by lazy { HomeScreen(this) }
    private val settingsScreen by lazy { SettingsScreen(this) }

    private var importingNow = false
    private var settingsOpen = false
    private var safeModePrompt = false
    private var error: String? = null
    private var onPickedDriverZip: ((Uri) -> Unit)? = null
    private var cachedVendor: Vendor? = null

    private val gamePicker = registerForActivityResult(StartActivityForResult()) { result ->
        pickedUri(result)?.let(::importGame)
    }
    private val driverPicker = registerForActivityResult(StartActivityForResult()) { result ->
        val cb = onPickedDriverZip.also { onPickedDriverZip = null }
        pickedUri(result)?.let { cb?.invoke(it) }
    }
    private val notificationPermission = registerForActivityResult(RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        paths.ensureRuntimeDirs()
        Saves.deleteInterrupted(paths)

        if (!settings.defaultsApplied) {
            val phone = Phone.of(this)
            settings.applyAutoPresets(phone.ramGb, phone.lowRam, "BC" in Gpu.textureFormats, onlyUnset = true)
            LauncherLog.write(paths.launcherLog, "Applied first-launch auto-presets (${phone.summary(Gpu.name)})")
        }

        val root = FrameLayout(this).apply {
            setBackgroundColor(Factorio.BODY)
            add(backdrop.view, MATCH, MATCH)
            add(
                FrameLayout(this@LauncherActivity).apply {
                    padForCutout()
                    add(MaxWidth(this@LauncherActivity, 620).apply { add(welcome.view, MATCH, WRAP) }, MATCH, WRAP, Gravity.CENTER, start = 24, end = 24)
                    add(MaxWidth(this@LauncherActivity, 540).apply { add(importing.view, MATCH, WRAP) }, MATCH, WRAP, Gravity.CENTER, start = 24, end = 24)
                    add(home.view, MATCH, MATCH)
                    add(MaxWidth(this@LauncherActivity, 760).apply { add(settingsScreen.view, MATCH, MATCH) }, MATCH, MATCH, Gravity.CENTER, start = 24, top = 16, end = 24, bottom = 16)
                },
                MATCH,
                MATCH,
            )
        }
        setContentView(root)
        onBack {
            when {
                Dropdown.dismissOpen() -> true
                host.isOpen -> { host.close(); true }
                settingsOpen -> { showSettings(false); true }
                importingNow -> true
                else -> false
            }
        }
        refresh()
    }

    override fun onResume() {
        super.onResume()
        if (BootSentinel.checkAfterGameExit(paths, settings)) {
            safeModePrompt = true
            error = "Factorio crashed before initializing graphics twice. Tap Safe Mode to reset graphics."
            LauncherLog.write(paths.launcherLog, "2 consecutive early crashes detected — Safe Mode offered")
        }
        refresh()
    }

    fun deviceVendor(): Vendor {
        cachedVendor?.let { return it }
        val v = Vendor.fromCode(FactorioNative.nativeClassifyGpuVendor(Gpu.renderer.orEmpty()))
        cachedVendor = v
        return v
    }

    fun showSettings(open: Boolean) {
        Dropdown.dismissOpen()
        settingsOpen = open
        refresh()
    }

    fun resetGraphicsSafeMode() {
        settings.resetGraphicsSafeMode()
        safeModePrompt = false
        error = null
        LauncherLog.write(paths.launcherLog, "Safe Mode applied: reset to Patched LTW + Low sprites")
        refresh()
    }

    fun pickGame() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
        gamePicker.launch(intent)
    }

    fun pickDriverZip(onPicked: (Uri) -> Unit) {
        onPickedDriverZip = onPicked
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
        driverPicker.launch(intent)
    }

    private fun importGame(uri: Uri) {
        importingNow = true
        settingsOpen = false
        error = null
        refresh()
        importing.start(uri) { err ->
            importingNow = false
            error = err
            refresh()
        }
    }

    fun play(save: File?) {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        error = null
        val intent = Intent(this, GameActivity::class.java).apply {
            if (save != null) putExtra(GameActivity.EXTRA_LOAD_SAVE, save.absolutePath)
        }
        startActivity(intent)
    }

    fun refresh() {
        val installed = GameImport.installedVersion(this) != null
        if (installed) backdrop.load()
        (welcome.view.parent as View).shown = !installed && !importingNow
        (importing.view.parent as View).shown = importingNow
        home.view.shown = installed && !importingNow && !settingsOpen
        (settingsScreen.view.parent as View).shown = installed && !importingNow && settingsOpen

        if (!installed && !importingNow) welcome.update(error)
        if (home.view.shown) home.update(safeModePrompt, error)
        if (settingsOpen) settingsScreen.update()
    }

    private fun pickedUri(result: ActivityResult): Uri? =
        if (result.resultCode == RESULT_OK) result.data?.data else null
}
