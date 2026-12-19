package io.github.cozmicat123.factorio.core.system

import java.io.File
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Lightweight lifecycle-only launcher logger.
 * Never intercepts Factorio's stdout/stderr during gameplay (Factorio writes
 * factorio-current.log directly in native C++).
 */
object LauncherLog {
    private val TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)
    private const val MAX_BYTES = 256 * 1024L

    @Synchronized
    fun write(file: File, message: String) {
        runCatching {
            file.parentFile?.mkdirs()
            if (file.exists() && file.length() > MAX_BYTES) {
                val tail = file.readText().takeLast((MAX_BYTES / 2).toInt())
                file.writeText(tail)
            }
            val stamp = LocalTime.now().format(TIME)
            file.appendText("[$stamp] $message\n")
        }
    }

    @Synchronized
    fun clear(file: File) {
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText("")
        }
    }
}
