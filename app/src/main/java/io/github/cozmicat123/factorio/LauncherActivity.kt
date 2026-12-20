// Adapted from JulioFerrero/pocket-foundry@7bb35b37 (LauncherActivity.kt), GPL-3.0.
package io.github.cozmicat123.factorio

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import io.github.cozmicat123.factorio.core.drivers.DriverCatalog.Vendor
import io.github.cozmicat123.factorio.core.drivers.DriverProbe
import io.github.cozmicat123.factorio.core.drivers.Gpu
import io.github.cozmicat123.factorio.core.game.GameImport
import io.github.cozmicat123.factorio.core.runtime.BackendPlanner
import io.github.cozmicat123.factorio.core.runtime.BootSentinel
import io.github.cozmicat123.factorio.core.runtime.FactorioNative
import io.github.cozmicat123.factorio.core.runtime.GLESProvider
import io.github.cozmicat123.factorio.core.saves.Saves
import io.github.cozmicat123.factorio.core.system.LauncherLog
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.Phone
import io.github.cozmicat123.factorio.core.system.Settings
import io.github.cozmicat123.factorio.core.system.background
import io.github.cozmicat123.factorio.ui.kit.DialogHost
import io.github.cozmicat123.factorio.ui.kit.Dropdown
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
import io.github.cozmicat123.factorio.ui.stage.Stage
import java.io.File

class LauncherActivity : FullScreenActivity() {
    private val paths by lazy { Paths(this) }
    private val settings by lazy { Settings(this) }
    val host = DialogHost(this, onClosed = { refresh() })

    private val stageHolder by lazy { FrameLayout(this) }
    private var stage: Stage? = null
    private val welcome by lazy { WelcomeScreen(this) }
    private val importing by lazy { ImportScreen(this) { stage?.progress(it) } }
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
            val defaultBackend = BackendPlanner.defaultBackendFor(deviceProfile())
            settings.applyAutoPresets(phone.ramGb, phone.lowRam, "BC" in Gpu.textureFormats, defaultBackend, onlyUnset = true)
            LauncherLog.write(paths.launcherLog, "Initialized defaults: ${defaultBackend.label} (${phone.summary(Gpu.name)})")
        }

        val overlay = FrameLayout(this).apply {
            padForCutout()
            add(welcome.view, 460, WRAP, Gravity.CENTER)
            add(importing.view, 560, WRAP, Gravity.CENTER)
            add(home.view, MATCH, MATCH)
            add(
                MaxWidth(this@LauncherActivity, SETTINGS_WIDTH).apply { add(settingsScreen.view, MATCH, MATCH) },
                MATCH,
                MATCH,
                Gravity.CENTER,
                start = 24,
                top = 16,
                end = 24,
                bottom = 16,
            )
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Stage.BACKGROUND)
            add(stageHolder, MATCH, MATCH)
            add(overlay, MATCH, MATCH)
        })
        onBack {
            when {
                Dropdown.dismissOpen() -> true
                host.isOpen -> { host.close(); true }
                settingsOpen -> { showSettings(false); true }
                importingNow -> true
                else -> false
            }
        }
        if (!probedOnStart) {
            probedOnStart = true
            background("sys-vk-probe", { DriverProbe.probeSystemZink(this) }) { refresh() }
        }
        refresh()
    }

    override fun onStart() {
        super.onStart()
        if (stage == null) {
            stage = Stage(this, paths).also { stageHolder.add(it) }
            refresh()
        }
    }

    override fun onStop() {
        stage?.let {
            stageHolder.removeView(it)
            it.release()
        }
        stage = null
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        stage?.resume()
        if (BootSentinel.checkAfterGameExit(paths, settings)) {
            safeModePrompt = true
            error = "Factorio exited before initializing graphics twice. Use Safe Mode to reset graphics."
            LauncherLog.write(paths.launcherLog, "2 consecutive early crashes detected — Safe Mode offered")
        }
        refresh()
    }

    override fun onPause() {
        stage?.pause()
        super.onPause()
    }

    fun deviceVendor(): Vendor {
        cachedVendor?.let { return it }
        val v = Vendor.fromCode(FactorioNative.nativeClassifyGpuVendor(Gpu.renderer.orEmpty()))
        cachedVendor = v
        return v
    }

    fun deviceProfile(): BackendPlanner.DeviceProfile {
        val renderer = Gpu.renderer.orEmpty()
        return BackendPlanner.DeviceProfile(
            vendor = deviceVendor(),
            renderer = renderer,
            hasKgsl = File("/dev/kgsl-3d0").canRead(),
            hasVulkan11 = Gpu.hasVulkan(this),
            hasSystemAngle = GLESProvider.hasSystemAngle(),
            stockGlesIsAngle = renderer.startsWith("ANGLE ("),
            stockGlesHasBc = "BC" in Gpu.textureFormats,
            systemZinkSupported = settings.systemZinkProbed && settings.systemZinkCapOk,
            systemZinkReason = settings.systemZinkCapReason,
            sdkInt = Build.VERSION.SDK_INT,
        )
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
        LauncherLog.write(paths.launcherLog, "Safe Mode applied: OpenGL ES (LTW) + Low sprites")
        refresh()
    }

    fun pickGame() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(DocumentsContract.EXTRA_INITIAL_URI, DOWNLOADS)
        gamePicker.launch(intent)
    }

    fun pickDriverZip(onPicked: (Uri) -> Unit) {
        onPickedDriverZip = onPicked
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(DocumentsContract.EXTRA_INITIAL_URI, DOWNLOADS)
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
        welcome.view.shown = !installed && !importingNow
        importing.view.shown = importingNow
        home.view.shown = installed && !importingNow && !settingsOpen
        (settingsScreen.view.parent as View).shown = installed && !importingNow && settingsOpen

        when {
            importingNow -> stage?.show(Stage.Scene.IMPORT)
            !installed -> stage?.show(Stage.Scene.WELCOME)
            settingsOpen -> stage?.show(Stage.Scene.FACTORY, dim = 0.55f)
            else -> stage?.show(Stage.Scene.FACTORY, dim = 0.75f)
        }

        if (!installed && !importingNow) welcome.update(error ?: GameImport.installedRefusal(this))
        if (home.view.shown) home.update(safeModePrompt, error)
        if (settingsOpen) settingsScreen.update()
    }

    private fun pickedUri(result: ActivityResult): Uri? =
        if (result.resultCode == RESULT_OK) result.data?.data else null

    private companion object {
        const val SETTINGS_WIDTH = 660
        var probedOnStart = false
        val DOWNLOADS: Uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download")
    }
}
