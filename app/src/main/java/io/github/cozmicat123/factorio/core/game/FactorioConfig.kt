// Adapted from JulioFerrero/pocket-foundry@7bb35b37 (core/game/FactorioConfig.kt), GPL-3.0.
package io.github.cozmicat123.factorio.core.game

import android.content.SharedPreferences
import androidx.core.content.edit
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.Settings
import io.github.cozmicat123.factorio.core.system.Settings.SpriteQuality
import java.io.File

object FactorioConfig {
    /** Without its version header Factorio calls the file invalid and offers a reset. */
    private const val VERSION_HEADER = "; version=13\n"
    private val EFFECTS = listOf(
        "show-smoke", "show-clouds", "show-fog", "show-space-dust", "show-decoratives",
        "show-particles", "show-item-shadows", "show-inserter-shadows", "additional-terrain-effects",
        "high-quality-terrain", "elevated-rail-shadows",
    )

    private const val LIGHT_APPLIED = "lightApplied"
    private const val LOW_VRAM_APPLIED = "lowVramApplied"
    private const val UNCOMPRESSED_APPLIED = "uncompressedApplied"
    private const val LIGHT_LOADING_APPLIED = "lightLoadingApplied"
    private const val NO_GPU_MEMORY_APPLIED = "noGpuMemoryApplied"
    private const val ATLAS_CACHE_MAKER = "atlasCacheMaker"

    enum class Compression { GPU, CPU, ASTC, NONE }

    fun write(
        prefs: SharedPreferences,
        settings: Settings,
        paths: Paths,
        cacheMakerId: String,
        useGlesRoute: Boolean,
        hasNativeBc: Boolean,
        useAstcLayer: Boolean,
        useLowLayer: Boolean = settings.spriteQuality == SpriteQuality.LOW && hasNativeBc && !useAstcLayer,
        useGpuCompression: Boolean = false,
        renderHeight: Int = 1080,
        ramGb: Int = 8,
        lowRam: Boolean = false,
    ): Compression {
        val low = useLowLayer
        val baseCompression = when {
            useAstcLayer -> Compression.ASTC
            useGpuCompression && hasNativeBc -> Compression.GPU
            hasNativeBc -> Compression.CPU
            else -> Compression.NONE
        }
        val compression = compression(baseCompression, low)
        val astc = compression == Compression.ASTC
        val atlasCache = settings.fastStart
        keepAtlasCache(
            prefs,
            paths,
            cacheMaker(cacheMakerId, low, astc, settings.lightLoading),
            atlasCache && !blocksGone(paths.atlasCacheNames, paths.astcCache),
        )
        val light = settings.lightGraphics
        val uncompressed = compression == Compression.NONE || compression == Compression.ASTC
        val preferLowCompression = lowRam || ramGb <= 4
        val applyLowVramDefault = (lowRam || ramGb <= 8) && !prefs.getBoolean(LOW_VRAM_APPLIED, false)
        val old = if (paths.config.exists()) paths.config.readText() else ""
        val config = update(
            ini = old,
            readData = paths.gameReadData.path,
            writeData = paths.gameData.path,
            spriteQuality = settings.spriteQuality,
            compression = compression,
            textures = textures(
                uncompressed = uncompressed,
                uncompressedApplied = prefs.getBoolean(UNCOMPRESSED_APPLIED, false),
                preferLowCompression = preferLowCompression,
            ),
            effects = effects(light, prefs.getBoolean(LIGHT_APPLIED, false)),
            atlasCache = atlasCache,
            noGpuMemory = useGlesRoute,
            noGpuMemoryApplied = prefs.getBoolean(NO_GPU_MEMORY_APPLIED, false),
            lowVram = applyLowVramDefault,
            lightLoading = settings.lightLoading,
            lightLoadingApplied = prefs.getBoolean(LIGHT_LOADING_APPLIED, false),
            renderHeight = renderHeight,
        )
        paths.config.parentFile?.mkdirs()
        paths.config.writeText(config)
        prefs.edit(commit = true) {
            putBoolean(LIGHT_APPLIED, light)
            putBoolean(UNCOMPRESSED_APPLIED, uncompressed)
            if (applyLowVramDefault) putBoolean(LOW_VRAM_APPLIED, true)
            putBoolean(LIGHT_LOADING_APPLIED, settings.lightLoading)
            putBoolean(NO_GPU_MEMORY_APPLIED, useGlesRoute)
        }
        return compression
    }

    private fun keepAtlasCache(prefs: SharedPreferences, paths: Paths, maker: String, kept: Boolean) {
        if (!kept || prefs.getString(ATLAS_CACHE_MAKER, null) != maker) {
            paths.gameData.listFiles { file -> file.name.startsWith(paths.atlasCache.name) }?.forEach { it.delete() }
        }
        prefs.edit(commit = true) { putString(ATLAS_CACHE_MAKER, maker.takeIf { kept }) }
    }

    internal fun cacheMaker(maker: String, low: Boolean, astc: Boolean = false, lightLoading: Boolean = false) =
        maker + (if (low) " · low sprites" else "") + (if (astc) " · ASTC" else "") +
            (if (lightLoading) " · light loading" else "")

    internal fun blocksGone(names: File, blocks: File) =
        names.exists() && names.readLines().any { it.isNotBlank() && !File(blocks, it).exists() }

    internal fun compression(compression: Compression, low: Boolean) =
        if (low && (compression == Compression.GPU || compression == Compression.ASTC)) Compression.CPU else compression

    internal fun textures(
        uncompressed: Boolean,
        uncompressedApplied: Boolean,
        preferLowCompression: Boolean = false,
    ): String? = when {
        uncompressed -> "none"
        uncompressedApplied -> if (preferLowCompression) "low-quality" else "high-quality"
        else -> null
    }

    internal fun effects(light: Boolean, lightApplied: Boolean): Boolean? = if (light || lightApplied) !light else null

    internal fun update(
        ini: String,
        readData: String,
        writeData: String,
        spriteQuality: SpriteQuality,
        compression: Compression,
        textures: String?,
        effects: Boolean?,
        atlasCache: Boolean,
        noGpuMemory: Boolean = false,
        noGpuMemoryApplied: Boolean = false,
        lowVram: Boolean = false,
        lightLoading: Boolean = false,
        lightLoadingApplied: Boolean = false,
        renderHeight: Int = 1080,
    ): String {
        var config = if (ini.startsWith("; version=")) ini else VERSION_HEADER
        config = setIni(config, "path", "read-data", readData)
        config = setIni(config, "path", "write-data", writeData)
        if (!Regex("(?m)^ui-scale-mode=").containsMatchIn(config)) {
            val defaultScale = if (renderHeight <= 720) "1.0" else "1.25"
            config = setIni(config, "interface", "ui-scale-mode", "manual-display-points")
            config = setIni(config, "interface", "custom-proportional-ui-scale", defaultScale)
        }
        // Android runtime safety guards (prevent in-game desktop settings from breaking restart/runtime):
        // - linux-preferred-video-driver: x11/wayland override desktop SDL video backend selection.
        // - minimize-on-focus-loss: causes MojoSDL minimizeWindow() -> HOME intent on notification shade/volume bar.
        // - ogl-accelerated-renderer / ogl-double-buffered / debug-api: break mobile EGL config selection or stability.
        // - preferred-audio-driver: desktop values (pulseaudio/pipewire/alsa/wasapi/coreaudio) fail on Android AAudio.
        // - non-blocking-saving (singleplayer + MP lobby): fork() in multi-threaded ART+Vulkan+mimalloc deadlocks/OOMs.
        // - enable-crash-log-uploading: disabled per zero-telemetry policy & unsupported Android shim dumps.
        config = setIni(config, "graphics", "linux-preferred-video-driver", "auto")
        config = setIni(config, "graphics", "minimize-on-focus-loss", "false")
        config = setIni(config, "graphics", "ogl-accelerated-renderer", "auto")
        config = setIni(config, "graphics", "ogl-double-buffered", "true")
        config = setIni(config, "graphics", "debug-api", "false")
        config = setIni(config, "sound", "preferred-audio-driver", "default")
        config = setIni(config, "other", "non-blocking-saving", "false")
        config = setIni(config, "other", "enable-crash-log-uploading", "false")
        config = setIni(config, "multiplayer-lobby", "non-blocking-saving", "false")

        config = setIni(config, "graphics", "graphics-quality", spriteQuality.gameQuality)
        for (key in listOf("gpu-accelerated-compression", "gpu-accelerated-mipmap-compression")) {
            config = setIni(config, "graphics", key, (compression == Compression.GPU).toString())
        }
        if (textures != null) config = setIni(config, "graphics", "texture-compression-level", textures)
        if (effects != null) for (key in EFFECTS) config = setIni(config, "graphics", key, effects.toString())
        config = setIni(config, "graphics", "cache-sprite-atlas", atlasCache.toString())
        config = setIni(config, "graphics", "compress-sprite-atlas-cache", "true")
        if (lowVram) config = setIni(config, "graphics", "optimize-for-low-vram", "true")
        if (noGpuMemory) {
            config = setIni(config, "graphics", "max-texture-size", "8192")
            config = setIni(config, "graphics", "texture-streaming", "false")
        } else if (noGpuMemoryApplied) {
            config = setIni(config, "graphics", "max-texture-size", "0")
            config = setIni(config, "graphics", "texture-streaming", "true")
        }
        if (lightLoading) {
            config = setIni(config, "graphics", "max-texture-size", "4096")
            config = setIni(config, "graphics", "max-sprite-loading-threads", "1")
        } else if (lightLoadingApplied) {
            if (!noGpuMemory) config = setIni(config, "graphics", "max-texture-size", "0")
            config = setIni(config, "graphics", "max-sprite-loading-threads", "32")
        }
        return config
    }

    internal fun setIni(ini: String, section: String, key: String, value: String): String {
        val line = "$key=$value"
        val existing = Regex("(?m)^${Regex.escape(key)}=.*$")
        val header = Regex("(?m)^\\[${Regex.escape(section)}\\]$")
        val start = header.find(ini) ?: return ini.trimEnd('\n') + "\n\n[$section]\n$line\n"
        val end = Regex("(?m)^\\[").find(ini, start.range.last + 1)?.range?.first ?: ini.length
        val body = ini.substring(start.range.last + 1, end)
        val newBody = if (existing.containsMatchIn(body)) body.replace(existing, Regex.escapeReplacement(line))
                      else "\n$line" + body
        return ini.substring(0, start.range.last + 1) + newBody + ini.substring(end)
    }
}
