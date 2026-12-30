// Adapted from MojoLauncher/MojoLauncher@803b104c (LauncherPreferenceFragment.java), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.prefs

import android.os.Bundle
import android.view.View
import androidx.core.content.ContextCompat
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import io.github.cozmicat123.factorio.LauncherActivity
import io.github.cozmicat123.factorio.R
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.Settings

abstract class BasePreferenceFragment : PreferenceFragmentCompat() {
    protected val launcherActivity: LauncherActivity
        get() = requireActivity() as LauncherActivity
    protected val paths: Paths
        get() = Paths(requireContext())
    protected val settings: Settings
        get() = Settings(requireContext())

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.background_app))
        super.onViewCreated(view, savedInstanceState)
    }

    protected fun <T : Preference> reqPref(key: String): T =
        findPreference(key) ?: throw IllegalStateException("Preference '$key' is missing")

    open fun refreshState() {}

    override fun onResume() {
        super.onResume()
        refreshState()
    }
}
