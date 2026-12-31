// Copied & adapted from MojoLauncher/MojoLauncher@803b104c (LauncherPreferenceVideoFragment.java), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.prefs;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContract;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.SwitchPreferenceCompat;

import java.util.ArrayList;
import java.util.List;

import io.github.cozmicat123.factorio.LauncherActivity;
import io.github.cozmicat123.factorio.R;
import io.github.cozmicat123.factorio.core.drivers.AngleStore;
import io.github.cozmicat123.factorio.core.drivers.DriverCatalog.Vendor;
import io.github.cozmicat123.factorio.core.drivers.DriverProbe;
import io.github.cozmicat123.factorio.core.drivers.DriverStore;
import io.github.cozmicat123.factorio.core.drivers.DriverStore.DriverKind;
import io.github.cozmicat123.factorio.core.drivers.DriverStore.InstalledDriver;
import io.github.cozmicat123.factorio.core.runtime.BackendPlanner;
import io.github.cozmicat123.factorio.core.system.AsyncRunner;
import io.github.cozmicat123.factorio.core.system.DisplaySize;
import io.github.cozmicat123.factorio.core.system.LauncherLog;
import io.github.cozmicat123.factorio.core.system.Paths;
import io.github.cozmicat123.factorio.core.system.Phone;
import io.github.cozmicat123.factorio.core.system.Settings;
import io.github.cozmicat123.factorio.core.system.Settings.BackendChoice;
import io.github.cozmicat123.factorio.core.system.Settings.SpriteQuality;
import io.github.cozmicat123.factorio.core.system.WindowInsetsHelper;
import io.github.cozmicat123.factorio.ui.drivers.DriverConfigDialog;
import io.github.cozmicat123.factorio.ui.mojo.CustomSeekBarPreference;
import io.github.cozmicat123.factorio.ui.mojo.ProgressLayout;
import kotlin.Pair;
import kotlin.Unit;

/**
 * Fragment for video, renderer, and display settings.
 */
public class LauncherPreferenceVideoFragment extends LauncherPreferenceFragment {
    public static final String TAG = "LauncherPreferenceVideoFragment";
    private static final String RENDERER_KGSL = "kgsl";
    private static final String RENDERER_ZINK = "zink";
    private static final String RENDERER_LTW = "ltw";
    private static final String RENDERER_GL_PREFIX = "gl:";

    private DriverConfigDialog mDialogScreen;

    private final ActivityResultLauncher<Object> mInstallDriver = registerForActivityResult(
            new ActivityResultContract<Object, Uri>() {
                @NonNull
                @Override
                public Intent createIntent(@NonNull Context context, @Nullable Object input) {
                    return new Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("*/*")
                            .putExtra(DocumentsContract.EXTRA_INITIAL_URI, LauncherActivity.DOWNLOADS)
                            .putExtra(
                                    Intent.EXTRA_MIME_TYPES,
                                    new String[]{"application/zip", "application/x-zip-compressed", "application/octet-stream"}
                            );
                }

                @Nullable
                @Override
                public Uri parseResult(int resultCode, @Nullable Intent intent) {
                    if (intent == null || resultCode != Activity.RESULT_OK) return null;
                    return intent.getData();
                }
            },
            data -> {
                if (data != null && isAdded()) {
                    ensureDriverDialog().importZip(data);
                }
            }
    );

    @Override
    public void onCreatePreferences(Bundle b, String str) {
        addPreferencesFromResource(R.xml.pref_video);

        requirePreference("renderer", ListPreference.class).setOnPreferenceChangeListener((pref, newValue) -> {
            applyRendererSelection(String.valueOf(newValue));
            refreshState();
            return true;
        });

        requirePreference("manageDrivers").setOnPreferenceClickListener(pref -> {
            openDriverDialog();
            return true;
        });

        requirePreference("zinkPreferSystemDriver", SwitchPreferenceCompat.class)
                .setOnPreferenceChangeListener((pref, newValue) -> {
                    Settings s = getSettings();
                    boolean useSystem = (Boolean) newValue;
                    if (useSystem) {
                        s.setBackend(BackendChoice.ZINK_SYSTEM);
                    } else {
                        List<InstalledDriver> vk = compatibleDrivers(DriverKind.VULKAN);
                        if (!vk.isEmpty()) {
                            s.setBackend(BackendChoice.ZINK_CUSTOM);
                            s.setCustomDriverId(vk.get(0).getId());
                        }
                    }
                    refreshState();
                    return true;
                });

        requirePreference("use_angle", SwitchPreferenceCompat.class)
                .setOnPreferenceChangeListener((pref, newValue) -> {
                    getSettings().setUseAngle((Boolean) newValue);
                    refreshState();
                    return true;
                });

        requirePreference("download_angle").setOnPreferenceClickListener(pref -> {
            Paths p = getPaths();
            if (AngleStore.INSTANCE.hasExternalAngle(p)) {
                AngleStore.INSTANCE.removeExternal(p);
                if (!AngleStore.INSTANCE.hasSystemAngle()) {
                    getSettings().setUseAngle(false);
                }
                Toast.makeText(requireContext(), "Removed downloaded ANGLE", Toast.LENGTH_SHORT).show();
                refreshState();
            } else {
                downloadAngle();
            }
            return true;
        });

        requirePreference("runDriverCheck").setOnPreferenceClickListener(pref -> {
            runActiveDriverCheck();
            return true;
        });

        CustomSeekBarPreference resolutionSeekbar = requirePreference("resolutionRatio", CustomSeekBarPreference.class);
        resolutionSeekbar.setSuffix(" %");
        resolutionSeekbar.setOnPreferenceChangeListener((pref, newValue) -> {
            int v = Math.max(50, Math.min(100, (Integer) newValue));
            getSettings().setResolutionScale(v);
            updateResolutionSummary(resolutionSeekbar, v);
            return true;
        });

        requirePreference("spriteQuality", ListPreference.class).setOnPreferenceChangeListener((pref, newValue) -> {
            SpriteQuality q = SpriteQuality.fromId(String.valueOf(newValue));
            getSettings().setSpriteQuality(q);
            refreshState();
            return true;
        });

        requirePreference("lightGraphics", SwitchPreferenceCompat.class)
                .setOnPreferenceChangeListener((pref, newValue) -> {
                    getSettings().setLightGraphics((Boolean) newValue);
                    return true;
                });

        requirePreference("astcCache", SwitchPreferenceCompat.class)
                .setOnPreferenceChangeListener((pref, newValue) -> {
                    getSettings().setAstcCache((Boolean) newValue);
                    return true;
                });

        requirePreference("ignoreNotch", SwitchPreferenceCompat.class)
                .setOnPreferenceChangeListener((pref, newValue) -> {
                    getSettings().setIgnoreNotch((Boolean) newValue);
                    return true;
                });

        requirePreference("sustainedPerformance", SwitchPreferenceCompat.class)
                .setOnPreferenceChangeListener((pref, newValue) -> {
                    getSettings().setSustainedPerformance((Boolean) newValue);
                    return true;
                });

        requirePreference("applyRecommended").setOnPreferenceClickListener(pref -> {
            applyRecommendedSettings();
            return true;
        });
    }

    @Override
    public void onDestroyView() {
        if (mDialogScreen != null) {
            mDialogScreen.onDismiss(null);
            mDialogScreen.close();
            mDialogScreen = null;
        }
        super.onDestroyView();
    }

    @Override
    public void refreshState() {
        if (!isAdded() || getView() == null) return;
        LauncherActivity activity = getLauncherActivity();
        if (activity == null) return;
        Paths paths = getPaths();
        Settings settings = getSettings();

        BackendPlanner.DeviceProfile profile = activity.deviceProfile();
        List<InstalledDriver> vkDrivers = compatibleDrivers(DriverKind.VULKAN);
        List<InstalledDriver> glDrivers = compatibleDrivers(DriverKind.OPENGL);
        InstalledDriver activeCustom = DriverStore.INSTANCE.find(paths, settings.getCustomDriverId());
        BackendPlanner.LaunchPlan plan = BackendPlanner.INSTANCE.plan(profile, settings, paths, activeCustom);

        List<String> ids = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        if (profile.getVendor() == Vendor.ADRENO && profile.getHasKgsl()) {
            ids.add(RENDERER_KGSL);
            labels.add("Freedreno (KGSL)");
        }
        boolean canZink = profile.getHasVulkan11() && (profile.getSystemZinkSupported() || !vkDrivers.isEmpty());
        if (canZink) {
            ids.add(RENDERER_ZINK);
            labels.add("Zink (Vulkan)");
        }
        for (InstalledDriver drv : glDrivers) {
            ids.add(RENDERER_GL_PREFIX + drv.getId());
            labels.add(drv.getName() + " (OpenGL)");
        }
        ids.add(RENDERER_LTW);
        labels.add("LTW (OpenGL ES 3)");

        String currentRendererId;
        switch (plan.getResolvedBackend()) {
            case FREEDRENO_KGSL:
                currentRendererId = RENDERER_KGSL;
                break;
            case ZINK_CUSTOM:
            case ZINK_SYSTEM:
                currentRendererId = RENDERER_ZINK;
                break;
            case GL_CUSTOM:
                currentRendererId = plan.getCustomDriver() != null
                        ? (RENDERER_GL_PREFIX + plan.getCustomDriver().getId())
                        : RENDERER_LTW;
                break;
            default:
                currentRendererId = RENDERER_LTW;
                break;
        }

        ListPreference rendererPref = requirePreference("renderer", ListPreference.class);
        rendererPref.setEntries(labels.toArray(new String[0]));
        rendererPref.setEntryValues(ids.toArray(new String[0]));
        rendererPref.setValue(currentRendererId);
        int idx = ids.indexOf(currentRendererId);
        rendererPref.setSummary(idx >= 0 ? labels.get(idx) : plan.getResolvedBackend().getLabel());

        Preference driversPref = requirePreference("manageDrivers");
        if (plan.getCustomDriver() != null) {
            driversPref.setSummary(plan.getCustomDriver().getName());
        } else if (!vkDrivers.isEmpty() || !glDrivers.isEmpty()) {
            driversPref.setSummary((vkDrivers.size() + glDrivers.size()) + " installed");
        } else {
            driversPref.setSummary(R.string.driver_config_pref_subtitle);
        }

        SwitchPreferenceCompat sysVkSwitch = requirePreference("zinkPreferSystemDriver", SwitchPreferenceCompat.class);
        boolean showSysVk = profile.getHasVulkan11() && profile.getSystemZinkSupported()
                && (plan.getResolvedBackend() == BackendChoice.ZINK_SYSTEM
                || plan.getResolvedBackend() == BackendChoice.ZINK_CUSTOM);
        sysVkSwitch.setVisible(showSysVk);
        if (showSysVk) {
            sysVkSwitch.setChecked(plan.getResolvedBackend() == BackendChoice.ZINK_SYSTEM);
            sysVkSwitch.setEnabled(!vkDrivers.isEmpty());
        }

        boolean angleEligible = plan.getUseGlesRoute() && BackendPlanner.INSTANCE.canUseAngle(profile);
        boolean hasSysAngle = AngleStore.INSTANCE.hasSystemAngle();
        boolean hasExtAngle = AngleStore.INSTANCE.hasExternalAngle(paths);
        boolean hasAnyAngle = hasExtAngle || hasSysAngle;

        SwitchPreferenceCompat angleSwitch = requirePreference("use_angle", SwitchPreferenceCompat.class);
        angleSwitch.setVisible(angleEligible && hasAnyAngle);
        if (angleSwitch.isVisible()) {
            angleSwitch.setChecked(settings.getUseAngle());
            angleSwitch.setSummary(hasExtAngle ? "Downloaded ANGLE (arm64)" : "System ANGLE");
        }

        Preference dlAngle = requirePreference("download_angle");
        dlAngle.setVisible(angleEligible && (!hasAnyAngle || hasExtAngle));
        if (dlAngle.isVisible()) {
            if (hasExtAngle) {
                dlAngle.setTitle(R.string.preference_remove_angle_title);
                dlAngle.setSummary(R.string.preference_remove_angle_description);
            } else {
                dlAngle.setTitle(R.string.preference_download_angle_title);
                dlAngle.setSummary(R.string.preference_download_angle_description);
            }
        }

        String key = DriverProbe.INSTANCE.driverKey(
                plan.getResolvedBackend(),
                plan.getCustomDriver() != null ? plan.getCustomDriver().getId() : null
        );
        DriverProbe.Record rec = DriverProbe.INSTANCE.readRecord(settings, key);
        Preference checkPref = requirePreference("runDriverCheck");
        if (rec != null) {
            String speed = rec.speedSummary();
            checkPref.setSummary(!speed.isEmpty() ? (rec.getBrief() + " \u00b7 " + speed) : rec.getBrief());
        } else {
            checkPref.setSummary(R.string.preference_driver_check_summary);
        }

        CustomSeekBarPreference resPref = requirePreference("resolutionRatio", CustomSeekBarPreference.class);
        int clampedRes = Math.max(50, Math.min(100, settings.getResolutionScale()));
        resPref.setValue(clampedRes);
        updateResolutionSummary(resPref, clampedRes);

        // On non-BC GPUs, gl_layer uses ASTC 4x4 rather than BC halving, so Low maps to Medium sprites.
        ListPreference spritePref = requirePreference("spriteQuality", ListPreference.class);
        SpriteQuality sq = settings.getSpriteQuality();
        if (plan.getHasNativeBc()) {
            spritePref.setEntries(R.array.sprite_quality_names);
            spritePref.setEntryValues(R.array.sprite_quality_values);
            spritePref.setValue(sq.getId());
            spritePref.setSummary(sq == SpriteQuality.LOW ? "Low (half-res)" : sq.getLabel());
        } else {
            spritePref.setEntries(R.array.sprite_quality_names_no_bc);
            spritePref.setEntryValues(R.array.sprite_quality_values_no_bc);
            SpriteQuality effective = (sq == SpriteQuality.LOW) ? SpriteQuality.MEDIUM : sq;
            spritePref.setValue(effective.getId());
            spritePref.setSummary(effective.getLabel());
        }

        requirePreference("lightGraphics", SwitchPreferenceCompat.class).setChecked(settings.getLightGraphics());

        SwitchPreferenceCompat astcPref = requirePreference("astcCache", SwitchPreferenceCompat.class);
        astcPref.setVisible(!plan.getHasNativeBc());
        astcPref.setChecked(settings.getAstcCache());

        SwitchPreferenceCompat notchPref = requirePreference("ignoreNotch", SwitchPreferenceCompat.class);
        notchPref.setVisible(WindowInsetsHelper.hasNotch(activity));
        notchPref.setChecked(settings.getIgnoreNotch());

        requirePreference("sustainedPerformance", SwitchPreferenceCompat.class)
                .setChecked(settings.getSustainedPerformance());
    }

    private void updateResolutionSummary(@NonNull CustomSeekBarPreference pref, int scale) {
        Pair<Integer, Integer> size = DisplaySize.INSTANCE.scaled(requireContext(), scale);
        pref.setSummary(size.getFirst() + " \u00d7 " + size.getSecond());
    }

    private List<InstalledDriver> compatibleDrivers(@NonNull DriverKind kind) {
        Vendor vendor = getLauncherActivity().deviceVendor();
        List<InstalledDriver> out = new ArrayList<>();
        for (InstalledDriver drv : DriverStore.INSTANCE.list(getPaths())) {
            if (drv.getKind() == kind && (drv.getVendor() == Vendor.UNKNOWN || drv.getVendor() == vendor)) {
                out.add(drv);
            }
        }
        return out;
    }

    private void applyRendererSelection(@NonNull String id) {
        Settings settings = getSettings();
        Paths paths = getPaths();
        if (RENDERER_KGSL.equals(id)) {
            settings.setBackend(BackendChoice.FREEDRENO_KGSL);
        } else if (RENDERER_LTW.equals(id)) {
            settings.setBackend(BackendChoice.LTW_NATIVE);
        } else if (RENDERER_ZINK.equals(id)) {
            BackendPlanner.DeviceProfile profile = getLauncherActivity().deviceProfile();
            InstalledDriver current = DriverStore.INSTANCE.find(paths, settings.getCustomDriverId());
            InstalledDriver vk = (current != null && current.getKind() == DriverKind.VULKAN) ? current : null;
            if (vk == null) {
                List<InstalledDriver> allVk = compatibleDrivers(DriverKind.VULKAN);
                if (!allVk.isEmpty()) vk = allVk.get(0);
            }
            if (vk != null) {
                settings.setBackend(BackendChoice.ZINK_CUSTOM);
                settings.setCustomDriverId(vk.getId());
            } else if (profile.getSystemZinkSupported()) {
                settings.setBackend(BackendChoice.ZINK_SYSTEM);
            }
        } else if (id.startsWith(RENDERER_GL_PREFIX)) {
            settings.setBackend(BackendChoice.GL_CUSTOM);
            settings.setCustomDriverId(id.substring(RENDERER_GL_PREFIX.length()));
        }
    }

    private DriverConfigDialog ensureDriverDialog() {
        if (mDialogScreen == null) {
            mDialogScreen = new DriverConfigDialog(
                    getLauncherActivity(),
                    () -> isAdded() && isResumed(),
                    () -> {
                        if (isAdded() && getView() != null) refreshState();
                    }
            );
            mDialogScreen.prepare(requireContext(), mInstallDriver);
            mDialogScreen.onDismiss(() -> {
                if (isAdded() && getView() != null) refreshState();
            });
        }
        return mDialogScreen;
    }

    private void openDriverDialog() {
        ensureDriverDialog().show();
    }

    private void downloadAngle() {
        Context appCtx = requireContext().getApplicationContext();
        Paths appPaths = new Paths(appCtx);
        Settings appSettings = new Settings(appCtx);
        if (!ProgressLayout.ensureNoOngoingTasks(appCtx)) return;
        ProgressLayout.setProgress(ProgressLayout.ANGLE_INSTALL, 0, "Downloading ANGLE\u2026");
        AsyncRunner.runVoid(
                "dl-angle",
                () -> AngleStore.INSTANCE.downloadAndInstall(appPaths, pct -> {
                    ProgressLayout.setProgress(ProgressLayout.ANGLE_INSTALL, pct, "Downloading ANGLE: " + pct + "%");
                    return Unit.INSTANCE;
                }),
                () -> {
                    ProgressLayout.clearProgress(ProgressLayout.ANGLE_INSTALL);
                    appSettings.setUseAngle(true);
                    LauncherLog.INSTANCE.write(appPaths.getLauncherLog(), "Downloaded and enabled arm64 ANGLE");
                    Toast.makeText(appCtx, "ANGLE installed", Toast.LENGTH_SHORT).show();
                    if (isAdded()) refreshState();
                },
                err -> {
                    ProgressLayout.clearProgress(ProgressLayout.ANGLE_INSTALL);
                    String msg = err.getMessage() != null ? err.getMessage() : "ANGLE download failed";
                    Toast.makeText(appCtx, msg, Toast.LENGTH_LONG).show();
                }
        );
    }

    private void runActiveDriverCheck() {
        Context appCtx = requireContext().getApplicationContext();
        if (!ProgressLayout.ensureNoOngoingTasks(appCtx)) return;
        BackendPlanner.DeviceProfile profile = getLauncherActivity().deviceProfile();
        Settings settings = getSettings();
        Paths paths = getPaths();
        InstalledDriver custom = DriverStore.INSTANCE.find(paths, settings.getCustomDriverId());
        BackendPlanner.LaunchPlan plan = BackendPlanner.INSTANCE.plan(profile, settings, paths, custom);
        String label = plan.getCustomDriver() != null
                ? plan.getCustomDriver().getName()
                : plan.getResolvedBackend().getLabel();
        ProgressLayout.setProgress(ProgressLayout.DRIVER_CHECK, 0, "Testing " + label + "\u2026");
        AsyncRunner.run(
                "check-active",
                () -> DriverProbe.INSTANCE.runFullCheck(appCtx, plan.getResolvedBackend(), plan.getCustomDriver(), (step, frac) -> {
                    ProgressLayout.setProgress(ProgressLayout.DRIVER_CHECK, (int) (frac * 100f), label + ": " + step);
                    return Unit.INSTANCE;
                }),
                rec -> {
                    ProgressLayout.clearProgress(ProgressLayout.DRIVER_CHECK);
                    if (isAdded()) refreshState();
                    if (!isAdded()) return;
                    StringBuilder msg = new StringBuilder();
                    msg.append("Status: ").append(rec.getBrief());
                    if (!rec.getRenderer().isEmpty()) msg.append("\nRenderer: ").append(rec.getRenderer());
                    if (rec.getMemoryTotalMb() > 0) {
                        msg.append("\nGPU memory: ").append(rec.getMemoryAvailMb())
                                .append(" / ").append(rec.getMemoryTotalMb()).append(" MB");
                    }
                    if (rec.getAtlasesOk() != null) {
                        msg.append("\nAtlases: ").append(rec.getAtlasesOk() ? "OK" : "Failed");
                    }
                    if (!rec.getSpeed().isEmpty()) msg.append("\nSpeed: ").append(rec.speedSummary());
                    if (rec.getGated() && !rec.getGatedReason().isEmpty()) {
                        msg.append("\nReason: ").append(rec.getGatedReason());
                    }
                    showDialog(new AlertDialog.Builder(requireContext())
                            .setTitle(label)
                            .setMessage(msg.toString())
                            .setPositiveButton(android.R.string.ok, null)
                            .create());
                },
                err -> {
                    ProgressLayout.clearProgress(ProgressLayout.DRIVER_CHECK);
                    if (isAdded()) refreshState();
                    String msg = err.getMessage() != null ? err.getMessage() : "Check failed";
                    Toast.makeText(appCtx, msg, Toast.LENGTH_LONG).show();
                }
        );
    }

    private void applyRecommendedSettings() {
        Phone phone = Phone.Companion.of(requireContext());
        Pair<Integer, Integer> nativeRes = DisplaySize.INSTANCE.nativeLandscape(requireContext());
        Settings settings = getSettings();
        DriverProbe.Recommendation rec = DriverProbe.INSTANCE.recommend(
                getLauncherActivity().deviceProfile(),
                settings,
                DriverStore.INSTANCE.list(getPaths()),
                phone.getRamGb(),
                phone.getLowRam(),
                nativeRes.getFirst(),
                nativeRes.getSecond()
        );
        settings.setBackend(rec.getBackend());
        settings.setCustomDriverId(rec.getCustomDriverId());
        settings.setResolutionScale(rec.getResolutionScale());
        settings.setSpriteQuality(rec.getSpriteQuality());
        settings.setLightGraphics(rec.getLightGraphics());
        settings.setLightLoading(rec.getLightLoading());
        settings.setAstcCache(rec.getAstcCache());
        refreshState();
        String src = rec.getFromSpeedTest() ? "benchmark" : "device profile";
        Toast.makeText(
                requireContext(),
                "Applied " + rec.getBackend().getLabel() + ", " + rec.getResolutionScale() + "%, "
                        + rec.getSpriteQuality().getLabel() + " (" + src + ")",
                Toast.LENGTH_LONG
        ).show();
    }
}
