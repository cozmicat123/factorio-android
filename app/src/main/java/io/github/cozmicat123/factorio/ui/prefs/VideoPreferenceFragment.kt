// Adapted from MojoLauncher/MojoLauncher@803b104c (LauncherPreferenceVideoFragment.java), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.prefs

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import io.github.cozmicat123.factorio.R
import io.github.cozmicat123.factorio.core.drivers.AngleStore
import io.github.cozmicat123.factorio.core.drivers.DriverCatalog.Vendor
import io.github.cozmicat123.factorio.core.drivers.DriverProbe
import io.github.cozmicat123.factorio.core.drivers.DriverStore
import io.github.cozmicat123.factorio.core.drivers.DriverStore.DriverKind
import io.github.cozmicat123.factorio.core.runtime.BackendPlanner
import io.github.cozmicat123.factorio.core.system.DisplaySize
import io.github.cozmicat123.factorio.core.system.LauncherLog
import io.github.cozmicat123.factorio.core.system.Phone
import io.github.cozmicat123.factorio.core.system.Settings
import io.github.cozmicat123.factorio.core.system.Settings.BackendChoice
import io.github.cozmicat123.factorio.core.system.Settings.SpriteQuality
import io.github.cozmicat123.factorio.core.system.WindowInsetsHelper
import io.github.cozmicat123.factorio.core.system.background
import io.github.cozmicat123.factorio.ui.drivers.DriverConfigDialog
import io.github.cozmicat123.factorio.ui.mojo.CustomSeekBarPreference
import io.github.cozmicat123.factorio.ui.mojo.ProgressLayout

class VideoPreferenceFragment : BasePreferenceFragment() {
    private var driverDialog: DriverConfigDialog? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.pref_video)

        reqPref<ListPreference>("renderer").setOnPreferenceChangeListener { _, newValue ->
            applyRendererSelection(newValue.toString())
            refreshState()
            launcherActivity.updateHeader()
            true
        }

        reqPref<Preference>("manageDrivers").setOnPreferenceClickListener {
            openDriverDialog()
            true
        }

        reqPref<SwitchPreferenceCompat>("zinkPreferSystemDriver").setOnPreferenceChangeListener { _, newValue ->
            val useSystem = newValue as Boolean
            if (useSystem) {
                settings.backend = BackendChoice.ZINK_SYSTEM
            } else {
                val vk = compatibleDrivers(DriverKind.VULKAN).firstOrNull()
                if (vk != null) {
                    settings.backend = BackendChoice.ZINK_CUSTOM
                    settings.customDriverId = vk.id
                }
            }
            refreshState()
            launcherActivity.updateHeader()
            true
        }

        reqPref<SwitchPreferenceCompat>("use_angle").setOnPreferenceChangeListener { _, newValue ->
            settings.useAngle = newValue as Boolean
            refreshState()
            true
        }

        reqPref<Preference>("download_angle").setOnPreferenceClickListener {
            if (AngleStore.hasExternalAngle(paths)) {
                AngleStore.removeExternal(paths)
                if (!AngleStore.hasSystemAngle()) settings.useAngle = false
                Toast.makeText(requireContext(), "Removed downloaded ANGLE", Toast.LENGTH_SHORT).show()
                refreshState()
            } else {
                downloadAngle()
            }
            true
        }

        reqPref<CustomSeekBarPreference>("resolutionRatio").apply {
            setSuffix(" %")
            setOnPreferenceChangeListener { _, newValue ->
                val v = (newValue as Int).coerceIn(50, 100)
                settings.resolutionScale = v
                updateResolutionSummary(this, v)
                true
            }
        }

        reqPref<ListPreference>("spriteQuality").setOnPreferenceChangeListener { pref, newValue ->
            settings.spriteQuality = Settings.choiceOf(newValue.toString(), SpriteQuality.HIGH)
            pref.summary = settings.spriteQuality.label
            true
        }

        reqPref<SwitchPreferenceCompat>("lightGraphics").setOnPreferenceChangeListener { _, newValue ->
            settings.lightGraphics = newValue as Boolean
            true
        }

        reqPref<SwitchPreferenceCompat>("astcCache").setOnPreferenceChangeListener { _, newValue ->
            settings.astcCache = newValue as Boolean
            true
        }

        reqPref<SwitchPreferenceCompat>("ignoreNotch").setOnPreferenceChangeListener { _, newValue ->
            settings.ignoreNotch = newValue as Boolean
            true
        }

        reqPref<SwitchPreferenceCompat>("sustainedPerformance").setOnPreferenceChangeListener { _, newValue ->
            settings.sustainedPerformance = newValue as Boolean
            true
        }

        reqPref<Preference>("runDriverCheck").setOnPreferenceClickListener {
            runActiveDriverCheck()
            true
        }

        reqPref<Preference>("applyRecommended").setOnPreferenceClickListener {
            applyRecommendedSettings()
            true
        }
    }

    override fun refreshState() {
        val profile = launcherActivity.deviceProfile()
        val vkDrivers = compatibleDrivers(DriverKind.VULKAN)
        val glDrivers = compatibleDrivers(DriverKind.OPENGL)
        val activeCustom = DriverStore.find(paths, settings.customDriverId)
        val plan = BackendPlanner.plan(profile, settings, paths, activeCustom)

        val ids = ArrayList<String>()
        val labels = ArrayList<String>()
        if (profile.vendor == Vendor.ADRENO && profile.hasKgsl) {
            ids += RENDERER_KGSL
            labels += "Freedreno (KGSL)"
        }
        val canZink = profile.hasVulkan11 && (profile.systemZinkSupported || vkDrivers.isNotEmpty())
        if (canZink) {
            ids += RENDERER_ZINK
            labels += "Zink (Vulkan)"
        }
        for (drv in glDrivers) {
            ids += "$RENDERER_GL_PREFIX${drv.id}"
            labels += "${drv.name} (OpenGL)"
        }
        ids += RENDERER_LTW
        labels += "LTW (OpenGL ES 3)"

        val currentRendererId = when (plan.resolvedBackend) {
            BackendChoice.FREEDRENO_KGSL -> RENDERER_KGSL
            BackendChoice.ZINK_CUSTOM, BackendChoice.ZINK_SYSTEM -> RENDERER_ZINK
            BackendChoice.GL_CUSTOM -> plan.customDriver?.let { "$RENDERER_GL_PREFIX${it.id}" } ?: RENDERER_LTW
            BackendChoice.LTW_NATIVE -> RENDERER_LTW
        }

        reqPref<ListPreference>("renderer").apply {
            entries = labels.toTypedArray()
            entryValues = ids.toTypedArray()
            value = currentRendererId
            summary = labels.getOrNull(ids.indexOf(currentRendererId)) ?: plan.resolvedBackend.label
        }

        reqPref<Preference>("manageDrivers").apply {
            summary = when {
                plan.customDriver != null -> plan.customDriver.name
                vkDrivers.isNotEmpty() || glDrivers.isNotEmpty() -> "${vkDrivers.size + glDrivers.size} installed"
                else -> getString(R.string.driver_config_pref_subtitle)
            }
        }

        val sysVkSwitch = reqPref<SwitchPreferenceCompat>("zinkPreferSystemDriver")
        val showSysVk = profile.hasVulkan11 && profile.systemZinkSupported &&
            (plan.resolvedBackend == BackendChoice.ZINK_SYSTEM || plan.resolvedBackend == BackendChoice.ZINK_CUSTOM)
        sysVkSwitch.isVisible = showSysVk
        if (showSysVk) {
            sysVkSwitch.isChecked = plan.resolvedBackend == BackendChoice.ZINK_SYSTEM
            sysVkSwitch.isEnabled = vkDrivers.isNotEmpty()
        }

        val angleEligible = plan.useGlesRoute && BackendPlanner.canUseAngle(profile)
        val hasSysAngle = AngleStore.hasSystemAngle()
        val hasExtAngle = AngleStore.hasExternalAngle(paths)
        val hasAnyAngle = hasExtAngle || hasSysAngle

        val angleSwitch = reqPref<SwitchPreferenceCompat>("use_angle")
        angleSwitch.isVisible = angleEligible && hasAnyAngle
        if (angleSwitch.isVisible) {
            angleSwitch.isChecked = settings.useAngle
            angleSwitch.summary = if (hasExtAngle) {
                "Using downloaded ANGLE (arm64-v8a) under LTW."
            } else {
                "Using system ANGLE (/system/lib64) under LTW."
            }
        }

        val dlAngle = reqPref<Preference>("download_angle")
        dlAngle.isVisible = angleEligible && (!hasAnyAngle || hasExtAngle)
        if (dlAngle.isVisible) {
            if (hasExtAngle) {
                dlAngle.setTitle(R.string.preference_remove_angle_title)
                dlAngle.setSummary(R.string.preference_remove_angle_description)
            } else {
                dlAngle.setTitle(R.string.preference_download_angle_title)
                dlAngle.setSummary(R.string.preference_download_angle_description)
            }
        }

        val resPref = reqPref<CustomSeekBarPreference>("resolutionRatio")
        resPref.value = settings.resolutionScale.coerceIn(50, 100)
        updateResolutionSummary(resPref, settings.resolutionScale)

        reqPref<ListPreference>("spriteQuality").apply {
            value = settings.spriteQuality.id
            summary = settings.spriteQuality.label
        }
        reqPref<SwitchPreferenceCompat>("lightGraphics").isChecked = settings.lightGraphics

        reqPref<SwitchPreferenceCompat>("astcCache").apply {
            isVisible = !plan.hasNativeBc
            isChecked = settings.astcCache
        }
        reqPref<SwitchPreferenceCompat>("ignoreNotch").apply {
            isVisible = WindowInsetsHelper.hasNotch(requireActivity())
            isChecked = settings.ignoreNotch
        }
        reqPref<SwitchPreferenceCompat>("sustainedPerformance").isChecked = settings.sustainedPerformance

        val key = DriverProbe.driverKey(plan.resolvedBackend, plan.customDriver?.id)
        val rec = DriverProbe.readRecord(settings, key)
        reqPref<Preference>("runDriverCheck").summary = if (rec != null) {
            listOfNotNull(rec.brief, rec.speedSummary().takeIf { it.isNotBlank() }).joinToString(" · ")
        } else {
            getString(R.string.preference_driver_check_summary)
        }
    }

    private fun updateResolutionSummary(pref: CustomSeekBarPreference, scale: Int) {
        val (w, h) = DisplaySize.scaled(requireContext(), scale)
        pref.summary = "$w × $h ($scale%)"
    }

    private fun compatibleDrivers(kind: DriverKind): List<DriverStore.InstalledDriver> {
        val vendor = launcherActivity.deviceVendor()
        return DriverStore.list(paths).filter {
            it.kind == kind && (it.vendor == Vendor.UNKNOWN || it.vendor == vendor)
        }
    }

    private fun applyRendererSelection(id: String) {
        when {
            id == RENDERER_KGSL -> settings.backend = BackendChoice.FREEDRENO_KGSL
            id == RENDERER_LTW -> settings.backend = BackendChoice.LTW_NATIVE
            id == RENDERER_ZINK -> {
                val profile = launcherActivity.deviceProfile()
                val vk = DriverStore.find(paths, settings.customDriverId)?.takeIf { it.kind == DriverKind.VULKAN }
                    ?: compatibleDrivers(DriverKind.VULKAN).firstOrNull()
                if (vk != null) {
                    settings.backend = BackendChoice.ZINK_CUSTOM
                    settings.customDriverId = vk.id
                } else if (profile.systemZinkSupported) {
                    settings.backend = BackendChoice.ZINK_SYSTEM
                }
            }
            id.startsWith(RENDERER_GL_PREFIX) -> {
                settings.backend = BackendChoice.GL_CUSTOM
                settings.customDriverId = id.removePrefix(RENDERER_GL_PREFIX)
            }
        }
    }

    private fun openDriverDialog() {
        val dlg = driverDialog ?: DriverConfigDialog(launcherActivity) {
            refreshState()
            launcherActivity.updateHeader()
        }.also {
            it.prepare(requireContext(), null)
            it.onDismiss {
                refreshState()
                launcherActivity.updateHeader()
            }
            driverDialog = it
        }
        dlg.show()
    }

    private fun downloadAngle() {
        if (!ProgressLayout.ensureNoOngoingTasks(requireContext())) return
        ProgressLayout.setProgress(ProgressLayout.ANGLE_INSTALL, 0, "Downloading ANGLE…")
        background("dl-angle", {
            AngleStore.downloadAndInstall(paths) { pct ->
                ProgressLayout.setProgress(ProgressLayout.ANGLE_INSTALL, pct, "Downloading ANGLE: $pct%")
            }
        }) { res ->
            ProgressLayout.clearProgress(ProgressLayout.ANGLE_INSTALL)
            res.onSuccess {
                settings.useAngle = true
                LauncherLog.write(paths.launcherLog, "Downloaded and enabled arm64 ANGLE")
                Toast.makeText(requireContext(), "ANGLE installed and enabled", Toast.LENGTH_SHORT).show()
                if (isAdded) refreshState()
            }.onFailure { err ->
                if (isAdded) Toast.makeText(requireContext(), err.message ?: "ANGLE download failed", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun runActiveDriverCheck() {
        if (!ProgressLayout.ensureNoOngoingTasks(requireContext())) return
        val profile = launcherActivity.deviceProfile()
        val custom = DriverStore.find(paths, settings.customDriverId)
        val plan = BackendPlanner.plan(profile, settings, paths, custom)
        val label = plan.customDriver?.name ?: plan.resolvedBackend.label
        ProgressLayout.setProgress(ProgressLayout.DRIVER_CHECK, 0, "Testing $label…")
        background("check-active", {
            DriverProbe.runFullCheck(requireContext(), plan.resolvedBackend, plan.customDriver) { step, frac ->
                ProgressLayout.setProgress(ProgressLayout.DRIVER_CHECK, (frac * 100).toInt(), "$label: $step")
            }
        }) { res ->
            ProgressLayout.clearProgress(ProgressLayout.DRIVER_CHECK)
            if (isAdded) refreshState()
            res.onSuccess { rec ->
                if (!isAdded) return@onSuccess
                val msg = buildString {
                    append("Status: ").append(rec.brief)
                    if (rec.renderer.isNotBlank()) append("\nRenderer: ").append(rec.renderer)
                    if (rec.memoryTotalMb > 0) append("\nGPU Memory: ").append(rec.memoryAvailMb).append(" / ").append(rec.memoryTotalMb).append(" MB")
                    if (rec.atlasesOk != null) append("\nCompressed Atlases: ").append(if (rec.atlasesOk) "OK" else "Failed")
                    if (rec.speed.isNotEmpty()) append("\nSpeed: ").append(rec.speedSummary())
                    if (rec.gated && rec.gatedReason.isNotBlank()) append("\nReason: ").append(rec.gatedReason)
                }
                AlertDialog.Builder(requireContext())
                    .setTitle("Check: $label")
                    .setMessage(msg)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }.onFailure { err ->
                if (isAdded) Toast.makeText(requireContext(), err.message ?: "Check failed", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun applyRecommendedSettings() {
        val phone = Phone.of(requireContext())
        val (nw, nh) = DisplaySize.nativeLandscape(requireContext())
        val rec = DriverProbe.recommend(
            profile = launcherActivity.deviceProfile(),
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
        refreshState()
        launcherActivity.updateHeader()
        val src = if (rec.fromSpeedTest) "from benchmark" else "from device profile"
        Toast.makeText(
            requireContext(),
            "Applied ${rec.backend.label}, ${rec.resolutionScale}%, ${rec.spriteQuality.label} ($src)",
            Toast.LENGTH_LONG,
        ).show()
    }

    companion object {
        const val TAG = "VideoPreferenceFragment"
        private const val RENDERER_KGSL = "kgsl"
        private const val RENDERER_ZINK = "zink"
        private const val RENDERER_LTW = "ltw"
        private const val RENDERER_GL_PREFIX = "gl:"
    }
}
