package io.github.cozmicat123.factorio.core.system

import android.content.Context
import android.os.Build
import android.view.WindowManager
import kotlin.math.roundToInt

/**
 * Shared landscape resolution calculator used by SettingsScreen, DriverDialog,
 * DriverProbe (SpeedTest), and GameActivity so displayed, benchmarked, and rendered
 * dimensions always match identically.
 */
object DisplaySize {
    val SCALES = listOf(100, 85, 75, 65, 50)
    const val DEFAULT_SCALE = 75

    fun nativeLandscape(context: Context): Pair<Int, Int> {
        val (w, h) = if (Build.VERSION.SDK_INT >= 30) {
            val b = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = context.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
        return maxOf(w, h) to minOf(w, h)
    }

    fun scaled(nativeW: Int, nativeH: Int, scalePercent: Int): Pair<Int, Int> {
        val s = scalePercent.coerceIn(50, 100) / 100f
        val w = ((nativeW * s).roundToInt() and 1.inv()).coerceAtLeast(640)
        val h = ((nativeH * s).roundToInt() and 1.inv()).coerceAtLeast(360)
        return w to h
    }

    fun scaled(context: Context, scalePercent: Int): Pair<Int, Int> {
        val (nw, nh) = nativeLandscape(context)
        return scaled(nw, nh, scalePercent)
    }
}
