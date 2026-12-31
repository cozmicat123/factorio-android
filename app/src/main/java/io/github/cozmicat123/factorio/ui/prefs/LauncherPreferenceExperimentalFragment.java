// Copied & adapted from MojoLauncher/MojoLauncher@803b104c (LauncherPreferenceExperimentalFragment.java), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.prefs;

import android.os.Bundle;
import android.widget.EditText;

import androidx.appcompat.app.AlertDialog;
import androidx.preference.Preference;
import androidx.preference.SwitchPreferenceCompat;

import io.github.cozmicat123.factorio.LauncherActivity;
import io.github.cozmicat123.factorio.R;
import io.github.cozmicat123.factorio.core.drivers.DriverCatalog.Vendor;
import io.github.cozmicat123.factorio.core.drivers.DriverProbe;
import io.github.cozmicat123.factorio.core.drivers.DriverStore;
import io.github.cozmicat123.factorio.core.drivers.DriverStore.InstalledDriver;
import io.github.cozmicat123.factorio.core.runtime.BackendPlanner;
import io.github.cozmicat123.factorio.core.system.Paths;
import io.github.cozmicat123.factorio.core.system.Settings;

public class LauncherPreferenceExperimentalFragment extends LauncherPreferenceFragment {

    @Override
    public void onCreatePreferences(Bundle b, String str) {
        addPreferencesFromResource(R.xml.pref_experimental);

        requirePreference("bigCoreAffinity", SwitchPreferenceCompat.class)
                .setOnPreferenceChangeListener((pref, newValue) -> {
                    getSettings().setBigCoreAffinity((Boolean) newValue);
                    return true;
                });
        requirePreference("freedrenoSysmem", SwitchPreferenceCompat.class)
                .setOnPreferenceChangeListener((pref, newValue) -> {
                    getSettings().setFreedrenoSysmem((Boolean) newValue);
                    return true;
                });
        requirePreference("ubwcWorkaround", SwitchPreferenceCompat.class)
                .setOnPreferenceChangeListener((pref, newValue) -> {
                    getSettings().setFreedrenoUbwcFix((Boolean) newValue);
                    return true;
                });
        requirePreference("useQglConfig", SwitchPreferenceCompat.class)
                .setOnPreferenceChangeListener((pref, newValue) -> {
                    getSettings().setUseQglConfig((Boolean) newValue);
                    return true;
                });
        requirePreference("driverEnvOptions").setOnPreferenceClickListener(pref -> {
            editActiveDriverEnv();
            return true;
        });
        requirePreference("detailedLogs", SwitchPreferenceCompat.class)
                .setOnPreferenceChangeListener((pref, newValue) -> {
                    getSettings().setDetailedLogs((Boolean) newValue);
                    return true;
                });
    }

    @Override
    public void refreshState() {
        if (!isAdded() || getView() == null) return;
        LauncherActivity activity = getLauncherActivity();
        if (activity == null) return;
        Paths paths = getPaths();
        Settings settings = getSettings();

        BackendPlanner.DeviceProfile profile = activity.deviceProfile();
        boolean isAdreno = profile.getVendor() == Vendor.ADRENO;
        InstalledDriver activeCustom = DriverStore.INSTANCE.find(paths, settings.getCustomDriverId());
        BackendPlanner.LaunchPlan plan = BackendPlanner.INSTANCE.plan(profile, settings, paths, activeCustom);

        requirePreference("bigCoreAffinity", SwitchPreferenceCompat.class).setChecked(settings.getBigCoreAffinity());

        SwitchPreferenceCompat sysmem = requirePreference("freedrenoSysmem", SwitchPreferenceCompat.class);
        sysmem.setVisible(isAdreno);
        sysmem.setChecked(settings.getFreedrenoSysmem());

        SwitchPreferenceCompat ubwc = requirePreference("ubwcWorkaround", SwitchPreferenceCompat.class);
        ubwc.setVisible(isAdreno);
        ubwc.setChecked(settings.getFreedrenoUbwcFix());

        SwitchPreferenceCompat qgl = requirePreference("useQglConfig", SwitchPreferenceCompat.class);
        qgl.setVisible(plan.getCustomDriver() != null && plan.getCustomDriver().isQualcommProprietary());
        qgl.setChecked(settings.getUseQglConfig());
        if (paths.getQglConfig().isFile()) {
            qgl.setSummary(R.string.preference_qgl_config_summary);
        } else {
            qgl.setSummary("Put qgl_config.txt in app files to enable");
        }

        String key = DriverProbe.INSTANCE.driverKey(
                plan.getResolvedBackend(),
                plan.getCustomDriver() != null ? plan.getCustomDriver().getId() : null
        );
        String opts = settings.driverOptions(key);
        String label = plan.getCustomDriver() != null
                ? plan.getCustomDriver().getName()
                : plan.getResolvedBackend().getLabel();
        Preference envPref = requirePreference("driverEnvOptions");
        if (!opts.isEmpty()) {
            envPref.setSummary(label + ": " + opts);
        } else {
            envPref.setSummary(R.string.preference_driver_env_summary);
        }

        requirePreference("detailedLogs", SwitchPreferenceCompat.class).setChecked(settings.getDetailedLogs());
    }

    private void editActiveDriverEnv() {
        Paths paths = getPaths();
        Settings settings = getSettings();
        BackendPlanner.DeviceProfile profile = getLauncherActivity().deviceProfile();
        InstalledDriver custom = DriverStore.INSTANCE.find(paths, settings.getCustomDriverId());
        BackendPlanner.LaunchPlan plan = BackendPlanner.INSTANCE.plan(profile, settings, paths, custom);
        String key = DriverProbe.INSTANCE.driverKey(
                plan.getResolvedBackend(),
                plan.getCustomDriver() != null ? plan.getCustomDriver().getId() : null
        );
        String label = plan.getCustomDriver() != null
                ? plan.getCustomDriver().getName()
                : plan.getResolvedBackend().getLabel();

        EditText input = new EditText(requireContext());
        input.setSingleLine(true);
        input.setHint("KEY=value \u2026");
        input.setText(settings.driverOptions(key));
        showDialog(new AlertDialog.Builder(requireContext())
                .setTitle(label + " env options")
                .setView(input)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    settings.setDriverOptions(key, input.getText().toString());
                    refreshState();
                })
                .setNeutralButton("Clear", (d, w) -> {
                    settings.setDriverOptions(key, "");
                    refreshState();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create());
    }
}
