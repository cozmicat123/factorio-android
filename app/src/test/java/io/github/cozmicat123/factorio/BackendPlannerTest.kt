package io.github.cozmicat123.factorio

import io.github.cozmicat123.factorio.core.drivers.DriverCatalog
import io.github.cozmicat123.factorio.core.drivers.DriverCatalog.Vendor
import io.github.cozmicat123.factorio.core.drivers.DriverProbe
import io.github.cozmicat123.factorio.core.drivers.DriverStore
import io.github.cozmicat123.factorio.core.game.FactorioConfig
import io.github.cozmicat123.factorio.core.game.FactorioConfig.Compression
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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
        assertEquals("2048", plan.env["SDL_AUDIO_DEVICE_SAMPLE_FRAMES"])
        assertEquals("1", plan.env["FACTORIO_LOADER_LOG"])
        assertEquals("1", plan.env["MESA_DEBUG"])
        assertEquals("debug", plan.env["EGL_LOG_LEVEL"])
        assertFalse(plan.useGlLayer)
    }

    @Test
    fun maliUsesPatchedLtwAndAstcCacheOrPanvkCustomDriver() {
        val profile = DeviceProfile(
            vendor = Vendor.MALI,
            renderer = "Mali-G615 MC6",
            hasKgsl = false,
            hasVulkan11 = true,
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
    fun xclipseGatesAdrenoAndSystemVulkanAndMigratesLegacyAnglePref() {
        val profile = DeviceProfile(
            vendor = Vendor.XCLIPSE,
            renderer = "ANGLE ((Samsung Xclipse 920) on Vulkan 1.3.279)",
            hasKgsl = false,
            hasVulkan11 = true,
            stockGlesHasBc = false,
            systemZinkSupported = false,
            systemZinkReason = "Missing VK_KHR_maintenance5",
            sdkInt = 36,
        )
        val avail = BackendPlanner.availableBackends(profile, hasCustomDriver = false)
        assertFalse(avail.first { it.choice == BackendChoice.FREEDRENO_KGSL }.available)
        assertFalse(avail.first { it.choice == BackendChoice.ZINK_SYSTEM }.available)
        assertTrue(avail.first { it.choice == BackendChoice.LTW_NATIVE }.available)

        val prefs = FakePrefs()
        prefs.edit().putString("backend", "ltw-angle").commit()
        assertEquals(BackendChoice.LTW_NATIVE, Settings(prefs).backend)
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

        assertEquals(listOf("banners-turnip-aio"), DriverCatalog.sourcesFor(Vendor.ADRENO).map { it.id })
        assertEquals(listOf("mali-panvk"), DriverCatalog.sourcesFor(Vendor.MALI).map { it.id })
        assertEquals(listOf("radv-xclipse", "radeonsi-xclipse"), DriverCatalog.sourcesFor(Vendor.XCLIPSE).map { it.id })

        val radeonsiJson = """
            {
              "tag_name": "v2.3.0",
              "assets": [
                {"name": "radeonsi-xclipse-26.3.0-devel-de14709.zip", "browser_download_url": "https://example/r.zip", "size": 200}
              ]
            }
        """.trimIndent()
        val radeonsi = DriverCatalog.parseLatestRelease(DriverCatalog.SOURCES.first { it.id == "radeonsi-xclipse" }, radeonsiJson)
        assertEquals("radeonsi-xclipse-26.3.0-devel-de14709.zip", radeonsi.assetName)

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

    @Test
    fun mali4GbPresetWithLowSpritesKeepsAstcCacheAndSkipsBcHalving() {
        val profile = DeviceProfile(
            vendor = Vendor.MALI,
            renderer = "Mali-G57 MC2",
            hasKgsl = false,
            hasVulkan11 = true,
            stockGlesHasBc = false,
            systemZinkSupported = false,
            systemZinkReason = "Missing VK_KHR_maintenance5",
            sdkInt = 34,
        )
        val p = paths()
        val settings = Settings(FakePrefs())
        settings.applyAutoPresets(ramGb = 4, lowRam = false, hasNativeBc = false, defaultBackend = BackendChoice.LTW_NATIVE, onlyUnset = true)

        val plan = BackendPlanner.plan(profile, settings, p, null)
        assertEquals(BackendChoice.LTW_NATIVE, plan.resolvedBackend)
        assertFalse(plan.forceGlesContext)
        assertEquals(0, plan.glesMajorVersion)
        assertTrue(plan.useGlesRoute)
        assertTrue(plan.useAstcCache)
        assertFalse(plan.useLowSprites)
        assertTrue(plan.env.containsKey("FA_GL_LAYER_ASTC"))
        assertFalse(plan.env.containsKey("FA_GL_LAYER_HALF"))

        val gamePrefs = FakePrefs()
        val comp = FactorioConfig.write(
            prefs = gamePrefs,
            settings = settings,
            paths = p,
            cacheMakerId = plan.cacheMakerId,
            useGlesRoute = plan.useGlesRoute,
            hasNativeBc = plan.hasNativeBc,
            useAstcLayer = plan.useAstcCache,
            useLowLayer = plan.useLowSprites,
        )
        assertEquals(Compression.ASTC, comp)
        val ini = p.config.readText()
        assertTrue("graphics-quality=medium" in ini)
        assertTrue("texture-compression-level=none" in ini)
    }

    @Test
    fun speedTestFitAndRecommenderPickWorkingFastDriverAndResolution() {
        val slowFit = DriverProbe.fitResolution(
            listOf(
                DriverProbe.SpeedSample(1782, 810, 80, 1500.0),
                DriverProbe.SpeedSample(890, 404, 150, 1500.0),
            ),
            nativeW = 2376,
            nativeH = 1080,
        )
        assertEquals(50 to true, slowFit)

        val fastFit = DriverProbe.fitResolution(
            listOf(
                DriverProbe.SpeedSample(1782, 810, 400, 1500.0),
                DriverProbe.SpeedSample(890, 404, 800, 1500.0),
            ),
            nativeW = 2376,
            nativeH = 1080,
        )
        assertEquals(75 to false, fastFit)

        val profile = DeviceProfile(
            vendor = Vendor.ADRENO,
            renderer = "Adreno (TM) 750",
            hasKgsl = true,
            hasVulkan11 = true,
            stockGlesHasBc = true,
            systemZinkSupported = false,
            systemZinkReason = "",
            sdkInt = 37,
        )
        val settings = Settings(FakePrefs())
        val p = paths()
        val turnip = DriverStore.InstalledDriver("t1", "Turnip", "vulkan.adreno.so", Vendor.ADRENO, File(p.drivers, "t1"), "turnip.zip", "27", sourceId = "banners-turnip-aio", releaseTag = "r6")
        settings.setDriverCheckJson("freedreno-kgsl", DriverProbe.Record(passed = false, error = "GPU fault").toJson())
        settings.setDriverCheckJson(
            "custom:t1",
            DriverProbe.Record(
                passed = true,
                speed = listOf(DriverProbe.SpeedSample(1782, 810, 450, 1500.0)),
            ).toJson(),
        )
        val rec = DriverProbe.recommend(profile, settings, listOf(turnip), ramGb = 16, lowRam = false, nativeW = 2376, nativeH = 1080)
        assertEquals(BackendChoice.ZINK_CUSTOM, rec.backend)
        assertEquals("t1", rec.customDriverId)
        assertEquals(75, rec.resolutionScale)
        assertFalse(rec.lightGraphics)
        assertTrue(rec.fromSpeedTest)
    }

    @Test
    fun turnipIsNeverMisclassifiedAsQualcommProprietaryAndCrossResRecommendNormalizes() {
        val p = paths()
        val turnip = DriverStore.InstalledDriver(
            id = "t1", name = "Turnip v27.0.0", libraryName = "vulkan.adreno.so",
            vendor = Vendor.ADRENO, dir = File(p.drivers, "t1"),
            sourceFile = "Turnip-v27.0.0-Banners-AIO.zip", version = "27",
            sourceId = "banners-turnip-aio", metaVendor = "Mesa",
        )
        val qcom = DriverStore.InstalledDriver(
            id = "q1", name = "Qualcomm 886.6", libraryName = "vulkan.adreno.so",
            vendor = Vendor.ADRENO, dir = File(p.drivers, "q1"),
            sourceFile = "qcom-886.6.zip", version = "886.6",
            metaVendor = "Qualcomm",
        )
        assertFalse(turnip.isQualcommProprietary)
        assertTrue(qcom.isQualcommProprietary)

        val profile = DeviceProfile(
            vendor = Vendor.ADRENO,
            renderer = "Adreno (TM) 750",
            hasKgsl = true,
            hasVulkan11 = true,
            stockGlesHasBc = true,
            systemZinkSupported = false,
            systemZinkReason = "",
            sdkInt = 37,
        )
        val settings = Settings(FakePrefs())
        settings.setDriverCheckJson(
            "freedreno-kgsl",
            DriverProbe.Record(
                passed = true, atlasesOk = true, atlasesCopies = true,
                speed = listOf(DriverProbe.SpeedSample(3168, 1440, 375, 1500.0)),
            ).toJson(),
        )
        settings.setDriverCheckJson(
            "custom:t1",
            DriverProbe.Record(
                passed = true, atlasesOk = true, atlasesCopies = true,
                speed = listOf(DriverProbe.SpeedSample(1584, 720, 600, 1500.0)),
            ).toJson(),
        )
        val rec = DriverProbe.recommend(profile, settings, listOf(turnip), ramGb = 16, lowRam = false, nativeW = 3168, nativeH = 1440)
        assertEquals(BackendChoice.FREEDRENO_KGSL, rec.backend)

        settings.backend = BackendChoice.FREEDRENO_KGSL
        val adrenoPlan = BackendPlanner.plan(profile, settings, p, null)
        assertTrue(adrenoPlan.useGpuCompression)

        val maliProfile = profile.copy(vendor = Vendor.MALI, renderer = "Mali-G57 MC2", hasKgsl = false, stockGlesHasBc = false)
        val panvk = DriverStore.InstalledDriver("p1", "PanVK", "libvulkan_panfrost.so", Vendor.MALI, File(p.drivers, "p1"), "panvk.zip", "1.7", metaVendor = "Mesa")
        settings.setDriverCheckJson("custom:p1", DriverProbe.Record(passed = true, atlasesOk = true, atlasesCopies = true).toJson())
        settings.backend = BackendChoice.ZINK_CUSTOM
        settings.customDriverId = "p1"
        val maliPlan = BackendPlanner.plan(maliProfile, settings, p, panvk)
        assertFalse(maliPlan.useGpuCompression)
    }

    @Test
    fun adrenoLtwBypassesGlLayerUnlessLowSpritesAndDisablesGpuCompression() {
        val profile = DeviceProfile(
            vendor = Vendor.ADRENO,
            renderer = "Adreno (TM) 750",
            hasKgsl = true,
            hasVulkan11 = true,
            stockGlesHasBc = true,
            systemZinkSupported = false,
            systemZinkReason = "",
            sdkInt = 37,
        )
        val p = paths()
        val settings = Settings(FakePrefs())
        settings.backend = BackendChoice.LTW_NATIVE
        settings.spriteQuality = SpriteQuality.HIGH
        settings.setDriverCheckJson(
            "ltw-native",
            DriverProbe.Record(passed = true, atlasesOk = true, atlasesCopies = false).toJson(),
        )
        val hiPlan = BackendPlanner.plan(profile, settings, p, null)
        assertEquals(BackendChoice.LTW_NATIVE, hiPlan.resolvedBackend)
        assertTrue(hiPlan.hasNativeBc)
        assertFalse(hiPlan.useAstcCache)
        assertFalse(hiPlan.useLowSprites)
        assertFalse(hiPlan.useGlLayer)
        assertFalse(hiPlan.useGpuCompression)
        assertEquals(p.libLtw.absolutePath, hiPlan.eglLibraryForMojoExec)

        settings.spriteQuality = SpriteQuality.LOW
        val lowPlan = BackendPlanner.plan(profile, settings, p, null)
        assertTrue(lowPlan.useLowSprites)
        assertTrue(lowPlan.useGlLayer)
        assertEquals(p.libGlLayer.absolutePath, lowPlan.eglLibraryForMojoExec)
        assertEquals("1", lowPlan.env["FA_GL_LAYER_HALF"])
    }

    @Test
    fun parseRendererRetainsZinkRendererAndSkipsDiagnosticLines() {
        val zinkOut = """
            ZINK: acquired mojoexec vulkan handle 0xdeadbeef
            drivercheck: zink warning: experimental feature
            drivercheck: zink Vulkan 1.4(Turnip Adreno (TM) 750 (MESA_TURNIP))
            drivercheck: memory 11403 MB, 11397 MB available
            drivercheck: the picture is right
        """.trimIndent()
        assertEquals("zink Vulkan 1.4(Turnip Adreno (TM) 750 (MESA_TURNIP))", DriverProbe.parseRenderer(zinkOut))

        val panvkOut = """
            drivercheck: zink Vulkan 1.4(PanVK-G57 MC2 (MESA_PANVK))
            drivercheck: memory 4254 MB, 4248 MB available
            drivercheck: the picture is right
        """.trimIndent()
        assertEquals("zink Vulkan 1.4(PanVK-G57 MC2 (MESA_PANVK))", DriverProbe.parseRenderer(panvkOut))

        val gatedOut = """
            drivercheck: zink gated off: Vulkan 1.3 (Adreno (TM) 750) lacks VK_KHR_maintenance5
        """.trimIndent()
        assertEquals("", DriverProbe.parseRenderer(gatedOut))

        val ltwOut = """
            drivercheck: Mali-G57 MC2
            drivercheck: memory unknown: no GL_NVX_gpu_memory_info
            drivercheck: no S3TC, so no BC1, BC3 and mipmapped squares
            drivercheck: no RGTC, so no BC4 and BC5 squares
            drivercheck: the picture is right
        """.trimIndent()
        assertEquals("Mali-G57 MC2", DriverProbe.parseRenderer(ltwOut))
    }

    @Test
    fun externalOpenGlZipImportsAndPlansGalliumAndGlesWrapperRoutes() {
        fun buildZip(entries: Map<String, ByteArray>): ByteArray {
            val out = ByteArrayOutputStream()
            ZipOutputStream(out).use { zos ->
                for ((k, v) in entries) {
                    zos.putNextEntry(ZipEntry(k))
                    zos.write(v)
                    zos.closeEntry()
                }
            }
            return out.toByteArray()
        }

        val p = paths()
        val panfrostZip = buildZip(
            mapOf(
                "meta.json" to """
                    {"type":"opengl","name":"Mesa Panfrost 27.0","libraryName":"libEGL_mesa.so","mesaDriver":"panfrost","vendor":"Mali","env":{"PAN_MESA_DEBUG":"deqp"}}
                """.trimIndent().toByteArray(),
                "libEGL_mesa.so" to "fake-bionic-egl".toByteArray(),
                "libgallium_dri.so" to "fake-bionic-dri".toByteArray(),
            ),
        )
        val installedPanfrost = DriverStore.installZipStream(
            paths = p,
            input = ByteArrayInputStream(panfrostZip),
            sourceName = "panfrost-27.zip",
            deviceVendor = Vendor.MALI,
            sdkInt = 34,
            validateEntry = { !it.contains("..") && !it.startsWith("/") },
            validateMeta = { _, _, _, _, _, _, _ -> "OK|2|" },
            validateElf = { "OK|" },
        )
        assertEquals(DriverStore.DriverKind.OPENGL, installedPanfrost.kind)
        assertEquals(BackendChoice.GL_CUSTOM, installedPanfrost.backendChoice)
        assertEquals("panfrost", installedPanfrost.mesaDriver)
        assertFalse(installedPanfrost.isGlesWrapper)
        assertEquals("deqp", installedPanfrost.defaultEnv["PAN_MESA_DEBUG"])

        val maliProfile = DeviceProfile(
            vendor = Vendor.MALI,
            renderer = "Mali-G57 MC2",
            hasKgsl = false,
            hasVulkan11 = true,
            stockGlesHasBc = false,
            systemZinkSupported = false,
            systemZinkReason = "",
            sdkInt = 34,
        )
        val settings = Settings(FakePrefs())
        settings.backend = BackendChoice.GL_CUSTOM
        settings.customDriverId = installedPanfrost.id
        val panPlan = BackendPlanner.plan(maliProfile, settings, p, installedPanfrost)
        assertEquals(BackendChoice.GL_CUSTOM, panPlan.resolvedBackend)
        assertEquals(installedPanfrost.libraryFile.absolutePath, panPlan.eglLibraryForMojoExec)
        assertEquals("${installedPanfrost.dir.absolutePath}:${p.nativeLibs.absolutePath}", panPlan.mojoExecNativeDir)
        assertEquals(installedPanfrost.dir.absolutePath, panPlan.env["LIBGL_DRIVERS_PATH"])
        assertEquals("panfrost", panPlan.env["MESA_LOADER_DRIVER_OVERRIDE"])
        assertEquals("deqp", panPlan.env["PAN_MESA_DEBUG"])
        assertTrue(panPlan.useNamespaceBypass)
        assertTrue(panPlan.hasNativeBc)
        assertFalse(panPlan.useGlesRoute)
        assertFalse(panPlan.useGlLayer)

        val mgZip = buildZip(mapOf("libmobileglues.so" to "fake-bionic-mg".toByteArray()))
        val installedMg = DriverStore.installZipStream(
            paths = p,
            input = ByteArrayInputStream(mgZip),
            sourceName = "mobileglues-bionic.zip",
            deviceVendor = Vendor.MALI,
            sdkInt = 34,
            validateEntry = { !it.contains("..") && !it.startsWith("/") },
            validateMeta = { _, _, _, _, _, _, _ -> "WARN|0|Unrecognized" },
            validateElf = { "OK|" },
        )
        assertEquals(DriverStore.DriverKind.OPENGL, installedMg.kind)
        assertTrue(installedMg.isGlesWrapper)
        settings.customDriverId = installedMg.id
        val mgPlan = BackendPlanner.plan(maliProfile, settings, p, installedMg)
        assertEquals(BackendChoice.GL_CUSTOM, mgPlan.resolvedBackend)
        assertTrue(mgPlan.useGlesRoute)
        assertTrue(mgPlan.useAstcCache)
        assertTrue(mgPlan.useGlLayer)
        assertEquals(p.libGlLayer.absolutePath, mgPlan.eglLibraryForMojoExec)
        assertEquals(installedMg.libraryFile.absolutePath, mgPlan.env["FA_GL_LAYER_EGL"])
        assertEquals(p.shaderCache.absolutePath, mgPlan.env["MG_DIR_PATH"])
    }

    @Test
    fun plannerSetsAndroidVideoDriverRoutesExternalAngleAndRecommendPreservesAstcCache() {
        val p = paths()
        p.angle.mkdirs()
        File(p.angle, "libEGL_angle.so").writeText("egl")
        File(p.angle, "libGLESv2_angle.so").writeText("gles")

        val maliProfile = DeviceProfile(
            vendor = Vendor.MALI,
            renderer = "Mali-G57 MC2",
            hasKgsl = false,
            hasVulkan11 = true,
            stockGlesHasBc = false,
            systemZinkSupported = false,
            systemZinkReason = "",
            sdkInt = 33,
        )
        val settings = Settings(FakePrefs())
        settings.backend = BackendChoice.LTW_NATIVE
        settings.useAngle = true
        val plan = BackendPlanner.plan(maliProfile, settings, p, null)
        assertEquals("android", plan.env["SDL_VIDEO_DRIVER"])
        assertEquals(File(p.angle, "libEGL_angle.so").absolutePath, plan.env["LIBGL_EGL"])
        assertEquals(File(p.angle, "libGLESv2_angle.so").absolutePath, plan.env["LIBGL_GLES"])
        assertFalse(plan.useNamespaceBypass)
        assertTrue(plan.cacheMakerId.endsWith(":angle"))

        val xclipseProfile = maliProfile.copy(
            vendor = Vendor.XCLIPSE,
            renderer = "ANGLE ((Samsung Xclipse 920) on Vulkan 1.3.279)",
        )
        assertFalse(BackendPlanner.canUseAngle(xclipseProfile))

        val adrenoProfile = DeviceProfile(
            vendor = Vendor.ADRENO,
            renderer = "Adreno (TM) 750",
            hasKgsl = true,
            hasVulkan11 = true,
            stockGlesHasBc = true,
            systemZinkSupported = false,
            systemZinkReason = "",
            sdkInt = 37,
        )
        settings.astcCache = true
        val rec = DriverProbe.recommend(adrenoProfile, settings, emptyList(), ramGb = 16, lowRam = false, nativeW = 2376, nativeH = 1080)
        assertTrue(rec.astcCache)
    }
}
