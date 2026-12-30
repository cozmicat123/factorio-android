// Adapted from MojoLauncher/MojoLauncher@803b104c (LauncherPreferenceMiscellaneousFragment.java), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.prefs

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import io.github.cozmicat123.factorio.R
import io.github.cozmicat123.factorio.core.game.GameImport
import io.github.cozmicat123.factorio.core.saves.Saves
import io.github.cozmicat123.factorio.core.system.LauncherLog
import io.github.cozmicat123.factorio.core.system.background
import io.github.cozmicat123.factorio.ui.mojo.ProgressLayout

class GamePreferenceFragment : BasePreferenceFragment() {
    private val importSavesPicker = registerForActivityResult(StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val data = result.data ?: return@registerForActivityResult
        val uris = ArrayList<Uri>()
        data.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let(uris::add)
        } ?: data.data?.let(uris::add)
        if (uris.isEmpty()) return@registerForActivityResult
        background("import-saves", { Saves.import(requireContext(), uris) }) { res ->
            if (!isAdded) return@background
            res.onSuccess { count ->
                Toast.makeText(requireContext(), "Imported $count save(s)", Toast.LENGTH_SHORT).show()
                refreshState()
            }.onFailure { err ->
                Toast.makeText(requireContext(), err.message ?: "Save import failed", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.pref_game)

        reqPref<SwitchPreferenceCompat>("fastStart").setOnPreferenceChangeListener { _, newValue ->
            val enabled = newValue as Boolean
            settings.fastStart = enabled
            if (!enabled) paths.atlasCache.delete()
            refreshState()
            true
        }
        reqPref<SwitchPreferenceCompat>("lightLoading").setOnPreferenceChangeListener { _, newValue ->
            settings.lightLoading = newValue as Boolean
            true
        }
        reqPref<SwitchPreferenceCompat>("pauseInBackground").setOnPreferenceChangeListener { _, newValue ->
            settings.pauseInBackground = newValue as Boolean
            true
        }
        reqPref<Preference>("importGame").setOnPreferenceClickListener {
            launcherActivity.pickGame()
            true
        }
        reqPref<Preference>("importSaves").setOnPreferenceClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                .putExtra(Intent.EXTRA_MIME_TYPES, Saves.MIME_TYPES.toTypedArray())
            importSavesPicker.launch(intent)
            true
        }
        reqPref<Preference>("exportSaves").setOnPreferenceClickListener {
            val saves = Saves.all(paths)
            if (saves.isEmpty()) {
                Toast.makeText(requireContext(), "No saves to export", Toast.LENGTH_SHORT).show()
                return@setOnPreferenceClickListener true
            }
            background("export-saves", { Saves.export(requireContext(), saves) }) { res ->
                if (!isAdded) return@background
                res.onSuccess { folder ->
                    Toast.makeText(requireContext(), "Exported ${saves.size} save(s) to $folder", Toast.LENGTH_LONG).show()
                }.onFailure { err ->
                    Toast.makeText(requireContext(), err.message ?: "Export failed", Toast.LENGTH_LONG).show()
                }
            }
            true
        }
        reqPref<Preference>("clearCaches").setOnPreferenceClickListener {
            if (!ProgressLayout.ensureNoOngoingTasks(requireContext())) return@setOnPreferenceClickListener true
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.preference_clear_caches_title)
                .setMessage("Delete cached shaders, ASTC textures, and atlas-cache.dat? They will rebuild on next launch.")
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    background("clear-caches", {
                        paths.shaderCache.deleteRecursively()
                        paths.astcCache.deleteRecursively()
                        paths.atlasCache.delete()
                        paths.atlasCacheNames.delete()
                        paths.ensureRuntimeDirs()
                    }) {
                        if (!isAdded) return@background
                        LauncherLog.write(paths.launcherLog, "Cleared shader, ASTC, and atlas caches")
                        Toast.makeText(requireContext(), "Caches cleared", Toast.LENGTH_SHORT).show()
                        refreshState()
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }
    }

    override fun refreshState() {
        val fastPref = reqPref<SwitchPreferenceCompat>("fastStart")
        fastPref.isChecked = settings.fastStart
        val atlasMb = paths.atlasCache.length() / 1_000_000L
        fastPref.summary = if (atlasMb > 0) {
            "${getString(R.string.preference_fast_start_summary)} ($atlasMb MB cached)"
        } else {
            getString(R.string.preference_fast_start_summary)
        }

        reqPref<SwitchPreferenceCompat>("lightLoading").isChecked = settings.lightLoading
        reqPref<SwitchPreferenceCompat>("pauseInBackground").isChecked = settings.pauseInBackground

        val ver = GameImport.installedVersion(requireContext())
        reqPref<Preference>("importGame").title = if (ver != null) {
            getString(R.string.main_update_factorio, ver)
        } else {
            getString(R.string.main_import_factorio)
        }

        val saveCount = Saves.all(paths).size
        reqPref<Preference>("exportSaves").summary = if (saveCount > 0) {
            "$saveCount save(s) ready to export to Downloads/Factorio Android."
        } else {
            "No saves found yet."
        }
    }
}
