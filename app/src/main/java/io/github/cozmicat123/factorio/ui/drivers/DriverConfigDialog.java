// Copied & adapted from MojoLauncher/MojoLauncher@803b104c (DriverConfigDialog.java), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.drivers;

import android.content.Context;
import android.net.Uri;
import android.widget.EditText;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import java.util.List;
import java.util.function.BooleanSupplier;

import io.github.cozmicat123.factorio.LauncherActivity;
import io.github.cozmicat123.factorio.R;
import io.github.cozmicat123.factorio.core.drivers.DriverCatalog;
import io.github.cozmicat123.factorio.core.drivers.DriverCatalog.Source;
import io.github.cozmicat123.factorio.core.drivers.DriverCatalog.Vendor;
import io.github.cozmicat123.factorio.core.drivers.DriverProbe;
import io.github.cozmicat123.factorio.core.drivers.DriverStore;
import io.github.cozmicat123.factorio.core.drivers.DriverStore.DriverKind;
import io.github.cozmicat123.factorio.core.drivers.DriverStore.InstalledDriver;
import io.github.cozmicat123.factorio.core.system.AsyncRunner;
import io.github.cozmicat123.factorio.core.system.LauncherLog;
import io.github.cozmicat123.factorio.core.system.Paths;
import io.github.cozmicat123.factorio.core.system.Settings;
import io.github.cozmicat123.factorio.ui.mojo.PackageAdapter;
import io.github.cozmicat123.factorio.ui.mojo.PackageSelector;
import io.github.cozmicat123.factorio.ui.mojo.ProgressLayout;
import kotlin.Unit;

public class DriverConfigDialog extends PackageSelector {
    private final LauncherActivity mLauncher;
    private final Context mAppCtx;
    private final Paths mPaths;
    private final Settings mSettings;
    private final BooleanSupplier mIsHostActive;
    private final Runnable mOnChanged;
    @Nullable private AlertDialog mChildDialog;

    public DriverConfigDialog(
            @NonNull LauncherActivity launcher,
            @NonNull BooleanSupplier isHostActive,
            @NonNull Runnable onChanged
    ) {
        mLauncher = launcher;
        mAppCtx = launcher.getApplicationContext();
        mPaths = new Paths(mAppCtx);
        mSettings = new Settings(mAppCtx);
        mIsHostActive = isHostActive;
        mOnChanged = onChanged;
    }

    private boolean hostAlive() {
        return mIsHostActive.getAsBoolean() && !mLauncher.isFinishing() && !mLauncher.isDestroyed();
    }

    void notifyChanged() {
        if (hostAlive()) mOnChanged.run();
    }

    private void showChildDialog(@NonNull AlertDialog dialog) {
        if (!hostAlive()) return;
        dismissChildDialog();
        mChildDialog = dialog;
        dialog.show();
    }

    public void dismissChildDialog() {
        if (mChildDialog != null) {
            mChildDialog.dismiss();
            mChildDialog = null;
        }
    }

    @Override
    public void close() {
        dismissChildDialog();
        super.close();
    }

    @Override
    public void refresh() {
        if (mAdapter instanceof DriverViewAdapter) {
            ((DriverViewAdapter) mAdapter).refreshList();
        }
        super.refresh();
    }

    @Override
    protected int getTitleRes() {
        return R.string.driver_config_title;
    }

    @Override
    protected int getPositiveButtonText() {
        return R.string.driver_config_import;
    }

    @Override
    protected int getNeutralButtonText() {
        return R.string.driver_config_delete;
    }

    @Override
    protected int getEditingButtonLabel() {
        return R.string.driver_config_select;
    }

    @Override
    protected PackageAdapter<?> createAdapter(Context context, PackageSelector dialog) {
        return new DriverViewAdapter(this, mLauncher, mPaths, mSettings);
    }

    @Override
    protected void onPositive(Context context, ActivityResultLauncher<Object> launcher) {
        if (!ProgressLayout.ensureNoOngoingTasks(mAppCtx)) return;
        Vendor vendor = mLauncher.deviceVendor();
        List<Source> sources = DriverCatalog.INSTANCE.sourcesFor(vendor);
        String[] labels = new String[sources.size() + 1];
        labels[0] = "Import .zip archive";
        for (int i = 0; i < sources.size(); i++) {
            labels[i + 1] = "Download " + sources.get(i).getName();
        }
        showChildDialog(new AlertDialog.Builder(mLauncher)
                .setTitle("Add driver")
                .setItems(labels, (d, which) -> {
                    if (which == 0) {
                        if (launcher != null) launcher.launch(null);
                    } else {
                        downloadSource(sources.get(which - 1));
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create());
    }

    public void importZip(@NonNull Uri uri) {
        Vendor vendor = mLauncher.deviceVendor();
        ProgressLayout.setProgress(ProgressLayout.DRIVER_INSTALL, 0, "Importing driver\u2026");
        AsyncRunner.run(
                "import-driver",
                () -> DriverStore.INSTANCE.importFromUri(mAppCtx, uri, vendor),
                drv -> {
                    ProgressLayout.clearProgress(ProgressLayout.DRIVER_INSTALL);
                    selectDriver(drv);
                    LauncherLog.INSTANCE.write(mPaths.getLauncherLog(), "Imported driver: " + drv.getName() + " (" + drv.getKind().getId() + ")");
                    Toast.makeText(mAppCtx, "Installed " + drv.getName(), Toast.LENGTH_SHORT).show();
                    if (hostAlive()) {
                        mOnChanged.run();
                        show();
                    }
                },
                err -> {
                    ProgressLayout.clearProgress(ProgressLayout.DRIVER_INSTALL);
                    String msg = err.getMessage() != null ? err.getMessage() : "Driver import failed";
                    Toast.makeText(mAppCtx, msg, Toast.LENGTH_LONG).show();
                }
        );
    }

    private void downloadSource(@NonNull Source src) {
        Vendor vendor = mLauncher.deviceVendor();
        ProgressLayout.setProgress(ProgressLayout.DRIVER_INSTALL, 0, "Checking " + src.getName() + "\u2026");
        AsyncRunner.run(
                "dl-driver",
                () -> {
                    DriverCatalog.ResolvedRelease rel = DriverCatalog.INSTANCE.resolveLatest(src);
                    ProgressLayout.setProgress(ProgressLayout.DRIVER_INSTALL, 5, "Downloading " + rel.getAssetName() + "\u2026");
                    return DriverStore.INSTANCE.downloadAndInstall(mPaths, rel, vendor, pct -> {
                        ProgressLayout.setProgress(ProgressLayout.DRIVER_INSTALL, pct, "Downloading " + src.getName() + ": " + pct + "%");
                        return Unit.INSTANCE;
                    });
                },
                drv -> {
                    ProgressLayout.clearProgress(ProgressLayout.DRIVER_INSTALL);
                    selectDriver(drv);
                    LauncherLog.INSTANCE.write(mPaths.getLauncherLog(), "Downloaded driver: " + drv.getName() + " (" + drv.getReleaseTag() + ")");
                    Toast.makeText(mAppCtx, "Installed " + drv.getName(), Toast.LENGTH_SHORT).show();
                    if (hostAlive()) {
                        mOnChanged.run();
                        show();
                    }
                },
                err -> {
                    ProgressLayout.clearProgress(ProgressLayout.DRIVER_INSTALL);
                    String msg = err.getMessage() != null ? err.getMessage() : "Download failed";
                    Toast.makeText(mAppCtx, msg, Toast.LENGTH_LONG).show();
                }
        );
    }

    private void selectDriver(@NonNull InstalledDriver drv) {
        mSettings.setBackend(drv.getBackendChoice());
        mSettings.setCustomDriverId(drv.getId());
    }

    void showDriverDetails(@NonNull InstalledDriver drv) {
        String key = DriverProbe.INSTANCE.driverKey(drv.getBackendChoice(), drv.getId());
        DriverProbe.Record rec = DriverProbe.INSTANCE.readRecord(mSettings, key);
        Source src = null;
        for (Source s : DriverCatalog.INSTANCE.getSOURCES()) {
            if (s.getId().equals(drv.getSourceId())) {
                src = s;
                break;
            }
        }
        StringBuilder info = new StringBuilder();
        info.append("Type: ").append(drv.getKind() == DriverKind.OPENGL ? "OpenGL / EGL" : "Vulkan (Zink)");
        if (!drv.getVersion().isEmpty()) info.append("\nVersion: ").append(drv.getVersion());
        if (!drv.getReleaseTag().isEmpty()) info.append("\nRelease: ").append(drv.getReleaseTag());
        info.append("\nLibrary: ").append(drv.getLibraryName());
        if (rec != null) {
            info.append("\nLast check: ").append(rec.getBrief());
            if (!rec.getRenderer().isEmpty()) info.append("\nRenderer: ").append(rec.getRenderer());
            if (!rec.getSpeed().isEmpty()) info.append("\nSpeed: ").append(rec.speedSummary());
        }
        String opts = mSettings.driverOptions(key);
        if (!opts.isEmpty()) info.append("\nEnv: ").append(opts);

        AlertDialog.Builder builder = new AlertDialog.Builder(mLauncher)
                .setTitle(drv.getName())
                .setMessage(info.toString())
                .setPositiveButton("Test", (d, w) -> runCheckForDriver(drv))
                .setNeutralButton("Env", (d, w) -> editDriverOptions(drv, key));
        if (src != null) {
            final Source updateSrc = src;
            builder.setNegativeButton("Update", (d, w) -> downloadSource(updateSrc));
        } else {
            builder.setNegativeButton(android.R.string.ok, null);
        }
        showChildDialog(builder.create());
    }

    private void editDriverOptions(@NonNull InstalledDriver drv, @NonNull String key) {
        EditText input = new EditText(mLauncher);
        input.setSingleLine(true);
        input.setHint("KEY=value \u2026");
        input.setText(mSettings.driverOptions(key));
        showChildDialog(new AlertDialog.Builder(mLauncher)
                .setTitle(drv.getName() + " env")
                .setView(input)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    mSettings.setDriverOptions(key, input.getText().toString());
                    notifyChanged();
                })
                .setNeutralButton("Clear", (d, w) -> {
                    mSettings.setDriverOptions(key, "");
                    notifyChanged();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create());
    }

    private void runCheckForDriver(@NonNull InstalledDriver drv) {
        if (!ProgressLayout.ensureNoOngoingTasks(mAppCtx)) return;
        close();
        ProgressLayout.setProgress(ProgressLayout.DRIVER_CHECK, 0, "Checking " + drv.getName() + "\u2026");
        AsyncRunner.run(
                "check-driver",
                () -> DriverProbe.INSTANCE.runFullCheck(mAppCtx, drv.getBackendChoice(), drv, (step, frac) -> {
                    ProgressLayout.setProgress(ProgressLayout.DRIVER_CHECK, (int) (frac * 100f), drv.getName() + ": " + step);
                    return Unit.INSTANCE;
                }),
                rec -> {
                    ProgressLayout.clearProgress(ProgressLayout.DRIVER_CHECK);
                    notifyChanged();
                    if (!hostAlive()) return;
                    StringBuilder summary = new StringBuilder();
                    summary.append("Result: ").append(rec.getBrief());
                    if (!rec.getRenderer().isEmpty()) summary.append("\nRenderer: ").append(rec.getRenderer());
                    if (!rec.getSpeed().isEmpty()) summary.append("\nSpeed: ").append(rec.speedSummary());
                    if (rec.getGated() && !rec.getGatedReason().isEmpty()) {
                        summary.append("\nReason: ").append(rec.getGatedReason());
                    }
                    showChildDialog(new AlertDialog.Builder(mLauncher)
                            .setTitle(drv.getName())
                            .setMessage(summary.toString())
                            .setPositiveButton(android.R.string.ok, null)
                            .create());
                },
                err -> {
                    ProgressLayout.clearProgress(ProgressLayout.DRIVER_CHECK);
                    notifyChanged();
                    String msg = err.getMessage() != null ? err.getMessage() : "Driver check failed";
                    Toast.makeText(mAppCtx, msg, Toast.LENGTH_LONG).show();
                }
        );
    }
}
