// Adapted from MojoLauncher/MojoLauncher@803b104c (Tools.setInsetsMode & LauncherPreferences.hasNotch), LGPL-3.0.
package io.github.cozmicat123.factorio.core.system

import android.app.Activity
import android.graphics.Color
import android.graphics.Insets
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager

object WindowInsetsHelper {
    fun apply(
        activity: Activity,
        fullscreen: Boolean,
        ignoreNotch: Boolean,
        barColor: Int = Color.BLACK,
        onApplied: ((Insets) -> Unit)? = null,
    ) {
        val window = activity.window
        val insetView = activity.findViewById<View>(android.R.id.content) ?: return
        val noSystemBars = fullscreen && !activity.isInMultiWindowMode
        val bgColor = if (noSystemBars) Color.BLACK else barColor

        val lp = window.attributes
        lp.layoutInDisplayCutoutMode = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && ignoreNotch ->
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                // Keep window extended into short edges so displayCutout() insets are always delivered
                // and applied cleanly via InsetBackground + content padding (including on API 35-37).
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            ignoreNotch ->
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            else ->
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
        }
        window.attributes = lp
        window.setFlags(
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        )

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            @Suppress("DEPRECATION")
            insetView.systemUiVisibility = if (noSystemBars) {
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            } else {
                View.SYSTEM_UI_FLAG_VISIBLE
            }
            return
        }

        // targetSdk is 34, so edge-to-edge is not auto-forced on API 35+; always opt in here.
        @Suppress("DEPRECATION")
        window.setDecorFitsSystemWindows(false)

        window.insetsController?.let { controller ->
            controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (noSystemBars) controller.hide(WindowInsets.Type.systemBars())
            else controller.show(WindowInsets.Type.systemBars())
        }

        insetView.setOnApplyWindowInsetsListener { v, windowInsets ->
            var mask = 0
            if (!noSystemBars) mask = mask or WindowInsets.Type.systemBars()
            if (!ignoreNotch) mask = mask or WindowInsets.Type.displayCutout()
            if (mask != 0) {
                var insets = windowInsets.getInsets(mask)
                if (!ignoreNotch) {
                    val cutout = windowInsets.displayCutout
                    if (cutout != null) {
                        insets = Insets.max(
                            insets,
                            Insets.of(
                                cutout.safeInsetLeft,
                                cutout.safeInsetTop,
                                cutout.safeInsetRight,
                                cutout.safeInsetBottom,
                            ),
                        )
                    }
                }
                v.background = InsetBackground(insets, bgColor)
                v.setPadding(insets.left, insets.top, insets.right, insets.bottom)
                onApplied?.invoke(insets)
            } else {
                v.setPadding(0, 0, 0, 0)
                v.background = null
                onApplied?.invoke(Insets.NONE)
            }
            WindowInsets.CONSUMED
        }
        insetView.requestApplyInsets()
    }

    fun hasNotch(activity: Activity): Boolean = runCatching {
        val rects = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            activity.windowManager.currentWindowMetrics.windowInsets.displayCutout?.boundingRects
        } else {
            activity.window.decorView.rootWindowInsets?.displayCutout?.boundingRects
        }
        rects?.any { it.width() != 0 || it.height() != 0 } == true
    }.getOrDefault(false)
}
