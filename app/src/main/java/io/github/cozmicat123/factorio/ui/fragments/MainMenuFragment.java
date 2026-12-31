// Copied & adapted from MojoLauncher/MojoLauncher@803b104c (MainMenuFragment.java), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.fragments;

import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.ImageButton;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import io.github.cozmicat123.factorio.LauncherActivity;
import io.github.cozmicat123.factorio.R;
import io.github.cozmicat123.factorio.core.game.GameImport;
import io.github.cozmicat123.factorio.core.saves.GameFilesProvider;
import io.github.cozmicat123.factorio.core.saves.Saves;
import io.github.cozmicat123.factorio.core.system.Paths;
import io.github.cozmicat123.factorio.core.system.Settings;
import io.github.cozmicat123.factorio.ui.LogActivity;
import io.github.cozmicat123.factorio.ui.mojo.ProgressLayout;
import io.github.cozmicat123.factorio.ui.mojo.SaveAdapter;
import io.github.cozmicat123.factorio.ui.mojo.SaveSpinner;
import io.github.cozmicat123.factorio.ui.prefs.LauncherPreferenceVideoFragment;

public class MainMenuFragment extends Fragment {
    public static final String TAG = "MainMenuFragment";

    private Button mSafeModeButton;
    private Button mPlayButton;
    private SaveSpinner mSaveSpinner;

    public MainMenuFragment() {
        super(R.layout.fragment_launcher);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        mSafeModeButton = view.findViewById(R.id.safe_mode_button);
        Button mViewLogsButton = view.findViewById(R.id.view_logs_button);
        Button mOpenDirectoryButton = view.findViewById(R.id.open_files_button);
        ImageButton mEditProfileButton = view.findViewById(R.id.edit_profile_button);
        mPlayButton = view.findViewById(R.id.play_button);
        mSaveSpinner = view.findViewById(R.id.mc_version_spinner);

        LauncherActivity launcher = (LauncherActivity) requireActivity();
        Settings settings = new Settings(requireContext());

        mSafeModeButton.setOnClickListener(v -> launcher.resetGraphicsSafeMode());
        mViewLogsButton.setOnClickListener(v -> LogActivity.Companion.open(requireContext()));
        mOpenDirectoryButton.setOnClickListener(v -> GameFilesProvider.Companion.open(requireActivity()));
        mEditProfileButton.setOnClickListener(v ->
                launcher.swapFragment(LauncherPreferenceVideoFragment.class, LauncherPreferenceVideoFragment.TAG, null));

        mSaveSpinner.setOnTargetSelectedListener(target ->
                settings.setSelectedSave(target.saveFile != null ? target.saveFile.getAbsolutePath() : ""));
        mSaveSpinner.setOnImportRequestedListener(launcher::pickGame);

        mPlayButton.setOnClickListener(v -> {
            if (!ProgressLayout.ensureNoOngoingTasks(requireContext())) return;
            boolean installed = GameImport.INSTANCE.installedVersion(requireContext()) != null;
            if (!installed) {
                launcher.pickGame();
            } else {
                SaveAdapter.Target selected = mSaveSpinner.getSelectedTarget();
                launcher.play(selected != null ? selected.saveFile : null);
            }
        });

        refreshUi();
    }

    @Override
    public void onResume() {
        super.onResume();
        refreshUi();
    }

    public void refreshUi() {
        if (!isAdded() || getView() == null) return;
        LauncherActivity launcher = (LauncherActivity) requireActivity();
        Paths paths = new Paths(requireContext());
        Settings settings = new Settings(requireContext());
        boolean installed = GameImport.INSTANCE.installedVersion(requireContext()) != null;

        mSafeModeButton.setVisibility(launcher.isSafeModePrompt() ? View.VISIBLE : View.GONE);
        mPlayButton.setText(installed ? R.string.main_play : R.string.main_import_button);
        mSaveSpinner.bind(installed, Saves.INSTANCE.all(paths), settings.getSelectedSave());
    }
}
