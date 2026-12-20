// Adapted from JulioFerrero/pocket-foundry@7bb35b37 (core/game/GameLogWatch.kt), GPL-3.0.
package io.github.cozmicat123.factorio.core.game

import java.io.File
import java.io.RandomAccessFile
import kotlin.concurrent.thread

/**
 * Lightweight tail watcher on Factorio's native factorio-current.log.
 * Ignores stale content from a prior run until Factorio rotates/rewrites the file,
 * clears the boot sentinel on "Initialised OpenGL", and detects Zink DEVICE LOST.
 */
class FactorioLogWatch(
    private val logFile: File,
    private val onOpenGlReady: () -> Unit,
    private val onFatalSignal: (String) -> Unit,
) {
    @Volatile private var running = false
    @Volatile private var readyFired = false
    private var startedTracking = false
    private var initialLength = -1L
    private var initialModified = -1L
    private var readOffset = 0L
    private var tail = ""

    fun start() {
        if (running) return
        running = true
        if (logFile.isFile) {
            initialLength = logFile.length()
            initialModified = logFile.lastModified()
            startedTracking = false
        } else {
            startedTracking = true
            readOffset = 0L
        }
        thread(name = "fa-log-watch", isDaemon = true) {
            while (running) {
                val chunk = readAppended()
                if (!chunk.isNullOrEmpty()) {
                    val text = tail + chunk
                    tail = text.takeLast(64)
                    if (!readyFired && OPENGL_READY in text) {
                        readyFired = true
                        onOpenGlReady()
                    }
                    if (DEVICE_LOST in text) {
                        running = false
                        onFatalSignal("Zink reported VK_ERROR_DEVICE_LOST.")
                        return@thread
                    }
                }
                try {
                    Thread.sleep(if (readyFired) 1000L else 250L)
                } catch (_: InterruptedException) {
                    return@thread
                }
            }
        }
    }

    fun stop() {
        running = false
    }

    private fun readAppended(): String? = runCatching {
        if (!logFile.isFile) return null
        val curLen = logFile.length()
        val curMod = logFile.lastModified()
        if (!startedTracking) {
            if (curLen != initialLength || curMod != initialModified) {
                startedTracking = true
                readOffset = 0L
            } else {
                return null
            }
        }
        RandomAccessFile(logFile, "r").use { raf ->
            val len = raf.length()
            if (len < readOffset) readOffset = 0L
            val delta = (len - readOffset).toInt()
            if (delta <= 0) return null
            val bytes = ByteArray(delta)
            raf.seek(readOffset)
            raf.readFully(bytes)
            readOffset = len
            bytes.decodeToString()
        }
    }.getOrNull()

    private companion object {
        const val OPENGL_READY = "Initialised OpenGL"
        const val DEVICE_LOST = "zink: DEVICE LOST!"
    }
}
