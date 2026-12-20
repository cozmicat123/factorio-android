package io.github.cozmicat123.factorio

import io.github.cozmicat123.factorio.core.drivers.DriverCatalog
import io.github.cozmicat123.factorio.core.drivers.DriverCatalog.Vendor
import io.github.cozmicat123.factorio.core.drivers.DriverStore
import io.github.cozmicat123.factorio.core.runtime.BackendPlanner
import io.github.cozmicat123.factorio.core.runtime.BackendPlanner.DeviceProfile
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.Settings
import io.github.cozmicat123.factorio.core.system.Settings.BackendChoice
import io.github.cozmicat123.factorio.core.system.Settings.SpriteQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BackendPlannerTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun paths(): Paths = Paths(temp.newFolder("files"), temp.newFolder("cache"), temp.newFolder("libs"))

    @Test
    fun adreno750DefaultSelectsFreedrenoKgslAndSetsDetailedLogs() {
        val profile = DeviceProfile(
            vendor = Vendor.ADRENO,
            renderer = "Adreno (TM) 750",
            hasKgsl = true,
            hasVulkan11 = true,
            hasSystemAngle = true,
            stockGlesIsAngle = false,
            stockGlesHasBc = true,
            systemZinkSupported = false,
            systemZinkReason = "Missing VK_KHR_maintenance5",
            sdkInt = 37,
        )
        val settings = Settings(FakePrefs())
        settings.backend = BackendPlanner.defaultBackendFor(profile)
        settings.detailedLogs = true
        val plan = BackendPlanner.plan(profile, settings, paths(), null)

        assertEquals(BackendChoice.FREEDRENO_KGSL, plan.resolvedBackend)
        assertEquals("kgsl", plan.env["MESA_LOADER_DRIVER_OVERRIDE"])
        assertEquals("0", plan.env["SDL_ANDROID_LOW_LATENCY_AUDIO"])
        assertEquals("1", plan.env["FACTORIO_LOADER_LOG"])
        assertEquals("1", plan.env["POCKETFOUNDRY_DETAILED_LOGS"])
        assertFalse(plan.useGlLayer)
    }

    @Test
    fun maliUsesPatchedLtwAndAstcCacheOrPanvkCustomDriver() {
        val profile = DeviceProfile(
            vendor = Vendor.MALI,
            renderer = "Mali-G615 MC6",
            hasKgsl = false,
            hasVulkan11 = true,
            hasSystemAngle = true,
            stockGlesIsAngle = false,
            stockGlesHasBc = false,
            systemZinkSupported = false,
            systemZinkReason = "Missing VK_KHR_maintenance5",
            sdkInt = 36,
        )
        val p = paths()
        val settings = Settings(FakePrefs())
        settings.backend = BackendPlanner.defaultBackendFor(profile)
        val planNoDriver = BackendPlanner.plan(profile, settings, p, null)
        assertEquals(BackendChoice.LTW_NATIVE, planNoDriver.resolvedBackend)
        assertTrue(planNoDriver.useGlLayer)
        assertTrue(planNoDriver.useAstcCache)
        assertTrue(planNoDriver.env.containsKey("FA_GL_LAYER_ASTC"))

        val panvk = DriverStore.InstalledDriver("abc", "PanVK", "libvulkan_panfrost.so", Vendor.MALI, File(p.drivers, "abc"), "panvk.zip", "1.7")
        settings.backend = BackendChoice.ZINK_CUSTOM
        settings.customDriverId = panvk.id
        settings.setDriverOptions("custom:${panvk.id}", "PANVK_KBASE_TILER_IR=0")
        val planWithPanvk = BackendPlanner.plan(profile, settings, p, panvk)
        assertEquals(BackendChoice.ZINK_CUSTOM, planWithPanvk.resolvedBackend)
        assertTrue(planWithPanvk.hasNativeBc)
        assertFalse(planWithPanvk.useAstcCache)
        assertEquals("0", planWithPanvk.env["PANVK_KBASE_TILER_IR"])
    }

    @Test
    fun xclipseHidesRedundantAngleToggle() {
        val profile = DeviceProfile(
            vendor = Vendor.XCLIPSE,
            renderer = "ANGLE ((Samsung Xclipse 920) on Vulkan 1.3.279)",
            hasKgsl = false,
            hasVulkan11 = true,
            hasSystemAngle = true,
            stockGlesIsAngle = true,
            stockGlesHasBc = false,
            systemZinkSupported = false,
            systemZinkReason = "Missing VK_KHR_maintenance5",
            sdkInt = 36,
        )
        val avail = BackendPlanner.availableBackends(profile, hasCustomDriver = false)
        assertFalse(avail.first { it.choice == BackendChoice.LTW_ANGLE }.available)
        assertFalse(avail.first { it.choice == BackendChoice.FREEDRENO_KGSL }.available)
        assertFalse(avail.first { it.choice == BackendChoice.ZINK_SYSTEM }.available)
    }

    @Test
    fun autoPresetsPickLowForSmallPhonesAndHighForLargePhones() {
        val lowSettings = Settings(FakePrefs())
        lowSettings.applyAutoPresets(ramGb = 4, lowRam = false, hasNativeBc = false, defaultBackend = BackendChoice.LTW_NATIVE, onlyUnset = true)
        assertEquals(SpriteQuality.LOW, lowSettings.spriteQuality)
        assertTrue(lowSettings.lightLoading)
        assertTrue(lowSettings.astcCache)
        assertEquals(65, lowSettings.resolutionScale)

        val hiSettings = Settings(FakePrefs())
        hiSettings.applyAutoPresets(ramGb = 16, lowRam = false, hasNativeBc = true, defaultBackend = BackendChoice.FREEDRENO_KGSL, onlyUnset = true)
        assertEquals(SpriteQuality.HIGH, hiSettings.spriteQuality)
        assertFalse(hiSettings.lightLoading)
        assertFalse(hiSettings.astcCache)
        assertEquals(BackendChoice.FREEDRENO_KGSL, hiSettings.backend)
    }

    @Test
    fun catalogParserExcludesWaylandLinuxGlibcAndTestAssets() {
        val bannersJson = """
            {
              "tag_name": "v27.0.0-20261219-r6",
              "assets": [
                {"name": "Turnip-v27.0.0-20261219-r6-710-720-Test-Wayland.zip", "browser_download_url": "https://example/test-wl.zip", "size": 100},
                {"name": "Turnip-v27.0.0-20261219-r6-Banners-AIO-Linux.zip", "browser_download_url": "https://example/aio-linux.zip", "size": 100},
                {"name": "Turnip-v27.0.0-20261219-r6-Banners-AIO-Wayland.zip", "browser_download_url": "https://example/aio-wl.zip", "size": 100},
                {"name": "Turnip-v27.0.0-20261219-r6-Banners-AIO.zip", "browser_download_url": "https://example/aio.zip", "size": 200, "digest": "sha256:abcd1234"},
                {"name": "Turnip-v27.0.0-20261219-r6-Wayland.zip", "browser_download_url": "https://example/std-wl.zip", "size": 100},
                {"name": "Turnip-v27.0.0-20261219-r6.zip", "browser_download_url": "https://example/std.zip", "size": 200, "digest": "sha256:ef567890"}
              ]
            }
        """.trimIndent()
        val aio = DriverCatalog.parseLatestRelease(DriverCatalog.SOURCES.first { it.id == "banners-turnip-aio" }, bannersJson)
        assertEquals("Turnip-v27.0.0-20261219-r6-Banners-AIO.zip", aio.assetName)
        assertEquals("abcd1234", aio.expectedSha256)

        val std = DriverCatalog.parseLatestRelease(DriverCatalog.SOURCES.first { it.id == "banners-turnip-std" }, bannersJson)
        assertEquals("Turnip-v27.0.0-20261219-r6.zip", std.assetName)

        val panvkJson = """
            {
              "tag_name": "v1.7.0",
              "assets": [
                {"name": "mali-panvk-glibc-27.0.0-devel-r11.zip", "browser_download_url": "https://example/g.zip", "size": 100},
                {"name": "mali-panvk-wayland-27.0.0-devel-r11.zip", "browser_download_url": "https://example/w.zip", "size": 100},
                {"name": "mali-panvk-27.0.0-devel-r11.zip", "browser_download_url": "https://example/a.zip", "size": 200}
              ]
            }
        """.trimIndent()
        val panvk = DriverCatalog.parseLatestRelease(DriverCatalog.SOURCES.first { it.id == "mali-panvk" }, panvkJson)
        assertEquals("mali-panvk-27.0.0-devel-r11.zip", panvk.assetName)

        val radvJson = """
            {
              "tag_name": "v1.9.5",
              "assets": [
                {"name": "radv-xclipse-glibc-27.0.0-devel-1fb017b.zip", "browser_download_url": "https://example/g.zip", "size": 100},
                {"name": "radv-xclipse-wayland-27.0.0-devel-1fb017b.zip", "browser_download_url": "https://example/w.zip", "size": 100},
                {"name": "radv-xclipse-27.0.0-devel-1fb017b.zip", "browser_download_url": "https://example/a.zip", "size": 200}
              ]
            }
        """.trimIndent()
        val radv = DriverCatalog.parseLatestRelease(DriverCatalog.SOURCES.first { it.id == "radv-xclipse" }, radvJson)
        assertEquals("radv-xclipse-27.0.0-devel-1fb017b.zip", radv.assetName)
    }
}
