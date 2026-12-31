// Adapted from MojoLauncher/MojoLauncher@803b104c (Tools.java setInsetsMode & LauncherPreferences.hasNotch), LGPL-3.0.
package io.github.cozmicat123.factorio.core.system;

import static android.os.Build.VERSION.SDK_INT;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Rect;
import android.os.Build;
import android.util.Log;
import android.view.DisplayCutout;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.core.content.ContextCompat;

import java.util.List;
import java.util.function.Consumer;

import io.github.cozmicat123.factorio.R;

public final class WindowInsetsHelper {
    private WindowInsetsHelper() {}

    @RequiresApi(Build.VERSION_CODES.P)
    private static void setCutoutMode(Window window, boolean ignoreNotch) {
        WindowManager.LayoutParams layoutParams = window.getAttributes();
        if (SDK_INT >= Build.VERSION_CODES.R) {
            // Keep window extended into short edges so displayCutout() insets are always delivered
            // and applied cleanly via InsetBackground + content padding (including on API 35-37).
            layoutParams.layoutInDisplayCutoutMode = ignoreNotch
                    ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        } else {
            layoutParams.layoutInDisplayCutoutMode = ignoreNotch
                    ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER;
        }
        window.setAttributes(layoutParams);
        window.setFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN);
    }

    @SuppressWarnings("deprecation")
    private static void setLegacyFullscreen(View insetView, boolean fullscreen) {
        View.OnSystemUiVisibilityChangeListener listener = visibility -> {
            if (fullscreen && (visibility & View.SYSTEM_UI_FLAG_FULLSCREEN) == 0) {
                insetView.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
            } else if (!fullscreen) {
                insetView.setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
            }
        };
        listener.onSystemUiVisibilityChange(insetView.getSystemUiVisibility());
        insetView.setOnSystemUiVisibilityChangeListener(listener);
    }

    public static void setInsetsMode(@NonNull Activity activity, boolean noSystemBars, boolean ignoreNotch) {
        setInsetsMode(activity, noSystemBars, ignoreNotch, null);
    }

    public static void setInsetsMode(
            @NonNull Activity activity,
            boolean noSystemBars,
            boolean ignoreNotch,
            @Nullable Consumer<Insets> onApplied
    ) {
        Window window = activity.getWindow();
        View insetView = activity.findViewById(android.R.id.content);
        if (insetView == null) return;
        // Don't ignore system bars in window mode (will put game behind window button bar)
        if (activity.isInMultiWindowMode()) noSystemBars = false;

        int bgColor;
        // The status bars are completely transparent and will take their color from the inset view
        // background drawable.
        if (!noSystemBars) bgColor = ContextCompat.getColor(activity, R.color.background_status_bar);
        else bgColor = Color.BLACK;

        setCutoutMode(window, ignoreNotch);

        // The AppCompat APIs don't work well, and break when opening alert dialogs on older Android
        // versions. Use the legacy fullscreen flags for lower APIs. (notch is already handled above)
        if (SDK_INT < Build.VERSION_CODES.R) {
            setLegacyFullscreen(insetView, noSystemBars);
            return;
        }
        // targetSdk is 34, so edge-to-edge is not auto-forced on API 35+; always opt in here.
        @SuppressWarnings("deprecation")
        final Window w = window;
        w.setDecorFitsSystemWindows(false);

        WindowInsetsController insetsController = window.getInsetsController();
        if (insetsController != null) {
            insetsController.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            if (noSystemBars) insetsController.hide(WindowInsets.Type.systemBars());
            else insetsController.show(WindowInsets.Type.systemBars());
        }

        final boolean fFullscreen = noSystemBars;
        insetView.setOnApplyWindowInsetsListener((v, windowInsets) -> {
            int insetMask = 0;
            if (!fFullscreen) insetMask |= WindowInsets.Type.systemBars();
            if (!ignoreNotch) insetMask |= WindowInsets.Type.displayCutout();
            if (insetMask != 0) {
                Insets insets = windowInsets.getInsets(insetMask);
                if (!ignoreNotch) {
                    DisplayCutout cutout = windowInsets.getDisplayCutout();
                    if (cutout != null) {
                        insets = Insets.max(insets, Insets.of(
                                cutout.getSafeInsetLeft(),
                                cutout.getSafeInsetTop(),
                                cutout.getSafeInsetRight(),
                                cutout.getSafeInsetBottom()
                        ));
                    }
                }
                v.setBackground(new InsetBackground(insets, bgColor));
                insetView.setPadding(insets.left, insets.top, insets.right, insets.bottom);
                if (onApplied != null) onApplied.accept(insets);
            } else {
                insetView.setPadding(0, 0, 0, 0);
                v.setBackground(null);
                if (onApplied != null) onApplied.accept(Insets.NONE);
            }
            return WindowInsets.CONSUMED;
        });
        insetView.requestApplyInsets();
    }

    /** Check if the device has a display cutout */
    public static boolean hasNotch(@NonNull Activity activity) {
        try {
            DisplayCutout cutout;
            if (SDK_INT >= Build.VERSION_CODES.S) {
                cutout = activity.getWindowManager().getCurrentWindowMetrics().getWindowInsets().getDisplayCutout();
            } else {
                WindowInsets rootInsets = activity.getWindow().getDecorView().getRootWindowInsets();
                cutout = rootInsets != null ? rootInsets.getDisplayCutout() : null;
            }
            if (cutout == null) return false;
            List<Rect> rects = cutout.getBoundingRects();
            for (Rect r : rects) {
                if (r.width() != 0 || r.height() != 0) return true;
            }
            return false;
        } catch (Exception e) {
            Log.i("NOTCH DETECTION", "No notch detected, or the device is in split screen mode");
            return false;
        }
    }
}
