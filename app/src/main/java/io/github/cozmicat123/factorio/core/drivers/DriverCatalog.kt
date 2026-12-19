package io.github.cozmicat123.factorio.core.drivers

import io.github.cozmicat123.factorio.core.system.Http
import io.github.cozmicat123.factorio.core.system.objects
import org.json.JSONObject

/**
 * Curated on-demand AdrenoTools Vulkan driver sources (never bundled in APK;
 * zero automatic background network calls — fetched only when user taps Download).
 * Selections are empirically backed by turnip-audit-a750 and Phase 2 4-GPU verification.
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
        val assetKeywords: List<String>,
        val excludeKeywords: List<String> = emptyList(),
        val about: String,
    )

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
            assetKeywords = listOf("Banners-AIO", ".zip"),
            excludeKeywords = listOf("Linux"),
            about = "Fastest verified Turnip on Adreno 750 (+2.28x pipeline bind vs Mojo Mesa 26.3.1); chip-ID gated across Adreno 6xx/7xx/8xx.",
        ),
        Source(
            id = "banners-turnip-std",
            name = "Turnip (Banners Standard)",
            vendor = Vendor.ADRENO,
            repo = "The412Banner/Banners-Turnip",
            assetKeywords = listOf("Turnip-", ".zip"),
            excludeKeywords = listOf("AIO", "OneUI", "Linux", "8xx"),
            about = "Clean upstream WSI fallback Turnip build for Adreno 6xx/7xx.",
        ),
        Source(
            id = "stevenmxz-turnip",
            name = "Turnip (StevenMXZ)",
            vendor = Vendor.ADRENO,
            repo = "StevenMXZ/Adreno-Tools-Drivers",
            assetKeywords = listOf("Turnip", ".zip"),
            excludeKeywords = listOf("Linux"),
            about = "Alternative AdrenoTools Turnip builds including Adreno 7xx gen1 (A710/A725) fixes.",
        ),
        Source(
            id = "mali-panvk",
            name = "PanVK (JimVulkan)",
            vendor = Vendor.MALI,
            repo = "JimVulkan/mali-panvk",
            assetKeywords = listOf(".zip"),
            about = "Open-source Mesa PanVK Vulkan 1.4 driver with full BCn emulation for Mali Bifrost, Valhall & CSF GPUs.",
        ),
        Source(
            id = "radv-xclipse",
            name = "RADV (JimVulkan Xclipse)",
            vendor = Vendor.XCLIPSE,
            repo = "JimVulkan/radv-xclipse",
            assetKeywords = listOf(".zip"),
            about = "Open-source Mesa RADV Vulkan 1.4 driver with native BC textures for Samsung Xclipse GPUs.",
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
        } ?: assets.firstOrNull { it.optString("name").endsWith(".zip", ignoreCase = true) }
            ?: throw IllegalStateException("No matching .zip release asset in ${source.repo} ($tag)")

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
