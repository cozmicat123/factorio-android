// Adapted from JulioFerrero/pocket-foundry@7bb35b37 (core/system/Phone.kt), GPL-3.0.
package io.github.cozmicat123.factorio.core.system

import android.app.ActivityManager
import android.content.Context

class Phone(val ramBytes: Long, val lowRam: Boolean, val cores: Int) {
    val small get() = lowRam || ramBytes < SMALL

    val ramGb get() = SIZES_GB.firstOrNull { (it.toLong() shl 30) >= ramBytes } ?: ((ramBytes shr 30) + 1).toInt()

    fun summary(gpu: String?) = listOfNotNull("$ramGb GB RAM", "$cores cores", gpu).joinToString(" · ")

    companion object {
        private const val SMALL = 4L shl 30
        private val SIZES_GB = listOf(1, 2, 3, 4, 6, 8, 12, 16, 18, 24, 32)

        fun of(context: Context): Phone {
            val am = context.applicationContext.getSystemService(ActivityManager::class.java)
            val info = ActivityManager.MemoryInfo().also(am::getMemoryInfo)
            return Phone(info.totalMem, am.isLowRamDevice, Runtime.getRuntime().availableProcessors())
        }
    }
}
