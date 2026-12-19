// Adapted from JulioFerrero/pocket-foundry@7bb35b37 (core/system/Paths.kt), GPL-3.0.
// Stripped X11/glibc/libhybris paths for Option A Android-native Bionic runtime.
package io.github.cozmicat123.factorio.core.system

import android.content.Context
import java.io.File

class Paths(val files: File, val cache: File, val nativeLibs: File) {
    constructor(context: Context) : this(
        context.filesDir,
        context.cacheDir,
        File(context.applicationInfo.nativeLibraryDir),
    )

    val home = File(files, "home")
    val tmp = File(files, "tmp")

    // Imported Linux arm64 Factorio tree (raw ext4/F2FS inside getFilesDir(), zero FUSE penalty).
    val game = File(files, "game")
    val gameBinary = File(game, "bin/arm64/factorio")
    val gameReadData = File(game, "data")
    val gameInfo = File(gameReadData, "base/info.json")
    val baseGraphics = File(gameReadData, "base/graphics")
    val coreGraphics = File(gameReadData, "core/graphics")
    val gameStaging = File(files, "game.importing")
    val gameReplaced = File(files, "game.replaced")

    // User data exposed via DocumentsProvider (saves, mods, config, blueprints, factorio-current.log).
    val gameData = File(files, "factorio")
    val config = File(gameData, "config/config.ini")
    val atlasCache = File(gameData, "atlas-cache.dat")
    val atlasCacheNames = File(gameData, "atlas-cache.dat.astc")
    val saves = File(gameData, "saves")
    val mods = File(gameData, "mods")
    val factorioLog = File(gameData, "factorio-current.log")

    // Imported / downloaded AdrenoTools Vulkan driver packages + Vulkan layer manifests.
    val drivers = File(files, "drivers")
    val driverStaging = File(files, "driver.importing")
    val vkLayers = File(files, "vk-layers")
    val qglConfig = File(files, "qgl_config.txt")

    // Separate launcher lifecycle log + 2-crash boot sentinel (zero live stdout piping).
    val logs = File(files, "logs")
    val launcherLog = File(logs, "launcher.log")
    val driverCheckLog = File(logs, "drivercheck.log")
    val bootSentinel = File(files, "boot.sentinel")

    // Caches inside Android cacheDir (auto-rebuilt if OS clears cache).
    val astcCache = File(cache, "astc")
    val shaderCache = File(cache, "shaders")

    // Bundled native libraries & probe tools inside nativeLibraryDir (useLegacyPackaging=true).
    val libBionicExtras = File(nativeLibs, "libbionicextras.so")
    val libSdl3 = File(nativeLibs, "libSDL3.so")
    val libSdl3Bridge = File(nativeLibs, "libSDL3_bridge.so")
    val libGlLayer = File(nativeLibs, "libfactorio_gl_layer.so")
    val libEglMesa = File(nativeLibs, "libEGL_mesa.so")
    val libLtw = File(nativeLibs, "libltw.so")
    val libTimelineLayer = File(nativeLibs, "libVkLayer_khronos_timeline_semaphore.so")
    val binDriverCheck = File(nativeLibs, "libfa_drivercheck.so")
    val binSpeedTest = File(nativeLibs, "libfa_speedtest.so")

    fun ensureRuntimeDirs() {
        home.mkdirs()
        tmp.mkdirs()
        gameData.mkdirs()
        saves.mkdirs()
        mods.mkdirs()
        drivers.mkdirs()
        vkLayers.mkdirs()
        logs.mkdirs()
        astcCache.mkdirs()
        shaderCache.mkdirs()
    }
}
