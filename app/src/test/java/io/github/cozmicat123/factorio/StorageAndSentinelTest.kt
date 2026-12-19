package io.github.cozmicat123.factorio

import io.github.cozmicat123.factorio.core.game.FactorioConfig
import io.github.cozmicat123.factorio.core.game.FactorioConfig.Compression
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
        val ok = entryTarget(root, "factorio/bin/arm64/factorio", strip = 1)
        assertEquals(File(root, "bin/arm64/factorio").canonicalPath, ok!!.canonicalPath)

        assertThrows(IOException::class.java) {
            entryTarget(root, "factorio/../../etc/passwd", strip = 1)
        }
        assertThrows(IOException::class.java) {
            linkTarget(root, File(root, "bin/link"), "../../../outside", "factorio/bin/link")
        }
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
        val paths = Paths(temp.newFolder("files"), temp.newFolder("cache"), temp.newFolder("libs"))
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
        assertTrue("graphics-quality=normal" in out)
        assertTrue("optimize-for-low-vram=true" in out)
        assertTrue("max-texture-size=8192" in out)
    }
}
