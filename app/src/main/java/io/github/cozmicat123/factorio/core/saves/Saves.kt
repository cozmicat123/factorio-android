// Adapted from JulioFerrero/pocket-foundry@7bb35b37, licensed under GPL-3.0.
package io.github.cozmicat123.factorio.core.saves

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.Uris
import io.github.cozmicat123.factorio.core.system.sha256
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipFile

object Saves {
    fun all(paths: Paths): List<File> =
        paths.saves.listFiles { f -> f.name.endsWith(".zip") && !f.name.endsWith(".tmp.zip") }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()

    fun newest(paths: Paths): File? = all(paths).firstOrNull()

    /** Factorio offers autosaves cut short by a kill as Continue and can't open them. */
    fun deleteInterrupted(paths: Paths) {
        paths.saves.listFiles { f -> f.name.endsWith(".tmp.zip") }?.forEach { it.delete() }
    }

    fun export(context: Context, saves: List<File> = all(Paths(context))): String {
        val folder = "${Environment.DIRECTORY_DOWNLOADS}/Factorio Android/Saves " +
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss").format(LocalDateTime.now())
        val resolver = context.contentResolver
        for (save in saves) {
            val item = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, save.name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }) ?: throw IOException("Couldn't write ${save.name} to Downloads")
            try {
                val out = resolver.openOutputStream(item) ?: throw IOException("Couldn't write ${save.name} to Downloads")
                out.use { save.inputStream().use { input -> input.copyTo(it) } }
                resolver.update(item, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                resolver.delete(item, null, null)
                throw e
            }
        }
        return folder
    }

    fun importSaves(context: Context, uris: List<Uri>): Int = import(context, uris)

    fun import(context: Context, uris: List<Uri>): Int {
        val dir = Paths(context).saves.apply { mkdirs() }
        var added = 0
        for (uri in uris) {
            val incoming = File(dir, ".importing")
            context.contentResolver.openInputStream(uri)?.use { input -> incoming.outputStream().use { input.copyTo(it) } } ?: continue
            val target = if (isSave(incoming)) freeName(dir, Uris.displayName(context, uri), incoming) else null
            if (target == null) { incoming.delete(); continue }
            if (!incoming.renameTo(target)) throw IOException("Couldn't add ${target.name}")
            Uris.lastModified(context, uri)?.let { target.setLastModified(it) }
            added++
        }
        return added
    }

    /** A document provider can name a file anything, "../x.zip" too. */
    internal fun freeName(dir: File, name: String?, incoming: File): File? {
        // "x.tmp.zip" is how Factorio names an autosave in progress: all() hides it and deleteInterrupted deletes it.
        val base = name?.takeIf(GameFilesProvider::isPlainName)?.removeSuffix(".zip")?.removeSuffix(".tmp")
            ?.takeIf { it.isNotEmpty() } ?: "imported"
        var target = File(dir, "$base.zip")
        var n = 2
        while (target.exists()) {
            // A save can be too big to read whole.
            if (target.length() == incoming.length() && target.sha256() == incoming.sha256()) return null
            target = File(dir, "$base (${n++}).zip")
        }
        return target
    }

    /** Pickers may call a save any of these. */
    val MIME_TYPES = listOf("application/zip", "application/x-zip-compressed", "application/octet-stream")

    internal fun isSave(file: File) = try {
        ZipFile(file).use { zip ->
            zip.entries().asSequence().any { e -> e.name.substringAfterLast('/').let { it == "level.dat0" || it == "level-init.dat" } }
        }
    } catch (e: IOException) {
        false
    } catch (e: IllegalArgumentException) {
        false   // a zip made elsewhere can have entry names that aren't UTF-8
    }

}
