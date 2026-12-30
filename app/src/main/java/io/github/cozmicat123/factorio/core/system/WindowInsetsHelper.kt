// Adapted from MojoLauncher/MojoLauncher@803b104c (Tools.setInsetsMode & LauncherPreferences.hasNotch), LGPL-3.0.
package io.github.cozmicat123.factorio.core.system

import android.app.Activity
import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager

object WindowInsetsHelper {
    fun apply(activity: Activity, fullscreen: Boolean, ignoreNotch: Boolean, barColor: Int = Color.BLACK) {
        val window = activity.window
        val insetView = activity.findViewById<View>(android.R.id.content) ?: return
        val noSystemBars = fullscreen && !activity.isInMultiWindowMode
        val bgColor = if (noSystemBars) Color.BLACK else barColor

        val lp = window.attributes
        lp.layoutInDisplayCutoutMode = if (ignoreNotch) {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        } else {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
        }
        window.attributes = lp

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

        if (Build.VERSION.SDK_INT < 35) {
            @Suppress("DEPRECATION")
            window.setDecorFitsSystemWindows(false)
        }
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
                val insets = windowInsets.getInsets(mask)
                v.background = InsetBackground(insets, bgColor)
                v.setPadding(insets.left, insets.top, insets.right, insets.bottom)
            } else {
                v.setPadding(0, 0, 0, 0)
                v.background = null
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
