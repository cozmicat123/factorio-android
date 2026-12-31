// Copied & adapted from MojoLauncher/MojoLauncher@803b104c (LauncherActivity.java), LGPL-3.0.
package io.github.cozmicat123.factorio;

import static android.content.res.Configuration.ORIENTATION_PORTRAIT;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.view.View;
import android.widget.ImageButton;
import android.widget.Toast;

import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentContainerView;
import androidx.fragment.app.FragmentManager;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;

import java.io.File;

import io.github.cozmicat123.factorio.core.drivers.DriverCatalog.Vendor;
import io.github.cozmicat123.factorio.core.drivers.DriverProbe;
import io.github.cozmicat123.factorio.core.drivers.Gpu;
import io.github.cozmicat123.factorio.core.game.GameImport;
import io.github.cozmicat123.factorio.core.runtime.BackendPlanner;
import io.github.cozmicat123.factorio.core.runtime.BootSentinel;
import io.github.cozmicat123.factorio.core.runtime.FactorioNative;
import io.github.cozmicat123.factorio.core.saves.Saves;
import io.github.cozmicat123.factorio.core.system.AsyncRunner;
import io.github.cozmicat123.factorio.core.system.LauncherLog;
import io.github.cozmicat123.factorio.core.system.Paths;
import io.github.cozmicat123.factorio.core.system.Phone;
import io.github.cozmicat123.factorio.core.system.Settings;
import io.github.cozmicat123.factorio.core.system.Uris;
import io.github.cozmicat123.factorio.ui.fragments.MainMenuFragment;
import io.github.cozmicat123.factorio.ui.mojo.MojoHeaderView;
import io.github.cozmicat123.factorio.ui.mojo.ProgressKeeper;
import io.github.cozmicat123.factorio.ui.mojo.ProgressLayout;
import io.github.cozmicat123.factorio.ui.prefs.LauncherPreferenceFragment;
import kotlin.Unit;

public class LauncherActivity extends BaseActivity
        implements PreferenceFragmentCompat.OnPreferenceStartFragmentCallback {
    public static final String SETTING_FRAGMENT_TAG = "SETTINGS_FRAGMENT";
    private static final String STATE_SAFE_MODE = "safe_mode_prompt";
    public static final Uri DOWNLOADS = DocumentsContract.buildDocumentUri(
            "com.android.externalstorage.documents",
            "primary:Download"
    );

    private static boolean sProbedOnStart = false;

    private Paths mPaths;
    private Settings mSettings;
    private MojoHeaderView mHeaderBar;
    private FragmentContainerView mFragmentView;
    private ImageButton mSettingsButton;
    private ProgressLayout mProgressLayout;
    private ActivityResultLauncher<String> mRequestPermissionLauncher;
    private ActivityResultLauncher<Intent> mGamePickerLauncher;
    private AlertDialog mActiveDialog;

    private boolean mSafeModePrompt = false;
    private Vendor mCachedVendor = null;

    /* Allows to switch from one button "type" to another */
    private final FragmentManager.FragmentLifecycleCallbacks mFragmentCallbackListener =
            new FragmentManager.FragmentLifecycleCallbacks() {
                @Override
                public void onFragmentResumed(@NonNull FragmentManager fm, @NonNull Fragment f) {
                    mSettingsButton.setImageDrawable(ContextCompat.getDrawable(
                            LauncherActivity.this,
                            f instanceof MainMenuFragment ? R.drawable.ic_px_sliders : R.drawable.ic_px_home
                    ));
                    updateHeader();
                }
            };

    /* Listener for the settings fragment */
    private final View.OnClickListener mSettingButtonListener = v -> {
        FragmentManager manager = getSupportFragmentManager();
        if (manager.isStateSaved()) return;
        Fragment fragment = manager.findFragmentById(mFragmentView.getId());
        if (fragment instanceof MainMenuFragment) {
            swapFragment(LauncherPreferenceFragment.class, SETTING_FRAGMENT_TAG, null);
        } else {
            // The setting button doubles as a home button now
            backToMainMenu();
        }
    };

    @Override
    protected boolean shouldIgnoreNotch() {
        return getResources().getConfiguration().orientation == ORIENTATION_PORTRAIT;
    }

    @Override
    public boolean setFullscreen() {
        return false;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mPaths = new Paths(this);
        mSettings = new Settings(this);
        mSafeModePrompt = savedInstanceState != null && savedInstanceState.getBoolean(STATE_SAFE_MODE, false);

        mPaths.ensureRuntimeDirs();
        Saves.INSTANCE.deleteInterrupted(mPaths);

        if (!mSettings.getDefaultsApplied()) {
            Phone phone = Phone.Companion.of(this);
            Settings.BackendChoice defaultBackend = BackendPlanner.INSTANCE.defaultBackendFor(deviceProfile());
            boolean hasBc = Gpu.INSTANCE.getTextureFormats().contains("BC");
            mSettings.applyAutoPresets(phone.getRamGb(), phone.getLowRam(), hasBc, defaultBackend, true);
            LauncherLog.INSTANCE.write(
                    mPaths.getLauncherLog(),
                    "Initialized defaults: " + defaultBackend.getLabel() + " (" + phone.summary(Gpu.INSTANCE.getName()) + ")"
            );
        }

        setContentView(R.layout.activity_mojo_ui);
        getWindow().setBackgroundDrawable(null);
        bindViews();

        mRequestPermissionLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(),
                isAllowed -> {
                    if (!isAllowed) {
                        AsyncRunner.runOnUiThread(() ->
                                Toast.makeText(this, R.string.notification_permission_toast, Toast.LENGTH_LONG).show());
                    }
                    refreshActiveFragment();
                }
        );

        mGamePickerLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                this::onGamePicked
        );

        if (savedInstanceState == null) {
            checkNotificationPermission();
        }

        mSettingsButton.setOnClickListener(mSettingButtonListener);
        ProgressKeeper.addTaskCountListener(mProgressLayout);

        mProgressLayout.observe(ProgressLayout.IMPORT_GAME);
        mProgressLayout.observe(ProgressLayout.DRIVER_INSTALL);
        mProgressLayout.observe(ProgressLayout.ANGLE_INSTALL);
        mProgressLayout.observe(ProgressLayout.DRIVER_CHECK);

        if (!sProbedOnStart) {
            sProbedOnStart = true;
            Context appCtx = getApplicationContext();
            AsyncRunner.run(
                    "sys-vk-probe",
                    () -> DriverProbe.INSTANCE.probeSystemZink(appCtx),
                    ok -> {
                        if (!isFinishing() && !isDestroyed()) {
                            updateHeader();
                            refreshActiveFragment();
                        }
                    },
                    err -> {}
            );
        }
        updateHeader();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(STATE_SAFE_MODE, mSafeModePrompt);
    }

    @Override
    protected void onStart() {
        super.onStart();
        getSupportFragmentManager().registerFragmentLifecycleCallbacks(mFragmentCallbackListener, true);
    }

    @Override
    protected void onStop() {
        getSupportFragmentManager().unregisterFragmentLifecycleCallbacks(mFragmentCallbackListener);
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (BootSentinel.INSTANCE.checkAfterGameExit(mPaths, mSettings)) {
            mSafeModePrompt = true;
            LauncherLog.INSTANCE.write(mPaths.getLauncherLog(), "2 consecutive early crashes detected — Safe Mode offered");
            Toast.makeText(
                    this,
                    "Factorio exited early twice. Tap Safe Mode to reset graphics.",
                    Toast.LENGTH_LONG
            ).show();
        }
        updateHeader();
        refreshActiveFragment();
    }

    @Override
    protected void onDestroy() {
        if (mActiveDialog != null) {
            mActiveDialog.dismiss();
            mActiveDialog = null;
        }
        mProgressLayout.cleanUpObservers();
        ProgressKeeper.removeTaskCountListener(mProgressLayout);
        super.onDestroy();
    }

    @Override
    public boolean onPreferenceStartFragment(@NonNull PreferenceFragmentCompat caller, @NonNull Preference pref) {
        String className = pref.getFragment();
        if (className == null) return false;
        FragmentManager fm = getSupportFragmentManager();
        if (fm.isStateSaved()) return false;
        Fragment fragment = fm.getFragmentFactory().instantiate(getClassLoader(), className);
        fragment.setArguments(pref.getExtras());
        fm.beginTransaction()
                .setReorderingAllowed(true)
                .addToBackStack(className)
                .replace(R.id.container_fragment, fragment, className)
                .commit();
        return true;
    }

    public void swapFragment(@NonNull Class<? extends Fragment> fragmentClass, @Nullable String fragmentTag, @Nullable Bundle bundle) {
        FragmentManager fm = getSupportFragmentManager();
        if (fm.isStateSaved()) return;
        fm.beginTransaction()
                .setReorderingAllowed(true)
                .addToBackStack(fragmentClass.getName())
                .replace(R.id.container_fragment, fragmentClass, bundle, fragmentTag)
                .commit();
    }

    public void backToMainMenu() {
        FragmentManager fm = getSupportFragmentManager();
        if (fm.isStateSaved()) return;
        fm.popBackStack(null, FragmentManager.POP_BACK_STACK_INCLUSIVE);
    }

    public void askForPermission(int minApi, @NonNull final String permission) {
        if (Build.VERSION.SDK_INT < minApi) return;
        mRequestPermissionLauncher.launch(permission);
    }

    public boolean checkForPermission(int minApi, @NonNull final String permission) {
        return Build.VERSION.SDK_INT < minApi
                || ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void checkNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                || mSettings.getSkipNotificationPrompt()
                || checkForPermission(Build.VERSION_CODES.TIRAMISU, Manifest.permission.POST_NOTIFICATIONS)) {
            return;
        }
        showNotificationPermissionReasoning();
    }

    private void showNotificationPermissionReasoning() {
        showDialog(new AlertDialog.Builder(this)
                .setTitle(R.string.notification_permission_dialog_title)
                .setMessage(R.string.notification_permission_dialog_text)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    handleNoNotificationPermission();
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        askForPermission(Build.VERSION_CODES.TIRAMISU, Manifest.permission.POST_NOTIFICATIONS);
                    }
                })
                .setNegativeButton(android.R.string.cancel, (d, w) -> handleNoNotificationPermission())
                .create());
    }

    private void handleNoNotificationPermission() {
        mSettings.setSkipNotificationPrompt(true);
    }

    public boolean isSafeModePrompt() {
        return mSafeModePrompt;
    }

    public Vendor deviceVendor() {
        if (mCachedVendor != null) return mCachedVendor;
        String renderer = Gpu.INSTANCE.getRenderer();
        Vendor v = Vendor.Companion.fromCode(FactorioNative.nativeClassifyGpuVendor(renderer != null ? renderer : ""));
        mCachedVendor = v;
        return v;
    }

    public BackendPlanner.DeviceProfile deviceProfile() {
        String renderer = Gpu.INSTANCE.getRenderer();
        return new BackendPlanner.DeviceProfile(
                deviceVendor(),
                renderer != null ? renderer : "",
                new File("/dev/kgsl-3d0").canRead(),
                Gpu.INSTANCE.hasVulkan(this),
                Gpu.INSTANCE.getTextureFormats().contains("BC"),
                mSettings.getSystemZinkProbed() && mSettings.getSystemZinkCapOk(),
                mSettings.getSystemZinkCapReason(),
                Build.VERSION.SDK_INT
        );
    }

    public void updateHeader() {
        if (mHeaderBar == null) return;
        String version = GameImport.INSTANCE.installedVersion(this);
        String title = version != null ? ("Factorio " + version) : getString(R.string.app_name);
        mHeaderBar.setTitle(title);
    }

    public void resetGraphicsSafeMode() {
        mSettings.resetGraphicsSafeMode();
        mSafeModePrompt = false;
        LauncherLog.INSTANCE.write(mPaths.getLauncherLog(), "Safe Mode applied: LTW + Low sprites");
        Toast.makeText(this, "Reset to Safe Mode (LTW + Low sprites)", Toast.LENGTH_SHORT).show();
        updateHeader();
        refreshActiveFragment();
    }

    public void pickGame() {
        if (!ProgressLayout.ensureNoOngoingTasks(this)) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(DocumentsContract.EXTRA_INITIAL_URI, DOWNLOADS);
        mGamePickerLauncher.launch(intent);
    }

    private void onGamePicked(ActivityResult result) {
        if (result.getResultCode() != RESULT_OK || result.getData() == null) return;
        Uri uri = result.getData().getData();
        if (uri != null) importGame(uri);
    }

    private void importGame(@NonNull Uri uri) {
        Context appCtx = getApplicationContext();
        String name = Uris.INSTANCE.displayName(appCtx, uri);
        String fileName = name != null ? name : "Factorio archive";
        ProgressLayout.setProgress(ProgressLayout.IMPORT_GAME, 0, "Importing " + fileName + "\u2026");
        AsyncRunner.runVoid(
                "import-game",
                () -> GameImport.INSTANCE.importArchive(appCtx, uri, pct -> {
                    ProgressLayout.setProgress(ProgressLayout.IMPORT_GAME, pct, "Importing " + fileName + ": " + pct + "%");
                    return Unit.INSTANCE;
                }),
                () -> {
                    ProgressLayout.clearProgress(ProgressLayout.IMPORT_GAME);
                    String ver = GameImport.INSTANCE.installedVersion(appCtx);
                    LauncherLog.INSTANCE.write(new Paths(appCtx).getLauncherLog(), "Imported Factorio " + (ver != null ? ver : "unknown"));
                    Toast.makeText(appCtx, "Imported Factorio " + (ver != null ? ver : ""), Toast.LENGTH_SHORT).show();
                    if (!isFinishing() && !isDestroyed()) {
                        updateHeader();
                        refreshActiveFragment();
                    }
                },
                err -> {
                    ProgressLayout.clearProgress(ProgressLayout.IMPORT_GAME);
                    String msg = err.getMessage() != null ? err.getMessage() : "Import failed";
                    LauncherLog.INSTANCE.write(new Paths(appCtx).getLauncherLog(), "Import failed: " + msg);
                    if (!isFinishing() && !isDestroyed()) {
                        showDialog(new AlertDialog.Builder(this)
                                .setTitle("Import failed")
                                .setMessage(msg)
                                .setPositiveButton(android.R.string.ok, null)
                                .create());
                    } else {
                        Toast.makeText(appCtx, msg, Toast.LENGTH_LONG).show();
                    }
                }
        );
    }

    public void play(@Nullable File save) {
        Intent intent = new Intent(this, GameActivity.class);
        if (save != null) {
            intent.putExtra(GameActivity.EXTRA_LOAD_SAVE, save.getAbsolutePath());
        }
        startActivity(intent);
    }

    private void showDialog(@NonNull AlertDialog dialog) {
        if (mActiveDialog != null) {
            mActiveDialog.dismiss();
        }
        mActiveDialog = dialog;
        dialog.show();
    }

    private void refreshActiveFragment() {
        Fragment f = getSupportFragmentManager().findFragmentById(R.id.container_fragment);
        if (f instanceof MainMenuFragment) {
            ((MainMenuFragment) f).refreshUi();
        } else if (f instanceof LauncherPreferenceFragment) {
            ((LauncherPreferenceFragment) f).refreshState();
        }
    }

    /** Stuff all the view boilerplate here */
    private void bindViews() {
        mHeaderBar = findViewById(R.id.header_bar);
        mFragmentView = findViewById(R.id.container_fragment);
        mSettingsButton = findViewById(R.id.setting_button);
        mProgressLayout = findViewById(R.id.progress_layout);
    }
}
