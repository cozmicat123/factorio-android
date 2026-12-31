// Copied & adapted from MojoLauncher/MojoLauncher@803b104c (LauncherPreferenceFragment.java), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.prefs;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;

import io.github.cozmicat123.factorio.LauncherActivity;
import io.github.cozmicat123.factorio.R;
import io.github.cozmicat123.factorio.core.drivers.Gpu;
import io.github.cozmicat123.factorio.core.system.Paths;
import io.github.cozmicat123.factorio.core.system.Phone;
import io.github.cozmicat123.factorio.core.system.Settings;
import io.github.cozmicat123.factorio.core.system.UtilKt;

/**
 * Preference for the main screen, any sub-screen should inherit this class for consistent behavior,
 * overriding only onCreatePreferences and refreshState.
 */
public class LauncherPreferenceFragment extends PreferenceFragmentCompat {
    protected Runnable mVisibilityUpdater = () -> {};
    @Nullable private AlertDialog mActiveDialog;

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        view.setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.background_app));
        super.onViewCreated(view, savedInstanceState);
    }

    @Override
    public void onCreatePreferences(Bundle b, String str) {
        mVisibilityUpdater = this::updateVisibility;
        addPreferencesFromResource(R.xml.pref_main);
        setupNotificationRequestPreference();
        setupAboutPreference();
    }

    private void updateVisibility() {
        if (!isAdded() || getView() == null) return;
        LauncherActivity activity = getLauncherActivity();
        if (activity != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requirePreference("notification_permission_request")
                    .setVisible(!activity.checkForPermission(Build.VERSION_CODES.TIRAMISU, Manifest.permission.POST_NOTIFICATIONS));
        } else {
            requirePreference("notification_permission_request").setVisible(false);
        }
    }

    private void setupNotificationRequestPreference() {
        Preference requestPref = requirePreference("notification_permission_request");
        Activity activity = getActivity();
        if (activity instanceof LauncherActivity && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPref.setOnPreferenceClickListener(preference -> {
                ((LauncherActivity) activity).askForPermission(Build.VERSION_CODES.TIRAMISU, Manifest.permission.POST_NOTIFICATIONS);
                return true;
            });
        } else {
            requestPref.setVisible(false);
        }
        updateVisibility();
    }

    private void setupAboutPreference() {
        Preference about = requirePreference("about_licenses");
        about.setSummary(UtilKt.appVersion(requireContext()) + " \u00b7 GPL-3.0");
        about.setOnPreferenceClickListener(preference -> {
            showAboutDialog();
            return true;
        });
    }

    private void showAboutDialog() {
        Phone phone = Phone.Companion.of(requireContext());
        String msg = "Factorio Android " + UtilKt.appVersion(requireContext()) + "\n"
                + phone.summary(Gpu.INSTANCE.getName()) + "\n\n"
                + "GNU GPL-3.0 \u00b7 No warranty.\n\n"
                + "Upstream components:\n"
                + "\u2022 MojoLauncher, MojoSDL, mojoexec, LTW (LGPL-3.0 / zlib)\n"
                + "\u2022 Mesa 26.3.2 (MIT), astc-encoder (Apache-2.0), mimalloc (MIT)\n"
                + "\u2022 BionicExtras, xz (0BSD), Pocket Foundry (GPL-3.0)";
        showDialog(new AlertDialog.Builder(requireContext())
                .setTitle(R.string.app_name)
                .setMessage(msg)
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton("GitHub", (d, w) -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(UtilKt.GITHUB)));
                    } catch (Exception ignored) {
                    }
                })
                .create());
    }

    public void refreshState() {
        if (!isAdded() || getView() == null) return;
        mVisibilityUpdater.run();
    }

    @Override
    public void onResume() {
        super.onResume();
        refreshState();
    }

    @Override
    public void onDestroyView() {
        dismissDialog();
        super.onDestroyView();
    }

    protected void showDialog(@NonNull AlertDialog dialog) {
        if (!isAdded()) return;
        dismissDialog();
        mActiveDialog = dialog;
        dialog.show();
    }

    protected void dismissDialog() {
        if (mActiveDialog != null) {
            mActiveDialog.dismiss();
            mActiveDialog = null;
        }
    }

    protected Preference requirePreference(CharSequence key) {
        Preference preference = findPreference(key);
        if (preference != null) return preference;
        throw new IllegalStateException("Preference " + key + " is null");
    }

    @SuppressWarnings("unchecked")
    protected <T extends Preference> T requirePreference(CharSequence key, Class<T> preferenceClass) {
        Preference preference = requirePreference(key);
        if (preferenceClass.isInstance(preference)) return (T) preference;
        throw new IllegalStateException("Preference " + key + " is not an instance of " + preferenceClass.getSimpleName());
    }

    protected LauncherActivity getLauncherActivity() {
        return (LauncherActivity) getActivity();
    }

    protected Paths getPaths() {
        return new Paths(requireContext());
    }

    protected Settings getSettings() {
        return new Settings(requireContext());
    }
}
