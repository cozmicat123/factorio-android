// Adapted from JulioFerrero/pocket-foundry@7bb35b37, licensed under GPL-3.0.
package io.github.cozmicat123.factorio.core.system

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object Http {
    private const val TIMEOUT_MS = 15_000

    fun get(url: String, timeoutMs: Int = TIMEOUT_MS): ByteArray =
        connect(url, timeoutMs) { connection -> connection.inputStream.use { it.readBytes() } }

    fun download(url: String, file: File, onPercent: (Int) -> Unit) = connect(url) { connection ->
        ProgressInputStream(connection.inputStream, connection.contentLengthLong, onPercent).use { input ->
            file.outputStream().use { input.copyTo(it, 1 shl 16) }
        }
    }

    private fun <T> connect(url: String, timeoutMs: Int = TIMEOUT_MS, read: (HttpURLConnection) -> T): T {
        val address = URL(url)
        val connection = (address.openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs * 2
            setRequestProperty("User-Agent", "FactorioAndroid")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("${address.host} answered $code")
            return read(connection)
        } finally {
            connection.disconnect()
        }
    }
}
