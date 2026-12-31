// Copied & adapted from MojoLauncher/MojoLauncher@803b104c (DriverViewAdapter.java), LGPL-3.0.
package io.github.cozmicat123.factorio.ui.drivers;

import android.annotation.SuppressLint;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

import io.github.cozmicat123.factorio.LauncherActivity;
import io.github.cozmicat123.factorio.R;
import io.github.cozmicat123.factorio.core.drivers.DriverCatalog.Vendor;
import io.github.cozmicat123.factorio.core.drivers.DriverProbe;
import io.github.cozmicat123.factorio.core.drivers.DriverStore;
import io.github.cozmicat123.factorio.core.drivers.DriverStore.DriverKind;
import io.github.cozmicat123.factorio.core.drivers.DriverStore.InstalledDriver;
import io.github.cozmicat123.factorio.core.runtime.BackendPlanner;
import io.github.cozmicat123.factorio.core.system.AsyncRunner;
import io.github.cozmicat123.factorio.core.system.Paths;
import io.github.cozmicat123.factorio.core.system.Settings;
import io.github.cozmicat123.factorio.ui.mojo.PackageAdapter;
import io.github.cozmicat123.factorio.ui.mojo.ProgressLayout;

public class DriverViewAdapter extends PackageAdapter<DriverViewAdapter.DriverViewHolder> {
    private final DriverConfigDialog mConfigDialog;
    private final LauncherActivity mLauncher;
    private final Paths mPaths;
    private final Settings mSettings;
    private final List<InstalledDriver> mDrivers = new ArrayList<>();

    public DriverViewAdapter(
            @NonNull DriverConfigDialog dialog,
            @NonNull LauncherActivity launcher,
            @NonNull Paths paths,
            @NonNull Settings settings
    ) {
        super(dialog);
        mConfigDialog = dialog;
        mLauncher = launcher;
        mPaths = paths;
        mSettings = settings;
        refreshList();
    }

    public void refreshList() {
        Vendor vendor = mLauncher.deviceVendor();
        mDrivers.clear();
        for (InstalledDriver drv : DriverStore.INSTANCE.list(mPaths)) {
            if (drv.getVendor() == Vendor.UNKNOWN || drv.getVendor() == vendor) {
                mDrivers.add(drv);
            }
        }
    }

    @NonNull
    @Override
    public DriverViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View recyclableView = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_package_selector, parent, false);
        return new DriverViewHolder(recyclableView);
    }

    @Override
    public void onBindViewHolder(@NonNull DriverViewHolder holder, int position) {
        if (mDrivers.isEmpty()) {
            holder.bind(null, position);
        } else {
            holder.bind(mDrivers.get(position), position);
        }
    }

    @Override
    public int getItemCount() {
        return Math.max(1, mDrivers.size());
    }

    @Override
    protected DriverViewHolder abstractHolder(View recyclableView) {
        return new DriverViewHolder(recyclableView);
    }

    public boolean isDefault(@Nullable InstalledDriver driver) {
        if (driver == null) return false;
        return mSettings.getCustomDriverId().equals(driver.getId())
                && mSettings.getBackend() == driver.getBackendChoice();
    }

    public void setDefault(@NonNull InstalledDriver driver) {
        mSettings.setBackend(driver.getBackendChoice());
        mSettings.setCustomDriverId(driver.getId());
    }

    public class DriverViewHolder extends PackageAdapter.AbstractHolder<InstalledDriver> implements View.OnClickListener {
        @Nullable private InstalledDriver mCurrentDriver;

        public DriverViewHolder(View itemView) {
            super(itemView);
            setupOnClickListeners();
        }

        private void setupOnClickListeners() {
            mSetDefaultButton.setOnClickListener(v -> {
                if (mCurrentDriver == null) return;
                setDefault(mCurrentDriver);
                mConfigDialog.notifyChanged();
                DriverViewAdapter.this.dialog.close();
            });
            mDeleteButton.setOnClickListener(this);
            itemView.setOnClickListener(v -> {
                if (mCurrentDriver != null && !isEditing()) {
                    mConfigDialog.showDriverDetails(mCurrentDriver);
                }
            });
        }

        @Override
        public void bind(@Nullable InstalledDriver driver, int pos) {
            mCurrentDriver = driver;
            if (mCurrentDriver == null) {
                mNameTextView.setText(R.string.driver_config_empty_title);
                mExtraNameTextView.setText(R.string.driver_config_empty_subtitle);
                mSetDefaultButton.setVisibility(View.GONE);
                mDeleteButton.setVisibility(View.GONE);
                return;
            }
            updateButtonsVisibility();
            String key = DriverProbe.INSTANCE.driverKey(mCurrentDriver.getBackendChoice(), mCurrentDriver.getId());
            DriverProbe.Record rec = DriverProbe.INSTANCE.readRecord(mSettings, key);
            StringBuilder extra = new StringBuilder();
            extra.append(mCurrentDriver.getKind() == DriverKind.OPENGL ? "OpenGL" : "Vulkan");
            String ver = !mCurrentDriver.getVersion().isEmpty()
                    ? mCurrentDriver.getVersion()
                    : mCurrentDriver.getReleaseTag();
            if (!ver.isEmpty()) {
                extra.append(" \u00b7 ").append(ver);
            }
            if (rec != null) {
                extra.append(" \u00b7 ").append(rec.getBrief());
            }

            mNameTextView.setText(mCurrentDriver.getName());
            mExtraNameTextView.setText(extra.toString());

            boolean isPreferred = isDefault(mCurrentDriver);
            mSetDefaultButton.setEnabled(!isPreferred);
            mSetDefaultButton.setText(isPreferred ? R.string.driver_config_already_used : R.string.driver_config_use);
        }

        private void updateButtonsVisibility() {
            mSetDefaultButton.setVisibility(isEditing() ? View.GONE : View.VISIBLE);
            mDeleteButton.setVisibility(isEditing() ? View.VISIBLE : View.GONE);
        }

        @SuppressLint("NotifyDataSetChanged")
        private void afterDelete(@NonNull InstalledDriver removed) {
            if (mSettings.getCustomDriverId().equals(removed.getId())) {
                mSettings.setCustomDriverId("");
                Settings.BackendChoice b = mSettings.getBackend();
                if (b == Settings.BackendChoice.ZINK_CUSTOM || b == Settings.BackendChoice.GL_CUSTOM) {
                    mSettings.setBackend(BackendPlanner.INSTANCE.defaultBackendFor(mLauncher.deviceProfile()));
                }
            }
            refreshList();
            mConfigDialog.notifyChanged();
            notifyDataSetChanged();
        }

        @Override
        public void onClick(View v) {
            InstalledDriver target = mCurrentDriver;
            if (target == null) return;
            if (!ProgressLayout.ensureNoOngoingTasks(mContext)) return;
            mDeleteButton.setEnabled(false);
            AsyncRunner.executor.execute(() -> {
                DriverStore.INSTANCE.remove(mPaths, target.getId());
                mDeleteButton.post(() -> {
                    mDeleteButton.setEnabled(true);
                    if (!mLauncher.isFinishing() && !mLauncher.isDestroyed()) {
                        afterDelete(target);
                    }
                });
            });
        }
    }
}
