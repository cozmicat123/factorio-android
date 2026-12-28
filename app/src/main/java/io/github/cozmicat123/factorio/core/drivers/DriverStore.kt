package io.github.cozmicat123.factorio.core.drivers

import android.content.Context
import android.net.Uri
import android.os.Build
import io.github.cozmicat123.factorio.core.drivers.DriverCatalog.Vendor
import io.github.cozmicat123.factorio.core.runtime.FactorioNative
import io.github.cozmicat123.factorio.core.system.Http
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.Settings.BackendChoice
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
 * and external Bionic OpenGL/EGL driver .zip packages (Gallium Mesa Panfrost/RadeonSI/Freedreno,
 * MobileGlues, custom LTW) inside getFilesDir()/drivers with native gpu_gating.c ELF64 validation.
 */
object DriverStore {
    enum class DriverKind(val id: String) {
        VULKAN("vulkan"),
        OPENGL("opengl");

        companion object {
            fun fromId(id: String?): DriverKind =
                if (id.equals("opengl", ignoreCase = true) || id.equals("egl", ignoreCase = true) || id.equals("gles", ignoreCase = true)) {
                    OPENGL
                } else {
                    VULKAN
                }
        }
    }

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
        val kind: DriverKind = DriverKind.VULKAN,
        val mesaDriver: String = "",
        val isGlesWrapper: Boolean = false,
        val defaultEnv: Map<String, String> = emptyMap(),
    ) {
        val libraryFile: File get() = File(dir, libraryName)
        val backendChoice: BackendChoice
            get() = if (kind == DriverKind.OPENGL) BackendChoice.GL_CUSTOM else BackendChoice.ZINK_CUSTOM

        val isQualcommProprietary: Boolean
            get() {
                if (kind != DriverKind.VULKAN) return false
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
    private val KNOWN_GL_ENTRYPOINTS = listOf(
        "libEGL_mesa.so",
        "libmobileglues.so",
        "libltw.so",
        "libEGL.so",
    )
    private val ENV_KEY_RE = Regex("""^[A-Za-z_][A-Za-z0-9_]*$""")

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
            val meta = if (metaFile.isFile) {
                jsonOrNull(metaFile.readText()) ?: throw IOException("Invalid $META_JSON in $sourceName")
            } else {
                null
            }

            val detectedGlEntry = detectOpenGlEntrypoint(staging)
            val kind = classifyArchiveKind(meta, detectedGlEntry)
                ?: throw IOException("Not a supported driver archive: missing $META_JSON or OpenGL/EGL library")

            val name: String
            val libName: String
            val drvVendor: Vendor
            val vendorStr: String
            val driverVersion: String
            val mesaDriver: String
            val isGlesWrapper: Boolean
            val defaultEnv: Map<String, String>

            if (kind == DriverKind.VULKAN) {
                val m = meta ?: throw IOException("Not an AdrenoTools driver archive: missing $META_JSON")
                name = m.optString("name").ifBlank { sourceName.removeSuffix(".zip") }
                libName = m.optString("libraryName")
                val schemaVersion = m.optInt("schemaVersion", 0)
                val minApi = m.optInt("minApi", 28)
                vendorStr = m.optString("vendor")
                driverVersion = m.optString("driverVersion").ifBlank { m.optString("version") }

                val metaCheck = validateMeta(name, libName, schemaVersion, minApi, vendorStr, deviceVendor.code, sdkInt)
                val parts = metaCheck.split('|', limit = 3)
                val status = parts.getOrElse(0) { "REJECT" }
                drvVendor = Vendor.fromCode(parts.getOrElse(1) { "0" }.toIntOrNull() ?: 0)
                val reason = parts.getOrElse(2) { "Driver metadata rejected" }
                if (status == "REJECT") {
                    throw IOException(reason)
                }
                mesaDriver = ""
                isGlesWrapper = false
                defaultEnv = emptyMap()
            } else {
                if (sdkInt < 28) {
                    throw IOException("External OpenGL/EGL drivers require Android 9 (API 28) or newer")
                }
                val rawName = meta?.optString("name").orEmpty()
                name = rawName.ifBlank { sourceName.removeSuffix(".zip") }
                libName = meta?.optString("libraryName")?.takeIf { it.isNotBlank() }
                    ?: detectedGlEntry
                    ?: throw IOException("OpenGL/EGL archive has no recognized EGL/OpenGL .so library")
                val minApi = meta?.optInt("minApi", 28) ?: 28
                vendorStr = meta?.optString("vendor").orEmpty()
                driverVersion = meta?.optString("driverVersion")?.ifBlank { meta.optString("version") }.orEmpty()
                mesaDriver = meta?.optString("mesaDriver")?.ifBlank { meta.optString("galliumDriver") }.orEmpty()
                isGlesWrapper = if (meta != null && meta.has("glesWrapper")) {
                    meta.optBoolean("glesWrapper", false)
                } else {
                    looksLikeGlesWrapper(libName, name)
                }
                defaultEnv = parseMetaEnv(meta?.optJSONObject("env"))

                val metaCheck = validateMeta(
                    name,
                    libName,
                    1,
                    minApi,
                    vendorStr.ifBlank { mesaDriver },
                    deviceVendor.code,
                    sdkInt,
                )
                val parts = metaCheck.split('|', limit = 3)
                val status = parts.getOrElse(0) { "REJECT" }
                drvVendor = Vendor.fromCode(parts.getOrElse(1) { "0" }.toIntOrNull() ?: 0)
                val reason = parts.getOrElse(2) { "OpenGL/EGL driver metadata rejected" }
                if (status == "REJECT") {
                    throw IOException(reason)
                }
            }

            val libFile = File(staging, libName)
            if (!libFile.isFile) {
                throw IOException("Driver library '$libName' is missing from archive")
            }
            validateSharedLibrary(libFile, validateElf)
            if (kind == DriverKind.OPENGL) {
                // Validate every companion .so (e.g. libgallium_dri.so) so glibc Linux builds are caught early.
                staging.walkTopDown()
                    .filter { it.isFile && it != libFile && it.name.endsWith(".so") }
                    .forEach { validateSharedLibrary(it, validateElf) }
            }

            val hashId = libFile.sha256().take(16)
            val target = File(paths.drivers, hashId)
            target.deleteRecursively()
            if (!staging.renameTo(target)) {
                throw IOException("Couldn't move driver into place")
            }
            val info = JSONObject().apply {
                put("id", hashId)
                put("kind", kind.id)
                put("name", name)
                put("libraryName", libName)
                put("vendorCode", drvVendor.code)
                put("sourceFile", sourceName)
                put("version", driverVersion)
                if (sourceId.isNotBlank()) put("sourceId", sourceId)
                if (releaseTag.isNotBlank()) put("releaseTag", releaseTag)
                if (assetSha256.isNotBlank()) put("assetSha256", assetSha256)
                if (vendorStr.isNotBlank()) put("metaVendor", vendorStr)
                if (mesaDriver.isNotBlank()) put("mesaDriver", mesaDriver)
                if (isGlesWrapper) put("isGlesWrapper", true)
                if (defaultEnv.isNotEmpty()) {
                    put("defaultEnv", JSONObject(defaultEnv))
                }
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
                kind = kind,
                mesaDriver = mesaDriver,
                isGlesWrapper = isGlesWrapper,
                defaultEnv = defaultEnv,
            )
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw e
        }
    }

    private fun validateSharedLibrary(file: File, validateElf: (String) -> String) {
        val elfCheck = validateElf(file.absolutePath)
        val elfParts = elfCheck.split('|', limit = 2)
        if (elfParts.getOrElse(0) { "REJECT" } == "REJECT") {
            throw IOException(elfParts.getOrElse(1) { "Invalid ARM64 ELF binary (${file.name})" })
        }
    }

    private fun detectOpenGlEntrypoint(staging: File): String? {
        for (cand in KNOWN_GL_ENTRYPOINTS) {
            if (File(staging, cand).isFile) return cand
        }
        return staging.listFiles().orEmpty()
            .firstOrNull { f ->
                f.isFile && f.name.endsWith(".so") && (
                    f.name.startsWith("libEGL", ignoreCase = true) ||
                        f.name.contains("mobileglues", ignoreCase = true) ||
                        f.name.contains("ltw", ignoreCase = true)
                    )
            }?.name
    }

    private fun classifyArchiveKind(meta: JSONObject?, detectedGlEntry: String?): DriverKind? {
        if (meta != null) {
            val explicit = meta.optString("type")
                .ifBlank { meta.optString("kind") }
                .ifBlank { meta.optString("api") }
            if (explicit.isNotBlank()) {
                return DriverKind.fromId(explicit)
            }
            val lib = meta.optString("libraryName")
            if (lib.isNotBlank() && looksLikeOpenGlLibrary(lib)) {
                return DriverKind.OPENGL
            }
            return DriverKind.VULKAN
        }
        return if (detectedGlEntry != null) DriverKind.OPENGL else null
    }

    private fun looksLikeOpenGlLibrary(libName: String): Boolean =
        libName.startsWith("libEGL", ignoreCase = true) ||
            libName.startsWith("libGL", ignoreCase = true) ||
            libName.contains("mobileglues", ignoreCase = true) ||
            libName.contains("ltw", ignoreCase = true) ||
            libName.contains("gl4es", ignoreCase = true)

    private fun looksLikeGlesWrapper(libName: String, name: String): Boolean {
        val hay = "$libName $name"
        return hay.contains("mobileglues", ignoreCase = true) ||
            hay.contains("ltw", ignoreCase = true) ||
            hay.contains("gl4es", ignoreCase = true) ||
            hay.contains("nggl", ignoreCase = true)
    }

    private fun parseMetaEnv(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val out = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next().trim()
            val v = obj.optString(k, "").trim()
            if (ENV_KEY_RE.matches(k) && v.isNotEmpty()) {
                out[k] = v
            }
        }
        return out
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
            kind = DriverKind.fromId(info.optString("kind", DriverKind.VULKAN.id)),
            mesaDriver = info.optString("mesaDriver", ""),
            isGlesWrapper = info.optBoolean("isGlesWrapper", false),
            defaultEnv = parseMetaEnv(info.optJSONObject("defaultEnv")),
        )
    }
}
