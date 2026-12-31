package io.github.cozmicat123.factorio

import io.github.cozmicat123.factorio.core.game.FactorioConfig
import io.github.cozmicat123.factorio.core.game.FactorioConfig.Compression
import io.github.cozmicat123.factorio.core.game.GameImport
import io.github.cozmicat123.factorio.core.runtime.BootSentinel
import io.github.cozmicat123.factorio.core.saves.GameFilesProvider
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.Settings
import io.github.cozmicat123.factorio.core.system.Settings.SpriteQuality
import io.github.cozmicat123.factorio.core.system.entryTarget
import io.github.cozmicat123.factorio.core.system.linkTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

class StorageAndSentinelTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun tarXzSanitizerBlocksTraversalAndSymlinkEscapes() {
        val root = temp.newFolder("extract").canonicalFile
        val ok = entryTarget(root, "./bin/arm64/factorio", strip = 0)
        assertEquals(File(root, "bin/arm64/factorio").canonicalPath, ok!!.canonicalPath)

        val wrapped = entryTarget(root, "factorio/bin/arm64/factorio", strip = 0)
        assertEquals(File(root, "factorio/bin/arm64/factorio").canonicalPath, wrapped!!.canonicalPath)

        assertThrows(IOException::class.java) {
            entryTarget(root, "factorio/../../etc/passwd", strip = 0)
        }
        assertThrows(IOException::class.java) {
            linkTarget(root, File(root, "bin/link"), "../../../outside", "factorio/bin/link")
        }
    }

    @Test
    fun locateGameRootHandlesBothRootLevelAndWrappedArchives() {
        val paths = Paths(temp.newFolder("files1"), temp.newFolder("cache1"), temp.newFolder("libs1"))

        val rootLayout = temp.newFolder("staging-root")
        File(rootLayout, "bin/arm64/factorio").apply { parentFile!!.mkdirs(); writeText("elf") }
        assertEquals(rootLayout, GameImport.locateGameRoot(paths, rootLayout))

        val wrappedLayout = temp.newFolder("staging-wrapped")
        File(wrappedLayout, "factorio/bin/arm64/factorio").apply { parentFile!!.mkdirs(); writeText("elf") }
        assertEquals(File(wrappedLayout, "factorio"), GameImport.locateGameRoot(paths, wrappedLayout))
    }

    @Test
    fun documentsProviderHidesLoginTokenAndBlocksTraversal() {
        val base = temp.newFolder("factorio").canonicalFile
        val token = File(base, "player-data.json").apply { writeText("{}") }
        assertTrue(GameFilesProvider.hidden(base, token))
        assertThrows(FileNotFoundException::class.java) {
            GameFilesProvider.file(base, "/player-data.json")
        }
        assertThrows(FileNotFoundException::class.java) {
            GameFilesProvider.file(base, "/../../escape")
        }
    }

    @Test
    fun bootSentinelTriggersSafeModeOnTwoEarlyCrashes() {
        val paths = Paths(temp.newFolder("files2"), temp.newFolder("cache2"), temp.newFolder("libs2"))
        val settings = Settings(FakePrefs())

        BootSentinel.markBootStarting(paths, "zink-custom")
        assertFalse(BootSentinel.checkAfterGameExit(paths, settings))
        assertEquals(1, settings.consecutiveEarlyCrashes)

        BootSentinel.markBootStarting(paths, "zink-custom")
        assertTrue(BootSentinel.checkAfterGameExit(paths, settings))
        assertEquals(2, settings.consecutiveEarlyCrashes)

        settings.resetGraphicsSafeMode()
        assertEquals(0, settings.consecutiveEarlyCrashes)
        assertEquals(Settings.BackendChoice.LTW_NATIVE, settings.backend)
    }

    @Test
    fun factorioConfigWritesVersionHeaderAndLowVramDefaults() {
        val out = FactorioConfig.update(
            ini = "",
            readData = "/data/game/data",
            writeData = "/data/factorio",
            spriteQuality = SpriteQuality.LOW,
            compression = Compression.CPU,
            textures = "low-quality",
            effects = null,
            atlasCache = true,
            noGpuMemory = true,
            lowVram = true,
        )
        assertTrue(out.startsWith("; version=13"))
        assertTrue("read-data=/data/game/data" in out)
        assertTrue("write-data=/data/factorio" in out)
        assertTrue("graphics-quality=medium" in out)
        assertTrue("optimize-for-low-vram=true" in out)
        assertTrue("max-texture-size=8192" in out)
    }

    @Test
    fun separateGameStatePrefsRestoresLightGraphicsAndPreservesAtlasCacheAcrossMainEdits() {
        val paths = Paths(temp.newFolder("files3"), temp.newFolder("cache3"), temp.newFolder("libs3"))
        paths.ensureRuntimeDirs()
        val mainPrefs = FakePrefs()
        val gameStatePrefs = FakePrefs()
        val settings = Settings(mainPrefs)

        settings.lightGraphics = true
        settings.lightLoading = true
        FactorioConfig.write(gameStatePrefs, settings, paths, "freedreno-kgsl", false, true, false, false)
        assertTrue("show-smoke=false" in paths.config.readText())
        assertTrue("max-texture-size=4096" in paths.config.readText())

        paths.atlasCache.writeText("cached-atlas")
        settings.detailedLogs = true
        settings.lightGraphics = false
        settings.lightLoading = false

        FactorioConfig.write(gameStatePrefs, settings, paths, "freedreno-kgsl", false, true, false, false)
        val restored = paths.config.readText()
        assertTrue("show-smoke=true" in restored)
        assertTrue("max-texture-size=0" in restored)
        assertTrue("max-sprite-loading-threads=32" in restored)

        BootSentinel.markBootStarting(paths, "freedreno-kgsl")
        BootSentinel.markBootSucceeded(paths)
        assertFalse(paths.bootSentinel.exists())
        assertFalse(BootSentinel.checkAfterGameExit(paths, settings))
        assertEquals(0, settings.consecutiveEarlyCrashes)
    }

    @Test
    fun switchingFromLtwToVulkanRestoresTextureStreamingAndMaxTextureSize() {
        val paths = Paths(temp.newFolder("files4"), temp.newFolder("cache4"), temp.newFolder("libs4"))
        paths.ensureRuntimeDirs()
        val settings = Settings(FakePrefs())
        val gamePrefs = FakePrefs()

        FactorioConfig.write(gamePrefs, settings, paths, "ltw-native", useGlesRoute = true, hasNativeBc = false, useAstcLayer = true, useLowLayer = false)
        val ltwIni = paths.config.readText()
        assertTrue("max-texture-size=8192" in ltwIni)
        assertTrue("texture-streaming=false" in ltwIni)

        val comp = FactorioConfig.write(gamePrefs, settings, paths, "freedreno-kgsl", useGlesRoute = false, hasNativeBc = true, useAstcLayer = false, useLowLayer = false, useGpuCompression = true)
        assertEquals(Compression.GPU, comp)
        val vkIni = paths.config.readText()
        assertTrue("max-texture-size=0" in vkIni)
        assertTrue("texture-streaming=true" in vkIni)
        assertTrue("gpu-accelerated-compression=true" in vkIni)
    }

    @Test
    fun factorioConfigGuardsAllAndroidCrashTrapsAndScalesUi() {
        val broken = """
            ; version=13
            [graphics]
            linux-preferred-video-driver=wayland
            minimize-on-focus-loss=true
            ogl-accelerated-renderer=false
            ogl-double-buffered=false
            debug-api=true
            [sound]
            preferred-audio-driver=pipe-wire
            [other]
            non-blocking-saving=true
            enable-crash-log-uploading=true
            [multiplayer-lobby]
            non-blocking-saving=true
        """.trimIndent()
        val lowRes = FactorioConfig.update(
            ini = broken,
            readData = "/data/game/data",
            writeData = "/data/factorio",
            spriteQuality = SpriteQuality.MEDIUM,
            compression = Compression.NONE,
            textures = "none",
            effects = null,
            atlasCache = true,
            renderHeight = 540,
        )
        assertTrue("linux-preferred-video-driver=auto" in lowRes)
        assertTrue("minimize-on-focus-loss=false" in lowRes)
        assertTrue("ogl-accelerated-renderer=auto" in lowRes)
        assertTrue("ogl-double-buffered=true" in lowRes)
        assertTrue("debug-api=false" in lowRes)
        assertTrue("preferred-audio-driver=default" in lowRes)
        assertTrue("enable-crash-log-uploading=false" in lowRes)
        assertEquals(2, Regex("(?m)^non-blocking-saving=false$").findAll(lowRes).count())
        assertFalse("non-blocking-saving=true" in lowRes)
        assertTrue("custom-proportional-ui-scale=1.0" in lowRes)

        val hiRes = FactorioConfig.update(
            ini = "",
            readData = "/data/game/data",
            writeData = "/data/factorio",
            spriteQuality = SpriteQuality.HIGH,
            compression = Compression.CPU,
            textures = null,
            effects = null,
            atlasCache = true,
            renderHeight = 1080,
        )
        assertTrue("custom-proportional-ui-scale=1.25" in hiRes)
    }

    @Test
    fun factorioConfigPreservesNativeDefaultsOnHighRamAndScopesLowVramTo8GbOrLess() {
        val hiPaths = Paths(temp.newFolder("files5"), temp.newFolder("cache5"), temp.newFolder("libs5"))
        hiPaths.ensureRuntimeDirs()
        val hiSettings = Settings(FakePrefs())
        val hiGamePrefs = FakePrefs()
        assertFalse(hiSettings.bigCoreAffinity)

        // Fresh 16 GB native-BC phone: no forced low-vram, no forced low-quality DXT downgrade
        FactorioConfig.write(
            prefs = hiGamePrefs,
            settings = hiSettings,
            paths = hiPaths,
            cacheMakerId = "freedreno-kgsl",
            useGlesRoute = false,
            hasNativeBc = true,
            useAstcLayer = false,
            useLowLayer = false,
            ramGb = 16,
            lowRam = false,
        )
        val hiIni = hiPaths.config.readText()
        assertFalse("optimize-for-low-vram=" in hiIni)
        assertFalse("texture-compression-level=" in hiIni)

        // Switching to uncompressed ASTC then back to native-BC restores high-quality on 16 GB
        FactorioConfig.write(hiGamePrefs, hiSettings, hiPaths, "ltw-native", true, false, true, false, ramGb = 16)
        assertTrue("texture-compression-level=none" in hiPaths.config.readText())
        FactorioConfig.write(hiGamePrefs, hiSettings, hiPaths, "freedreno-kgsl", false, true, false, false, ramGb = 16)
        assertTrue("texture-compression-level=high-quality" in hiPaths.config.readText())

        // <= 8 GB device gets one-time optimize-for-low-vram=true, and <= 4 GB restores low-quality after uncompressed
        val loPaths = Paths(temp.newFolder("files6"), temp.newFolder("cache6"), temp.newFolder("libs6"))
        loPaths.ensureRuntimeDirs()
        val loSettings = Settings(FakePrefs())
        val loGamePrefs = FakePrefs()
        FactorioConfig.write(loGamePrefs, loSettings, loPaths, "ltw-native", true, false, true, false, ramGb = 4)
        assertTrue("optimize-for-low-vram=true" in loPaths.config.readText())
        // User manually disables optimize-for-low-vram in-game: launcher does not clobber it on next launch
        loPaths.config.writeText(loPaths.config.readText().replace("optimize-for-low-vram=true", "optimize-for-low-vram=false"))
        FactorioConfig.write(loGamePrefs, loSettings, loPaths, "zink-custom", false, true, false, false, ramGb = 4)
        val loRestored = loPaths.config.readText()
        assertTrue("optimize-for-low-vram=false" in loRestored)
        assertTrue("texture-compression-level=low-quality" in loRestored)
    }
}
