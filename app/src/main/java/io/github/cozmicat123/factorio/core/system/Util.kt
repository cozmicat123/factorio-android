// Adapted from JulioFerrero/pocket-foundry@7bb35b37 (core/system/Util.kt), GPL-3.0.
package io.github.cozmicat123.factorio.core.system

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlin.concurrent.thread

const val TAG = "FactorioAndroid"
const val MIB = 1 shl 20

const val REPOSITORY = "cozmicat123/factorio-android"
const val GITHUB = "https://github.com/$REPOSITORY"

val mainHandler by lazy { Handler(Looper.getMainLooper()) }

fun <T> background(name: String, work: () -> T, onDone: (Result<T>) -> Unit) {
    thread(name = "fa-$name") {
        val result = runCatching(work)
        mainHandler.post { onDone(result) }
    }
}

fun Context.appVersion(): String =
    runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "0"

fun File.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    forEachBlock(1 shl 16) { chunk, n -> digest.update(chunk, 0, n) }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

fun File.readOrEmpty(): String = runCatching { readText() }.getOrDefault("")

fun jsonOrNull(text: String?): JSONObject? = text?.let { runCatching { JSONObject(it) }.getOrNull() }

fun JSONArray.strings() = List(length()) { getString(it) }
fun JSONArray.objects() = List(length()) { getJSONObject(it) }

object Uris {
    fun open(context: Context, uri: Uri): InputStream =
        context.contentResolver.openInputStream(uri) ?: throw IOException("Can't open the selected file")

    fun displayName(context: Context, uri: Uri): String? =
        query(context, uri, OpenableColumns.DISPLAY_NAME, Cursor::getString)

    fun lastModified(context: Context, uri: Uri): Long? = try {
        query(context, uri, DocumentsContract.Document.COLUMN_LAST_MODIFIED, Cursor::getLong)?.takeIf { it > 0 }
    } catch (_: IllegalArgumentException) {
        null
    }

    fun size(context: Context, uri: Uri): Long =
        query(context, uri, OpenableColumns.SIZE, Cursor::getLong) ?: 0L

    private fun <T> query(context: Context, uri: Uri, column: String, read: (Cursor, Int) -> T): T? =
        context.contentResolver.query(uri, arrayOf(column), null, null, null)?.use { cursor ->
            val i = cursor.getColumnIndex(column)
            if (i >= 0 && cursor.moveToFirst() && !cursor.isNull(i)) read(cursor, i) else null
        }
}
