// Copied & adapted from MojoLauncher/MojoLauncher@803b104c (LauncherPreferenceMiscellaneousFragment.java), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.prefs;

import android.app.Activity;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.Preference;
import androidx.preference.SwitchPreferenceCompat;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import io.github.cozmicat123.factorio.R;
import io.github.cozmicat123.factorio.core.game.GameImport;
import io.github.cozmicat123.factorio.core.saves.Saves;
import io.github.cozmicat123.factorio.core.system.AsyncRunner;
import io.github.cozmicat123.factorio.core.system.LauncherLog;
import io.github.cozmicat123.factorio.core.system.Paths;
import io.github.cozmicat123.factorio.core.system.Settings;
import io.github.cozmicat123.factorio.ui.mojo.ProgressLayout;

public class LauncherPreferenceGameFragment extends LauncherPreferenceFragment {
    private boolean mSaveOpRunning = false;

    private final ActivityResultLauncher<Intent> mImportSavesLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null) return;
                Intent data = result.getData();
                List<Uri> uris = new ArrayList<>();
                ClipData clip = data.getClipData();
                if (clip != null) {
                    for (int i = 0; i < clip.getItemCount(); i++) {
                        Uri u = clip.getItemAt(i).getUri();
                        if (u != null) uris.add(u);
                    }
                } else if (data.getData() != null) {
                    uris.add(data.getData());
                }
                if (uris.isEmpty()) return;
                Context appCtx = requireContext().getApplicationContext();
                mSaveOpRunning = true;
                AsyncRunner.run(
                        "import-saves",
                        () -> Saves.INSTANCE.importSaves(appCtx, uris),
                        count -> {
                            mSaveOpRunning = false;
                            Toast.makeText(appCtx, "Imported " + count + " save(s)", Toast.LENGTH_SHORT).show();
                            if (isAdded()) refreshState();
                        },
                        err -> {
                            mSaveOpRunning = false;
                            String msg = err.getMessage() != null ? err.getMessage() : "Save import failed";
                            Toast.makeText(appCtx, msg, Toast.LENGTH_LONG).show();
                        }
                );
            }
    );

    @Override
    public void onCreatePreferences(Bundle b, String str) {
        addPreferencesFromResource(R.xml.pref_game);

        requirePreference("fastStart", SwitchPreferenceCompat.class)
                .setOnPreferenceChangeListener((pref, newValue) -> {
                    boolean enabled = (Boolean) newValue;
                    getSettings().setFastStart(enabled);
                    if (!enabled) {
                        Paths appPaths = new Paths(requireContext().getApplicationContext());
                        AsyncRunner.runVoid(
                                "clear-atlas",
                                () -> deleteAtlasFiles(appPaths),
                                () -> {
                                    if (isAdded()) refreshState();
                                },
                                err -> {}
                        );
                    } else {
                        refreshState();
                    }
                    return true;
                });

        requirePreference("lightLoading", SwitchPreferenceCompat.class)
                .setOnPreferenceChangeListener((pref, newValue) -> {
                    getSettings().setLightLoading((Boolean) newValue);
                    return true;
                });

        requirePreference("pauseInBackground", SwitchPreferenceCompat.class)
                .setOnPreferenceChangeListener((pref, newValue) -> {
                    getSettings().setPauseInBackground((Boolean) newValue);
                    return true;
                });

        requirePreference("importGame").setOnPreferenceClickListener(pref -> {
            getLauncherActivity().pickGame();
            return true;
        });

        requirePreference("importSaves").setOnPreferenceClickListener(pref -> {
            if (mSaveOpRunning || !ProgressLayout.ensureNoOngoingTasks(requireContext())) return true;
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    .putExtra(Intent.EXTRA_MIME_TYPES, Saves.INSTANCE.getMIME_TYPES().toArray(new String[0]));
            mImportSavesLauncher.launch(intent);
            return true;
        });

        requirePreference("exportSaves").setOnPreferenceClickListener(pref -> {
            if (mSaveOpRunning || !ProgressLayout.ensureNoOngoingTasks(requireContext())) return true;
            List<File> saves = Saves.INSTANCE.all(getPaths());
            if (saves.isEmpty()) {
                Toast.makeText(requireContext(), "No saves to export", Toast.LENGTH_SHORT).show();
                return true;
            }
            Context appCtx = requireContext().getApplicationContext();
            mSaveOpRunning = true;
            AsyncRunner.run(
                    "export-saves",
                    () -> Saves.INSTANCE.export(appCtx, saves),
                    folder -> {
                        mSaveOpRunning = false;
                        Toast.makeText(appCtx, "Exported " + saves.size() + " save(s) to " + folder, Toast.LENGTH_LONG).show();
                    },
                    err -> {
                        mSaveOpRunning = false;
                        String msg = err.getMessage() != null ? err.getMessage() : "Export failed";
                        Toast.makeText(appCtx, msg, Toast.LENGTH_LONG).show();
                    }
            );
            return true;
        });

        requirePreference("clearCaches").setOnPreferenceClickListener(pref -> {
            Context appCtx = requireContext().getApplicationContext();
            Paths appPaths = new Paths(appCtx);
            if (!ProgressLayout.ensureNoOngoingTasks(appCtx)) return true;
            showDialog(new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.preference_clear_caches_title)
                    .setMessage("Delete shader, ASTC, and atlas caches? They rebuild on next launch.")
                    .setPositiveButton(android.R.string.ok, (d, w) -> AsyncRunner.runVoid(
                            "clear-caches",
                            () -> {
                                deleteRecursive(appPaths.getShaderCache());
                                deleteRecursive(appPaths.getAstcCache());
                                deleteAtlasFiles(appPaths);
                                appPaths.ensureRuntimeDirs();
                            },
                            () -> {
                                LauncherLog.INSTANCE.write(appPaths.getLauncherLog(), "Cleared shader, ASTC, and atlas caches");
                                Toast.makeText(appCtx, "Caches cleared", Toast.LENGTH_SHORT).show();
                                if (isAdded()) refreshState();
                            },
                            err -> Toast.makeText(appCtx, "Failed to clear caches", Toast.LENGTH_SHORT).show()
                    ))
                    .setNegativeButton(android.R.string.cancel, null)
                    .create());
            return true;
        });
    }

    @Override
    public void refreshState() {
        if (!isAdded() || getView() == null) return;
        Paths paths = getPaths();
        Settings settings = getSettings();

        SwitchPreferenceCompat fastPref = requirePreference("fastStart", SwitchPreferenceCompat.class);
        fastPref.setChecked(settings.getFastStart());
        long atlasMb = atlasCacheBytes(paths) / 1_000_000L;
        if (atlasMb > 0) {
            fastPref.setSummary(getString(R.string.preference_fast_start_summary) + " (" + atlasMb + " MB)");
        } else {
            fastPref.setSummary(R.string.preference_fast_start_summary);
        }

        requirePreference("lightLoading", SwitchPreferenceCompat.class).setChecked(settings.getLightLoading());
        requirePreference("pauseInBackground", SwitchPreferenceCompat.class).setChecked(settings.getPauseInBackground());

        String ver = GameImport.INSTANCE.installedVersion(requireContext());
        Preference importPref = requirePreference("importGame");
        if (ver != null) {
            importPref.setTitle(getString(R.string.main_update_factorio, ver));
        } else {
            importPref.setTitle(R.string.main_import_factorio);
        }

        int saveCount = Saves.INSTANCE.all(paths).size();
        requirePreference("exportSaves").setSummary(
                saveCount > 0 ? (saveCount + " save(s) in storage") : "No saves found"
        );
    }

    private static long atlasCacheBytes(@NonNull Paths paths) {
        long total = 0L;
        String prefix = paths.getAtlasCache().getName();
        File[] files = paths.getGameData().listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && f.getName().startsWith(prefix)) total += f.length();
            }
        }
        return total;
    }

    private static void deleteAtlasFiles(@NonNull Paths paths) {
        String prefix = paths.getAtlasCache().getName();
        File[] files = paths.getGameData().listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.getName().startsWith(prefix)) deleteRecursive(f);
            }
        }
    }

    private static void deleteRecursive(@NonNull File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursive(c);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
