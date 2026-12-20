package io.github.cozmicat123.factorio.core.drivers

import android.content.Context
import android.net.Uri
import android.os.Build
import io.github.cozmicat123.factorio.core.drivers.DriverCatalog.Vendor
import io.github.cozmicat123.factorio.core.runtime.FactorioNative
import io.github.cozmicat123.factorio.core.system.Http
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.Uris
import io.github.cozmicat123.factorio.core.system.jsonOrNull
import io.github.cozmicat123.factorio.core.system.sha256
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Manages AdrenoTools Vulkan driver .zip packages (Turnip, QCOM, PanVK, RADV)
 * inside getFilesDir()/drivers with native gpu_gating.c meta + ELF64 validation.
 */
object DriverStore {
    data class InstalledDriver(
        val id: String,
        val name: String,
        val libraryName: String,
        val vendor: Vendor,
        val dir: File,
        val sourceFile: String,
        val version: String,
        val sourceId: String = "",
        val releaseTag: String = "",
        val assetSha256: String = "",
        val metaVendor: String = "",
    ) {
        val libraryFile: File get() = File(dir, libraryName)
        val isQualcommProprietary: Boolean
            get() {
                val isOpenSource = listOf(name, sourceFile, sourceId, metaVendor, libraryName).any { s ->
                    s.contains("turnip", ignoreCase = true) ||
                        s.contains("freedreno", ignoreCase = true) ||
                        s.contains("mesa", ignoreCase = true)
                }
                if (isOpenSource) return false
                return metaVendor.contains("qualcomm", ignoreCase = true) ||
                    libraryName.contains("adreno", ignoreCase = true) ||
                    Regex("""^vulkan\.ad[r0-9].*\.so$""", RegexOption.IGNORE_CASE).matches(libraryName)
            }
    }

    private const val META_JSON = "meta.json"
    private const val INSTALL_INFO = "fa_driver.json"

    fun list(paths: Paths): List<InstalledDriver> {
        val root = paths.drivers
        if (!root.isDirectory) return emptyList()
        return root.listFiles().orEmpty()
            .filter { it.isDirectory }
            .sortedByDescending { it.lastModified() }
            .mapNotNull(::readInstalled)
    }

    fun find(paths: Paths, id: String?): InstalledDriver? =
        if (id.isNullOrBlank()) null else list(paths).firstOrNull { it.id == id }

    fun remove(paths: Paths, id: String) {
        File(paths.drivers, id).deleteRecursively()
    }

    fun importFromUri(context: Context, uri: Uri, deviceVendor: Vendor): InstalledDriver {
        val paths = Paths(context)
        val displayName = Uris.displayName(context, uri) ?: "driver.zip"
        return Uris.open(context, uri).use { input ->
            installZipStream(paths, input, displayName, deviceVendor, Build.VERSION.SDK_INT)
        }
    }

    fun downloadAndInstall(
        paths: Paths,
        release: DriverCatalog.ResolvedRelease,
        deviceVendor: Vendor,
        onPercent: (Int) -> Unit,
    ): InstalledDriver {
        paths.ensureRuntimeDirs()
        val tmpZip = File(paths.tmp, "download-${release.source.id}.zip")
        try {
            Http.download(release.downloadUrl, tmpZip, onPercent)
            if (release.expectedSha256 != null) {
                val actual = tmpZip.sha256()
                if (!actual.equals(release.expectedSha256, ignoreCase = true)) {
                    throw IOException("SHA-256 mismatch for ${release.assetName} (expected ${release.expectedSha256.take(12)}, got ${actual.take(12)})")
                }
            }
            val zipSha = release.expectedSha256 ?: tmpZip.sha256()
            return tmpZip.inputStream().use { input ->
                installZipStream(
                    paths = paths,
                    input = input,
                    sourceName = release.assetName,
                    deviceVendor = deviceVendor,
                    sdkInt = Build.VERSION.SDK_INT,
                    sourceId = release.source.id,
                    releaseTag = release.tag,
                    assetSha256 = zipSha,
                )
            }
        } finally {
            tmpZip.delete()
        }
    }

    internal fun installZipStream(
        paths: Paths,
        input: InputStream,
        sourceName: String,
        deviceVendor: Vendor,
        sdkInt: Int,
        sourceId: String = "",
        releaseTag: String = "",
        assetSha256: String = "",
        validateEntry: (String) -> Boolean = { FactorioNative.nativeIsSafeArchiveEntry(it) },
        validateMeta: (String, String, Int, Int, String, Int, Int) -> String = { n, l, sv, ma, v, dv, sdk ->
            FactorioNative.nativeValidateDriverMeta(n, l, sv, ma, v, dv, sdk)
        },
        validateElf: (String) -> String = { FactorioNative.nativeValidateDriverElf(it) },
    ): InstalledDriver {
        paths.ensureRuntimeDirs()
        val staging = paths.driverStaging
        staging.deleteRecursively()
        staging.mkdirs()
        try {
            extractZipSafely(input, staging, validateEntry)
            val metaFile = File(staging, META_JSON)
            if (!metaFile.isFile) {
                throw IOException("Not an AdrenoTools driver archive: missing $META_JSON")
            }
            val meta = jsonOrNull(metaFile.readText())
                ?: throw IOException("Invalid $META_JSON in $sourceName")
            val name = meta.optString("name").ifBlank { sourceName.removeSuffix(".zip") }
            val libName = meta.optString("libraryName")
            val schemaVersion = meta.optInt("schemaVersion", 0)
            val minApi = meta.optInt("minApi", 28)
            val vendorStr = meta.optString("vendor")
            val driverVersion = meta.optString("driverVersion").ifBlank { meta.optString("version") }

            val metaCheck = validateMeta(name, libName, schemaVersion, minApi, vendorStr, deviceVendor.code, sdkInt)
            val parts = metaCheck.split('|', limit = 3)
            val status = parts.getOrElse(0) { "REJECT" }
            val drvVendor = Vendor.fromCode(parts.getOrElse(1) { "0" }.toIntOrNull() ?: 0)
            val reason = parts.getOrElse(2) { "Driver metadata rejected" }
            if (status == "REJECT") {
                throw IOException(reason)
            }

            val libFile = File(staging, libName)
            if (!libFile.isFile) {
                throw IOException("Driver library '$libName' listed in $META_JSON is missing from archive")
            }
            val elfCheck = validateElf(libFile.absolutePath)
            val elfParts = elfCheck.split('|', limit = 2)
            if (elfParts.getOrElse(0) { "REJECT" } == "REJECT") {
                throw IOException(elfParts.getOrElse(1) { "Invalid ARM64 ELF binary" })
            }

            val hashId = libFile.sha256().take(16)
            val target = File(paths.drivers, hashId)
            target.deleteRecursively()
            if (!staging.renameTo(target)) {
                throw IOException("Couldn't move driver into place")
            }
            val info = JSONObject().apply {
                put("id", hashId)
                put("name", name)
                put("libraryName", libName)
                put("vendorCode", drvVendor.code)
                put("sourceFile", sourceName)
                put("version", driverVersion)
                if (sourceId.isNotBlank()) put("sourceId", sourceId)
                if (releaseTag.isNotBlank()) put("releaseTag", releaseTag)
                if (assetSha256.isNotBlank()) put("assetSha256", assetSha256)
                if (vendorStr.isNotBlank()) put("metaVendor", vendorStr)
            }
            File(target, INSTALL_INFO).writeText(info.toString(2))
            return InstalledDriver(
                id = hashId,
                name = name,
                libraryName = libName,
                vendor = drvVendor,
                dir = target,
                sourceFile = sourceName,
                version = driverVersion,
                sourceId = sourceId,
                releaseTag = releaseTag,
                assetSha256 = assetSha256,
                metaVendor = vendorStr,
            )
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw e
        }
    }

    internal fun extractZipSafely(input: InputStream, dest: File, isSafeEntry: (String) -> Boolean) {
        val canonicalRoot = dest.canonicalFile
        ZipInputStream(input).use { zis ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val entry = zis.nextEntry ?: break
                val rawName = entry.name
                if (!isSafeEntry(rawName)) {
                    throw IOException("Unsafe archive entry: $rawName")
                }
                val outFile = File(canonicalRoot, rawName).canonicalFile
                if (outFile != canonicalRoot && !outFile.path.startsWith(canonicalRoot.path + File.separator)) {
                    throw IOException("Archive entry escapes driver directory: $rawName")
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    outFile.outputStream().use { out ->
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
    }

    private fun readInstalled(dir: File): InstalledDriver? {
        val info = jsonOrNull(File(dir, INSTALL_INFO).takeIf { it.isFile }?.readText()) ?: return null
        val libName = info.optString("libraryName")
        if (libName.isBlank() || !File(dir, libName).isFile) return null
        return InstalledDriver(
            id = info.optString("id", dir.name),
            name = info.optString("name", dir.name),
            libraryName = libName,
            vendor = Vendor.fromCode(info.optInt("vendorCode", 0)),
            dir = dir,
            sourceFile = info.optString("sourceFile", ""),
            version = info.optString("version", ""),
            sourceId = info.optString("sourceId", ""),
            releaseTag = info.optString("releaseTag", ""),
            assetSha256 = info.optString("assetSha256", ""),
            metaVendor = info.optString("metaVendor", ""),
        )
    }
}
