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
    fun adreno750AutoSelectsFreedrenoKgslWithoutCustomDriver() {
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
        val plan = BackendPlanner.plan(profile, settings, paths(), null)

        assertEquals(BackendChoice.FREEDRENO_KGSL, plan.resolvedBackend)
        assertEquals("kgsl", plan.env["MESA_LOADER_DRIVER_OVERRIDE"])
        assertEquals("0", plan.env["SDL_ANDROID_LOW_LATENCY_AUDIO"])
        assertFalse(plan.useGlLayer)
    }

    @Test
    fun maliDefaultUsesPatchedLtwAndAstcCacheWithoutBlockingPanvk() {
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
        val planNoDriver = BackendPlanner.plan(profile, settings, p, null)
        assertEquals(BackendChoice.LTW_NATIVE, planNoDriver.resolvedBackend)
        assertTrue(planNoDriver.useGlLayer)
        assertTrue(planNoDriver.useAstcCache)
        assertTrue(planNoDriver.env.containsKey("FA_GL_LAYER_ASTC"))

        val panvk = DriverStore.InstalledDriver("abc", "PanVK", "libvulkan_panfrost.so", Vendor.MALI, File(p.drivers, "abc"), "panvk.zip", "1.7")
        val planWithPanvk = BackendPlanner.plan(profile, settings, p, panvk)
        assertEquals(BackendChoice.ZINK_CUSTOM, planWithPanvk.resolvedBackend)
        assertTrue(planWithPanvk.hasNativeBc)
        assertFalse(planWithPanvk.useAstcCache)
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
        lowSettings.applyAutoPresets(ramGb = 4, lowRam = false, hasNativeBc = false, onlyUnset = true)
        assertEquals(SpriteQuality.LOW, lowSettings.spriteQuality)
        assertTrue(lowSettings.lightLoading)
        assertTrue(lowSettings.astcCache)

        val hiSettings = Settings(FakePrefs())
        hiSettings.applyAutoPresets(ramGb = 16, lowRam = false, hasNativeBc = true, onlyUnset = true)
        assertEquals(SpriteQuality.HIGH, hiSettings.spriteQuality)
        assertFalse(hiSettings.lightLoading)
        assertFalse(hiSettings.astcCache)
    }

    @Test
    fun catalogParserSelectsCorrectTurnipAsset() {
        val sampleJson = """
            {
              "tag_name": "v27.0.0-20261215-r2",
              "assets": [
                {"name": "Turnip-v27.0.0-20261215-r2-Banners-AIO-Linux.zip", "browser_download_url": "https://example/linux.zip", "size": 100},
                {"name": "Turnip-v27.0.0-20261215-r2-Banners-AIO.zip", "browser_download_url": "https://example/android.zip", "size": 200, "digest": "sha256:abcd1234"}
              ]
            }
        """.trimIndent()
        val src = DriverCatalog.SOURCES.first { it.id == "banners-turnip-aio" }
        val rel = DriverCatalog.parseLatestRelease(src, sampleJson)
        assertEquals("Turnip-v27.0.0-20261215-r2-Banners-AIO.zip", rel.assetName)
        assertEquals("abcd1234", rel.expectedSha256)
    }
}
