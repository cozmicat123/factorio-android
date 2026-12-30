// Adapted from MojoLauncher/MojoLauncher@803b104c (LauncherActivity.java), LGPL-3.0.
package io.github.cozmicat123.factorio

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.widget.ImageButton
import android.widget.Toast
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import io.github.cozmicat123.factorio.core.drivers.DriverCatalog.Vendor
import io.github.cozmicat123.factorio.core.drivers.DriverProbe
import io.github.cozmicat123.factorio.core.drivers.DriverStore
import io.github.cozmicat123.factorio.core.drivers.Gpu
import io.github.cozmicat123.factorio.core.game.GameImport
import io.github.cozmicat123.factorio.core.runtime.BackendPlanner
import io.github.cozmicat123.factorio.core.runtime.BootSentinel
import io.github.cozmicat123.factorio.core.runtime.FactorioNative
import io.github.cozmicat123.factorio.core.saves.Saves
import io.github.cozmicat123.factorio.core.system.LauncherLog
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.Phone
import io.github.cozmicat123.factorio.core.system.Settings
import io.github.cozmicat123.factorio.core.system.Uris
import io.github.cozmicat123.factorio.core.system.WindowInsetsHelper
import io.github.cozmicat123.factorio.core.system.background
import io.github.cozmicat123.factorio.ui.fragments.MainMenuFragment
import io.github.cozmicat123.factorio.ui.mojo.MojoHeaderView
import io.github.cozmicat123.factorio.ui.mojo.ProgressKeeper
import io.github.cozmicat123.factorio.ui.mojo.ProgressLayout
import io.github.cozmicat123.factorio.ui.prefs.BasePreferenceFragment
import io.github.cozmicat123.factorio.ui.prefs.MainPreferenceFragment
import java.io.File

class LauncherActivity : AppCompatActivity(), PreferenceFragmentCompat.OnPreferenceStartFragmentCallback {
    private val paths by lazy { Paths(this) }
    private val settings by lazy { Settings(this) }

    private lateinit var headerBar: MojoHeaderView
    private lateinit var settingsButton: ImageButton
    private lateinit var progressLayout: ProgressLayout

    var safeModePrompt: Boolean = false
        private set

    private var cachedVendor: Vendor? = null
    private var onPickedDriverZip: ((Uri) -> Unit)? = null

    private val gamePicker = registerForActivityResult(StartActivityForResult()) { result ->
        pickedUri(result)?.let(::importGame)
    }
    private val driverPicker = registerForActivityResult(StartActivityForResult()) { result ->
        val cb = onPickedDriverZip.also { onPickedDriverZip = null }
        pickedUri(result)?.let { cb?.invoke(it) }
    }
    private val notificationPermission = registerForActivityResult(RequestPermission()) { granted ->
        if (!granted) {
            Toast.makeText(this, R.string.notification_permission_toast, Toast.LENGTH_LONG).show()
        }
        refreshActiveFragment()
    }

    private val fragmentLifecycleCallback = object : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentResumed(fm: FragmentManager, f: Fragment) {
            settingsButton.setImageDrawable(
                ContextCompat.getDrawable(
                    this@LauncherActivity,
                    if (f is MainMenuFragment) R.drawable.ic_px_sliders else R.drawable.ic_px_home,
                ),
            )
            updateHeader()
        }
    }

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

        setContentView(R.layout.activity_mojo_ui)
        window.setBackgroundDrawable(null)
        applyInsets()

        headerBar = findViewById(R.id.header_bar)
        settingsButton = findViewById(R.id.setting_button)
        progressLayout = findViewById(R.id.progress_layout)

        ProgressKeeper.addTaskCountListener(progressLayout)
        progressLayout.observe(ProgressLayout.IMPORT_GAME)
        progressLayout.observe(ProgressLayout.DRIVER_INSTALL)
        progressLayout.observe(ProgressLayout.ANGLE_INSTALL)
        progressLayout.observe(ProgressLayout.DRIVER_CHECK)

        settingsButton.setOnClickListener {
            val fm = supportFragmentManager
            if (fm.isStateSaved) return@setOnClickListener
            val current = fm.findFragmentById(R.id.container_fragment)
            if (current is MainMenuFragment) {
                openFragment(MainPreferenceFragment::class.java, SETTING_FRAGMENT_TAG)
            } else {
                fm.popBackStack(null, FragmentManager.POP_BACK_STACK_INCLUSIVE)
            }
        }

        checkNotificationPermissionFirstLaunch()

        if (!probedOnStart) {
            probedOnStart = true
            background("sys-vk-probe", { DriverProbe.probeSystemZink(this) }) {
                updateHeader()
                refreshActiveFragment()
            }
        }
        updateHeader()
    }

    override fun onStart() {
        super.onStart()
        supportFragmentManager.registerFragmentLifecycleCallbacks(fragmentLifecycleCallback, true)
    }

    override fun onStop() {
        supportFragmentManager.unregisterFragmentLifecycleCallbacks(fragmentLifecycleCallback)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (BootSentinel.checkAfterGameExit(paths, settings)) {
            safeModePrompt = true
            LauncherLog.write(paths.launcherLog, "2 consecutive early crashes detected — Safe Mode offered")
            Toast.makeText(
                this,
                "Factorio exited before graphics initialized twice. Tap Safe Mode to reset graphics.",
                Toast.LENGTH_LONG,
            ).show()
        }
        updateHeader()
        refreshActiveFragment()
    }

    override fun onPostResume() {
        super.onPostResume()
        applyInsets()
    }

    override fun onDestroy() {
        progressLayout.cleanUpObservers()
        ProgressKeeper.removeTaskCountListener(progressLayout)
        super.onDestroy()
    }

    override fun onPreferenceStartFragment(
        caller: PreferenceFragmentCompat,
        pref: Preference,
    ): Boolean {
        val className = pref.fragment ?: return false
        val fragment = supportFragmentManager.fragmentFactory.instantiate(classLoader, className)
        fragment.arguments = pref.extras
        supportFragmentManager.beginTransaction()
            .setReorderingAllowed(true)
            .addToBackStack(className)
            .replace(R.id.container_fragment, fragment, className)
            .commit()
        return true
    }

    fun openFragment(fragmentClass: Class<out Fragment>, tag: String) {
        val fm = supportFragmentManager
        if (fm.isStateSaved) return
        fm.beginTransaction()
            .setReorderingAllowed(true)
            .addToBackStack(fragmentClass.name)
            .replace(R.id.container_fragment, fragmentClass, null, tag)
            .commit()
    }

    private fun applyInsets() {
        val ignoreNotch = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        WindowInsetsHelper.apply(
            this,
            fullscreen = false,
            ignoreNotch = ignoreNotch,
            barColor = ContextCompat.getColor(this, R.color.background_status_bar),
        )
    }

    fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun askForNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun checkNotificationPermissionFirstLaunch() {
        if (settings.skipNotificationPrompt || hasNotificationPermission()) return
        AlertDialog.Builder(this)
            .setTitle(R.string.notification_permission_dialog_title)
            .setMessage(R.string.notification_permission_dialog_text)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                settings.skipNotificationPrompt = true
                askForNotificationPermission()
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                settings.skipNotificationPrompt = true
            }
            .show()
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
            stockGlesHasBc = "BC" in Gpu.textureFormats,
            systemZinkSupported = settings.systemZinkProbed && settings.systemZinkCapOk,
            systemZinkReason = settings.systemZinkCapReason,
            sdkInt = Build.VERSION.SDK_INT,
        )
    }

    fun updateHeader() {
        if (!::headerBar.isInitialized) return
        val version = GameImport.installedVersion(this)
        val title = if (version != null) {
            "${getString(R.string.app_name)} · v$version"
        } else {
            getString(R.string.app_name)
        }
        val activeCustom = DriverStore.find(paths, settings.customDriverId)
        val plan = BackendPlanner.plan(deviceProfile(), settings, paths, activeCustom)
        val activeBackend = plan.customDriver?.name ?: plan.resolvedBackend.label
        val sub = listOfNotNull(activeBackend, Gpu.name).joinToString(" · ")
        headerBar.setStatus(title, sub)
    }

    fun resetGraphicsSafeMode() {
        settings.resetGraphicsSafeMode()
        safeModePrompt = false
        LauncherLog.write(paths.launcherLog, "Safe Mode applied: LTW + Low sprites")
        Toast.makeText(this, "Graphics reset to Safe Mode (LTW + Low sprites)", Toast.LENGTH_SHORT).show()
        updateHeader()
        refreshActiveFragment()
    }

    fun pickGame() {
        if (!ProgressLayout.ensureNoOngoingTasks(this)) return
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
            .putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"),
            )
        driverPicker.launch(intent)
    }

    private fun importGame(uri: Uri) {
        val fileName = Uris.displayName(this, uri) ?: "Factorio archive"
        ProgressLayout.setProgress(ProgressLayout.IMPORT_GAME, 0, "Importing $fileName…")
        background("import-game", {
            GameImport.import(this, uri) { pct ->
                ProgressLayout.setProgress(ProgressLayout.IMPORT_GAME, pct, "Importing $fileName: $pct%")
            }
        }) { res ->
            ProgressLayout.clearProgress(ProgressLayout.IMPORT_GAME)
            res.onSuccess {
                val ver = GameImport.installedVersion(this)
                LauncherLog.write(paths.launcherLog, "Imported Factorio ${ver ?: "unknown"}")
                Toast.makeText(this, "Imported Factorio ${ver.orEmpty()}", Toast.LENGTH_SHORT).show()
                updateHeader()
                refreshActiveFragment()
            }.onFailure { err ->
                val msg = err.message ?: "Import failed"
                LauncherLog.write(paths.launcherLog, "Import failed: $msg")
                AlertDialog.Builder(this)
                    .setTitle("Import failed")
                    .setMessage(msg)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        }
    }

    fun play(save: File?) {
        val intent = Intent(this, GameActivity::class.java).apply {
            if (save != null) putExtra(GameActivity.EXTRA_LOAD_SAVE, save.absolutePath)
        }
        startActivity(intent)
    }

    private fun refreshActiveFragment() {
        when (val f = supportFragmentManager.findFragmentById(R.id.container_fragment)) {
            is MainMenuFragment -> f.refreshUi()
            is BasePreferenceFragment -> f.refreshState()
        }
    }

    private fun pickedUri(result: ActivityResult): Uri? =
        if (result.resultCode == RESULT_OK) result.data?.data else null

    companion object {
        const val SETTING_FRAGMENT_TAG = "SETTINGS_FRAGMENT"
        private var probedOnStart = false
        private val DOWNLOADS: Uri = DocumentsContract.buildDocumentUri(
            "com.android.externalstorage.documents",
            "primary:Download",
        )
    }
}
