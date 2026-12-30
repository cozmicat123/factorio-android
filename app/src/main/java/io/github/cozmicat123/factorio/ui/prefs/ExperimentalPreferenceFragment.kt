// Adapted from MojoLauncher/MojoLauncher@803b104c (LauncherPreferenceExperimentalFragment.java), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.prefs

import android.os.Bundle
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import io.github.cozmicat123.factorio.R
import io.github.cozmicat123.factorio.core.drivers.DriverCatalog.Vendor
import io.github.cozmicat123.factorio.core.drivers.DriverProbe
import io.github.cozmicat123.factorio.core.drivers.DriverStore
import io.github.cozmicat123.factorio.core.runtime.BackendPlanner

class ExperimentalPreferenceFragment : BasePreferenceFragment() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.pref_experimental)

        reqPref<SwitchPreferenceCompat>("bigCoreAffinity").setOnPreferenceChangeListener { _, newValue ->
            settings.bigCoreAffinity = newValue as Boolean
            true
        }
        reqPref<SwitchPreferenceCompat>("freedrenoSysmem").setOnPreferenceChangeListener { _, newValue ->
            settings.freedrenoSysmem = newValue as Boolean
            true
        }
        reqPref<SwitchPreferenceCompat>("ubwcWorkaround").setOnPreferenceChangeListener { _, newValue ->
            settings.freedrenoUbwcFix = newValue as Boolean
            true
        }
        reqPref<SwitchPreferenceCompat>("useQglConfig").setOnPreferenceChangeListener { _, newValue ->
            settings.useQglConfig = newValue as Boolean
            true
        }
        reqPref<Preference>("driverEnvOptions").setOnPreferenceClickListener {
            editActiveDriverEnv()
            true
        }
        reqPref<SwitchPreferenceCompat>("detailedLogs").setOnPreferenceChangeListener { _, newValue ->
            settings.detailedLogs = newValue as Boolean
            true
        }
    }

    override fun refreshState() {
        if (!isAdded || view == null) return
        val profile = launcherActivity.deviceProfile()
        val isAdreno = profile.vendor == Vendor.ADRENO
        val activeCustom = DriverStore.find(paths, settings.customDriverId)
        val plan = BackendPlanner.plan(profile, settings, paths, activeCustom)

        reqPref<SwitchPreferenceCompat>("bigCoreAffinity").isChecked = settings.bigCoreAffinity

        reqPref<SwitchPreferenceCompat>("freedrenoSysmem").apply {
            isVisible = isAdreno
            isChecked = settings.freedrenoSysmem
        }
        reqPref<SwitchPreferenceCompat>("ubwcWorkaround").apply {
            isVisible = isAdreno
            isChecked = settings.freedrenoUbwcFix
        }
        reqPref<SwitchPreferenceCompat>("useQglConfig").apply {
            isVisible = plan.customDriver?.isQualcommProprietary == true
            isChecked = settings.useQglConfig
            summary = if (paths.qglConfig.isFile) {
                getString(R.string.preference_qgl_config_summary)
            } else {
                "Put qgl_config.txt in app files to enable"
            }
        }

        val key = DriverProbe.driverKey(plan.resolvedBackend, plan.customDriver?.id)
        val opts = settings.driverOptions(key)
        reqPref<Preference>("driverEnvOptions").summary = if (opts.isNotBlank()) {
            "${plan.customDriver?.name ?: plan.resolvedBackend.label}: $opts"
        } else {
            getString(R.string.preference_driver_env_summary)
        }

        reqPref<SwitchPreferenceCompat>("detailedLogs").isChecked = settings.detailedLogs
    }

    private fun editActiveDriverEnv() {
        val profile = launcherActivity.deviceProfile()
        val custom = DriverStore.find(paths, settings.customDriverId)
        val plan = BackendPlanner.plan(profile, settings, paths, custom)
        val key = DriverProbe.driverKey(plan.resolvedBackend, plan.customDriver?.id)
        val label = plan.customDriver?.name ?: plan.resolvedBackend.label

        val input = EditText(requireContext()).apply {
            setSingleLine(true)
            hint = "KEY=value …"
            setText(settings.driverOptions(key))
        }
        AlertDialog.Builder(requireContext())
            .setTitle("$label env options")
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                settings.setDriverOptions(key, input.text.toString())
                refreshState()
            }
            .setNeutralButton("Clear") { _, _ ->
                settings.setDriverOptions(key, "")
                refreshState()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
