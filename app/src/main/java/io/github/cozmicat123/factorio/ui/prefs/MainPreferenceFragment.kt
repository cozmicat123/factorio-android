// Adapted from MojoLauncher/MojoLauncher@803b104c (LauncherPreferenceFragment.java), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.prefs

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import io.github.cozmicat123.factorio.R
import io.github.cozmicat123.factorio.core.drivers.Gpu
import io.github.cozmicat123.factorio.core.system.GITHUB
import io.github.cozmicat123.factorio.core.system.Phone
import io.github.cozmicat123.factorio.core.system.appVersion

class MainPreferenceFragment : BasePreferenceFragment() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.pref_main)

        reqPref<Preference>("notification_permission_request").setOnPreferenceClickListener {
            launcherActivity.askForNotificationPermission()
            true
        }

        reqPref<Preference>("about_licenses").apply {
            summary = "${requireContext().appVersion()} · GPL-3.0"
            setOnPreferenceClickListener {
                showAboutDialog()
                true
            }
        }
    }

    override fun refreshState() {
        if (!isAdded || view == null) return
        reqPref<Preference>("notification_permission_request").isVisible =
            !launcherActivity.hasNotificationPermission()
    }

    private fun showAboutDialog() {
        val phone = Phone.of(requireContext())
        val msg = buildString {
            append("Factorio Android ").append(requireContext().appVersion()).append("
")
            append(phone.summary(Gpu.name)).append("

")
            append("GNU GPL-3.0 · No warranty.

")
            append("Upstream components:
")
            append("• MojoLauncher, MojoSDL, mojoexec, LTW (LGPL-3.0 / zlib)
")
            append("• Mesa 26.3.2 (MIT), astc-encoder (Apache-2.0), mimalloc (MIT)
")
            append("• BionicExtras, xz (0BSD), Pocket Foundry (GPL-3.0)")
        }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.app_name)
            .setMessage(msg)
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton("GitHub") { _, _ ->
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GITHUB))) }
            }
            .show()
    }
}
