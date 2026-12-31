// Adapted from JulioFerrero/pocket-foundry@7bb35b37 (GameImport.kt), GPL-3.0.
// Supports both standard wrapped (factorio/bin/arm64/factorio) and root-level (./bin/arm64/factorio) archives.
package io.github.cozmicat123.factorio.core.game

import android.content.Context
import android.net.Uri
import android.util.Log
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.ProgressInputStream
import io.github.cozmicat123.factorio.core.system.TAG
import io.github.cozmicat123.factorio.core.system.Uris
import io.github.cozmicat123.factorio.core.system.untarXz
import org.json.JSONObject
import java.io.File
import java.io.IOException

object GameImport {
    fun installedVersion(context: Context): String? {
        val paths = Paths(context)
        if (refusal(paths, paths.game) != null || !paths.gameInfo.exists()) return null
        return try {
            JSONObject(paths.gameInfo.readText()).getString("version")
        } catch (e: Exception) {
            Log.w(TAG, "The game's info.json is unreadable: import it again", e)
            null
        }
    }

    fun installedRefusal(context: Context): String? {
        val paths = Paths(context)
        return if (paths.game.exists()) refusal(paths, paths.game) else null
    }

    fun importArchive(context: Context, uri: Uri, onPercent: (Int) -> Unit) = import(context, uri, onPercent)

    fun import(context: Context, uri: Uri, onPercent: (Int) -> Unit) {
        val paths = Paths(context)
        val started = System.nanoTime()
        val staging = paths.gameStaging
        staging.deleteRecursively()
        try {
            ProgressInputStream(Uris.open(context, uri), Uris.size(context, uri), onPercent).use {
                untarXz(it, staging, strip = 0)
            }
            val root = locateGameRoot(paths, staging)
            refusal(paths, root)?.let { throw IOException(it) }
            replace(paths, root)
            if (root != staging) staging.deleteRecursively()
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw e
        }
        Log.i(TAG, "Imported the game in ${(System.nanoTime() - started) / 1_000_000} ms")
    }

    /**
     * Official factorio.com tarballs wrap files in a top-level factorio/ folder, while repacked
     * tarballs may place bin/ and data/ directly at ./. Locate whichever contains bin/arm64/factorio.
     */
    internal fun locateGameRoot(paths: Paths, staging: File): File {
        val binaryRel = paths.gameBinary.relativeTo(paths.game)
        if (staging.resolve(binaryRel).isFile) return staging
        val subdirs = staging.listFiles()?.filter { it.isDirectory }.orEmpty()
        subdirs.firstOrNull { it.resolve(binaryRel).isFile }?.let { return it }
        if (subdirs.size == 1) return subdirs.first()
        return staging
    }

    /** The old game is moved aside, not deleted, until the new one is in place: a failed move would lose it. */
    internal fun replace(paths: Paths, staging: File, move: (File, File) -> Boolean = File::renameTo) {
        val old = paths.gameReplaced
        if (old.exists() && !paths.game.exists()) move(old, paths.game)
        if (paths.game.exists()) {
            old.deleteRecursively()
            if (!move(paths.game, old)) throw IOException("Couldn't move the game into place")
        }
        if (!move(staging, paths.game)) {
            if (old.exists()) move(old, paths.game)
            throw IOException("Couldn't move the game into place")
        }
        old.deleteRecursively()
    }

    fun refusal(paths: Paths, dir: File): String? {
        val binary = paths.gameBinary.relativeTo(paths.game)
        val sprites = File(paths.baseGraphics, "entity").relativeTo(paths.game)
        return when {
            !dir.resolve(binary).exists() -> "That isn't the Linux arm64 build of Factorio ($binary is missing)"
            !hasSprites(dir.resolve(sprites)) -> HEADLESS
            else -> null
        }
    }

    const val HEADLESS = "That's Factorio's headless server, which has no graphics: import the full game."

    private fun hasSprites(dir: File) = dir.walk().any { it.isFile && it.extension == "png" }
}
