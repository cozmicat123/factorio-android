// Adapted from MojoLauncher/MojoLauncher@803b104c (MainMenuFragment.java), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.fragments

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import androidx.fragment.app.Fragment
import io.github.cozmicat123.factorio.LauncherActivity
import io.github.cozmicat123.factorio.R
import io.github.cozmicat123.factorio.core.game.GameImport
import io.github.cozmicat123.factorio.core.saves.GameFilesProvider
import io.github.cozmicat123.factorio.core.saves.Saves
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.Settings
import io.github.cozmicat123.factorio.ui.LogActivity
import io.github.cozmicat123.factorio.ui.mojo.ProgressLayout
import io.github.cozmicat123.factorio.ui.mojo.SaveSpinner
import io.github.cozmicat123.factorio.ui.prefs.VideoPreferenceFragment

class MainMenuFragment : Fragment(R.layout.fragment_launcher) {
    private lateinit var safeModeBtn: Button
    private lateinit var logsBtn: Button
    private lateinit var filesBtn: Button
    private lateinit var saveSpinner: SaveSpinner
    private lateinit var quickVideoBtn: ImageButton
    private lateinit var playBtn: Button

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        safeModeBtn = view.findViewById(R.id.safe_mode_button)
        logsBtn = view.findViewById(R.id.view_logs_button)
        filesBtn = view.findViewById(R.id.open_files_button)
        saveSpinner = view.findViewById(R.id.mc_version_spinner)
        quickVideoBtn = view.findViewById(R.id.edit_profile_button)
        playBtn = view.findViewById(R.id.play_button)

        val launcher = requireActivity() as LauncherActivity
        val settings = Settings(requireContext())

        safeModeBtn.setOnClickListener { launcher.resetGraphicsSafeMode() }
        logsBtn.setOnClickListener { LogActivity.open(requireContext()) }
        filesBtn.setOnClickListener { GameFilesProvider.open(requireActivity()) }
        quickVideoBtn.setOnClickListener {
            launcher.openFragment(VideoPreferenceFragment::class.java, VideoPreferenceFragment.TAG)
        }
        saveSpinner.setOnTargetSelectedListener { target ->
            settings.selectedSave = target.saveFile?.absolutePath.orEmpty()
        }
        saveSpinner.setOnImportRequestedListener { launcher.pickGame() }
        playBtn.setOnClickListener {
            if (!ProgressLayout.ensureNoOngoingTasks(requireContext())) return@setOnClickListener
            val installed = GameImport.installedVersion(requireContext()) != null
            if (!installed) {
                launcher.pickGame()
            } else {
                launcher.play(saveSpinner.selectedTarget()?.saveFile)
            }
        }
        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    fun refreshUi() {
        if (!isAdded || view == null) return
        val launcher = requireActivity() as LauncherActivity
        val paths = Paths(requireContext())
        val settings = Settings(requireContext())
        val installed = GameImport.installedVersion(requireContext()) != null

        safeModeBtn.visibility = if (launcher.safeModePrompt) View.VISIBLE else View.GONE
        playBtn.setText(if (installed) R.string.main_play else R.string.main_import_button)
        saveSpinner.bind(installed, Saves.all(paths), settings.selectedSave)
    }

    companion object {
        const val TAG = "MainMenuFragment"
    }
}
