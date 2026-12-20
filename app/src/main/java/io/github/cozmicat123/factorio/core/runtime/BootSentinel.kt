package io.github.cozmicat123.factorio.core.runtime

import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.Settings

/**
 * 2-crash early boot sentinel.
 * Written before launching :game; cleared once Factorio logs "Initialised OpenGL".
 * If the sentinel is still present on the next launcher resume, increments consecutiveEarlyCrashes.
 */
object BootSentinel {
    const val SAFE_MODE_THRESHOLD = 2

    fun markBootStarting(paths: Paths, backendId: String) {
        paths.bootSentinel.parentFile?.mkdirs()
        paths.bootSentinel.writeText(backendId)
    }

    /** Runs inside :game — only deletes the sentinel file; :main resets consecutiveEarlyCrashes on resume. */
    fun markBootSucceeded(paths: Paths) {
        paths.bootSentinel.delete()
    }

    /** Returns true if consecutive early crashes reached Safe Mode threshold. */
    fun checkAfterGameExit(paths: Paths, settings: Settings): Boolean {
        if (!paths.bootSentinel.exists()) {
            settings.consecutiveEarlyCrashes = 0
            return false
        }
        paths.bootSentinel.delete()
        val count = settings.consecutiveEarlyCrashes + 1
        settings.consecutiveEarlyCrashes = count
        return count >= SAFE_MODE_THRESHOLD
    }
}
