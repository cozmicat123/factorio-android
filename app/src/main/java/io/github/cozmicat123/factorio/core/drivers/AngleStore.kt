package io.github.cozmicat123.factorio.core.drivers

import io.github.cozmicat123.factorio.core.runtime.FactorioNative
import io.github.cozmicat123.factorio.core.runtime.GLESConstants
import io.github.cozmicat123.factorio.core.runtime.GLESProvider
import io.github.cozmicat123.factorio.core.system.Http
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.objects
import io.github.cozmicat123.factorio.core.system.sha256
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Manages optional external arm64-v8a ANGLE libraries extracted from MojoLauncher/AnglePlugin
 * into getFilesDir()/angle without inflating the APK.
 */
object AngleStore {
    const val REPO = "MojoLauncher/AnglePlugin"
    private const val ARM64_EGL_ENTRY = "lib/arm64-v8a/${GLESConstants.ANGLE_EGL}"
    private const val ARM64_GLES_ENTRY = "lib/arm64-v8a/${GLESConstants.ANGLE_GLES}"

    fun hasSystemAngle(): Boolean = GLESProvider.SystemAngleProvider().supported()
    fun hasExternalAngle(paths: Paths): Boolean = GLESProvider.ExternalAngleProvider(paths.angle).supported()
    fun hasAnyAngle(paths: Paths): Boolean = hasExternalAngle(paths) || hasSystemAngle()

    fun removeExternal(paths: Paths) {
        paths.angle.deleteRecursively()
    }

    fun downloadAndInstall(paths: Paths, onPercent: (Int) -> Unit) {
        paths.ensureRuntimeDirs()
        val raw = Http.get("https://api.github.com/repos/$REPO/releases/latest", timeoutMs = 15_000)
        val root = JSONObject(raw.decodeToString())
        val assets = root.optJSONArray("assets")?.objects().orEmpty()
        val asset = assets.firstOrNull { it.optString("name").endsWith(".apk", ignoreCase = true) }
            ?: throw IOException("No APK asset found in $REPO latest release")
        val url = asset.getString("browser_download_url")
        val expectedSha = asset.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")

        val tmpApk = File(paths.tmp, "angle-plugin.apk")
        try {
            Http.download(url, tmpApk, onPercent)
            if (expectedSha != null) {
                val actual = tmpApk.sha256()
                if (!actual.equals(expectedSha, ignoreCase = true)) {
                    throw IOException("SHA-256 mismatch for ANGLE package")
                }
            }
            tmpApk.inputStream().use { extractFromZip(paths, it) }
        } finally {
            tmpApk.delete()
        }
    }

    internal fun extractFromZip(
        paths: Paths,
        input: InputStream,
        validateElf: (String) -> String = { FactorioNative.nativeValidateDriverElf(it) },
    ) {
        val staging = File(paths.files, "angle.importing")
        staging.deleteRecursively()
        staging.mkdirs()
        try {
            val buf = ByteArray(64 * 1024)
            var foundEgl = false
            var foundGles = false
            ZipInputStream(input).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val dstName = when (entry.name) {
                        ARM64_EGL_ENTRY -> {
                            foundEgl = true
                            GLESConstants.ANGLE_EGL
                        }
                        ARM64_GLES_ENTRY -> {
                            foundGles = true
                            GLESConstants.ANGLE_GLES
                        }
                        else -> null
                    }
                    if (dstName != null) {
                        File(staging, dstName).outputStream().use { out ->
                            while (true) {
                                val n = zis.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                            }
                        }
                    }
                    zis.closeEntry()
                }
            }
            if (!foundEgl || !foundGles) {
                throw IOException("ANGLE package is missing arm64-v8a libraries")
            }
            for (name in listOf(GLESConstants.ANGLE_EGL, GLESConstants.ANGLE_GLES)) {
                val f = File(staging, name)
                val check = validateElf(f.absolutePath)
                if (check.startsWith("REJECT")) {
                    throw IOException(check.substringAfter('|', "Invalid ARM64 ELF ($name)"))
                }
            }
            paths.angle.deleteRecursively()
            if (!staging.renameTo(paths.angle)) {
                throw IOException("Couldn't move ANGLE libraries into place")
            }
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw e
        }
    }
}
