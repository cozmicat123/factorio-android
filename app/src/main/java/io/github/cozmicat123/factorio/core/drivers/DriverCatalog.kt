package io.github.cozmicat123.factorio.core.drivers

import io.github.cozmicat123.factorio.core.system.Http
import io.github.cozmicat123.factorio.core.system.objects
import org.json.JSONObject

/**
 * Curated on-demand AdrenoTools Vulkan driver sources (downloaded only when requested).
 */
object DriverCatalog {
    enum class Vendor(val code: Int, val label: String) {
        UNKNOWN(0, "Unknown"),
        ADRENO(1, "Adreno"),
        MALI(2, "Mali"),
        XCLIPSE(3, "Xclipse"),
        POWERVR(4, "PowerVR");

        companion object {
            fun fromCode(code: Int): Vendor = entries.firstOrNull { it.code == code } ?: UNKNOWN
        }
    }

    data class Source(
        val id: String,
        val name: String,
        val vendor: Vendor,
        val repo: String,
        val author: String,
        val assetKeywords: List<String>,
        val excludeKeywords: List<String> = emptyList(),
        val about: String,
    ) {
        val url: String get() = "https://github.com/$repo"
    }

    data class ResolvedRelease(
        val source: Source,
        val tag: String,
        val assetName: String,
        val downloadUrl: String,
        val sizeBytes: Long,
        val expectedSha256: String?,
    )

    val SOURCES: List<Source> = listOf(
        Source(
            id = "banners-turnip-aio",
            name = "Turnip (Banners-AIO)",
            vendor = Vendor.ADRENO,
            repo = "The412Banner/Banners-Turnip",
            author = "The412Banner",
            assetKeywords = listOf("Banners-AIO", ".zip"),
            excludeKeywords = listOf("Linux", "Wayland", "glibc"),
            about = "Mesa Turnip AdrenoTools Vulkan driver for Adreno 6xx, 7xx, and 8xx GPUs.",
        ),
        Source(
            id = "banners-turnip-std",
            name = "Turnip (Banners Standard)",
            vendor = Vendor.ADRENO,
            repo = "The412Banner/Banners-Turnip",
            author = "The412Banner",
            assetKeywords = listOf("Turnip-", ".zip"),
            excludeKeywords = listOf("AIO", "OneUI", "Linux", "Wayland", "glibc", "8xx", "710", "720", "Test"),
            about = "Standard Mesa Turnip AdrenoTools Vulkan driver for Adreno 6xx and 7xx GPUs.",
        ),
        Source(
            id = "stevenmxz-turnip",
            name = "Turnip (StevenMXZ)",
            vendor = Vendor.ADRENO,
            repo = "StevenMXZ/Adreno-Tools-Drivers",
            author = "StevenMXZ",
            assetKeywords = listOf("Turnip", ".zip"),
            excludeKeywords = listOf("Linux", "Wayland", "glibc"),
            about = "Mesa Turnip AdrenoTools Vulkan driver build by StevenMXZ.",
        ),
        Source(
            id = "mali-panvk",
            name = "PanVK",
            vendor = Vendor.MALI,
            repo = "JimVulkan/mali-panvk",
            author = "JimVulkan",
            assetKeywords = listOf("mali-panvk", ".zip"),
            excludeKeywords = listOf("Linux", "Wayland", "glibc"),
            about = "Mesa PanVK Vulkan driver with BC texture emulation for Mali Bifrost, Valhall, and CSF GPUs.",
        ),
        Source(
            id = "radv-xclipse",
            name = "RADV (Xclipse)",
            vendor = Vendor.XCLIPSE,
            repo = "JimVulkan/radv-xclipse",
            author = "JimVulkan",
            assetKeywords = listOf("radv-xclipse", ".zip"),
            excludeKeywords = listOf("Linux", "Wayland", "glibc"),
            about = "Mesa RADV Vulkan driver for Samsung Xclipse GPUs.",
        ),
    )

    fun sourcesFor(vendor: Vendor): List<Source> =
        if (vendor == Vendor.UNKNOWN) SOURCES else SOURCES.filter { it.vendor == vendor }

    fun resolveLatest(source: Source): ResolvedRelease {
        val raw = Http.get("https://api.github.com/repos/${source.repo}/releases/latest", timeoutMs = 15_000)
        return parseLatestRelease(source, raw.decodeToString())
    }

    internal fun parseLatestRelease(source: Source, jsonText: String): ResolvedRelease {
        val root = JSONObject(jsonText)
        val tag = root.optString("tag_name", "latest")
        val assets = root.optJSONArray("assets")?.objects().orEmpty()
        val chosen = assets.firstOrNull { asset ->
            val name = asset.optString("name")
            source.assetKeywords.all { kw -> name.contains(kw, ignoreCase = true) } &&
                source.excludeKeywords.none { ex -> name.contains(ex, ignoreCase = true) }
        } ?: throw IllegalStateException("No matching Android AdrenoTools .zip in ${source.repo} ($tag)")

        val digest = chosen.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")
        return ResolvedRelease(
            source = source,
            tag = tag,
            assetName = chosen.getString("name"),
            downloadUrl = chosen.getString("browser_download_url"),
            sizeBytes = chosen.optLong("size", 0L),
            expectedSha256 = digest,
        )
    }
}
