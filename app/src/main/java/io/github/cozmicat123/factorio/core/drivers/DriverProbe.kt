package io.github.cozmicat123.factorio.core.drivers

import android.content.Context
import android.os.Build
import io.github.cozmicat123.factorio.core.drivers.DriverCatalog.Vendor
import io.github.cozmicat123.factorio.core.runtime.BackendPlanner
import io.github.cozmicat123.factorio.core.runtime.FactorioNative
import io.github.cozmicat123.factorio.core.runtime.GLESProvider
import io.github.cozmicat123.factorio.core.system.DisplaySize
import io.github.cozmicat123.factorio.core.system.LauncherLog
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.Settings
import io.github.cozmicat123.factorio.core.system.Settings.BackendChoice
import io.github.cozmicat123.factorio.core.system.Settings.SpriteQuality
import io.github.cozmicat123.factorio.core.system.objects
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Runs our bundled native Android EGL/mojoexec probes (libfa_drivercheck.so & libfa_speedtest.so)
 * in isolated child processes with timeouts and persists structured CheckRecord results.
 */
object DriverProbe {
    data class SpeedSample(val width: Int, val height: Int, val frames: Int, val elapsedMs: Double) {
        val msPerFrame: Double get() = if (frames > 0) elapsedMs / frames else 0.0
        fun toJson(): JSONObject = JSONObject()
            .put("width", width)
            .put("height", height)
            .put("frames", frames)
            .put("elapsedMs", elapsedMs)

        companion object {
            fun fromJson(o: JSONObject) = SpeedSample(
                o.getInt("width"),
                o.getInt("height"),
                o.getInt("frames"),
                o.getDouble("elapsedMs"),
            )
        }
    }

    data class Record(
        val passed: Boolean,
        val gated: Boolean = false,
        val gatedReason: String = "",
        val renderer: String = "",
        val hiddenExtensions: List<String> = emptyList(),
        val needsTimelines: Boolean = false,
        val memoryTotalMb: Int = 0,
        val memoryAvailMb: Int = 0,
        val vulkanFormats: String = "",
        val atlasesOk: Boolean? = null,
        val atlasesComesBack: Boolean? = null,
        val atlasesCopies: Boolean? = null,
        val fault: String = "",
        val speed: List<SpeedSample> = emptyList(),
        val error: String = "",
    ) {
        val brief: String get() = when {
            gated -> "Gated"
            fault.isNotEmpty() -> "GPU fault"
            !passed -> error.ifBlank { "Failed" }
            hiddenExtensions.isNotEmpty() -> "Passed · ${hiddenExtensions.size} ext off"
            needsTimelines -> "Passed · timeline layer"
            else -> "Passed"
        }

        fun speedSummary(): String = speed.mapIndexed { idx, s ->
            "%.1f%s at %dx%d".format(Locale.ROOT, s.msPerFrame, if (idx == 0) " ms/frame" else "", s.width, s.height)
        }.joinToString(", ")

        fun toJson(): JSONObject = JSONObject().apply {
            put("passed", passed)
            put("gated", gated)
            put("gatedReason", gatedReason)
            put("renderer", renderer)
            put("hiddenExtensions", hiddenExtensions.joinToString(","))
            put("needsTimelines", needsTimelines)
            put("memoryTotalMb", memoryTotalMb)
            put("memoryAvailMb", memoryAvailMb)
            put("vulkanFormats", vulkanFormats)
            if (atlasesOk != null) put("atlasesOk", atlasesOk)
            if (atlasesComesBack != null) put("atlasesComesBack", atlasesComesBack)
            if (atlasesCopies != null) put("atlasesCopies", atlasesCopies)
            put("fault", fault)
            put("speed", JSONArray(speed.map { it.toJson() }))
            put("error", error)
        }

        companion object {
            fun fromJson(o: JSONObject): Record = Record(
                passed = o.optBoolean("passed", false),
                gated = o.optBoolean("gated", false),
                gatedReason = o.optString("gatedReason", ""),
                renderer = o.optString("renderer", ""),
                hiddenExtensions = o.optString("hiddenExtensions", "").split(',').filter { it.isNotBlank() },
                needsTimelines = o.optBoolean("needsTimelines", false),
                memoryTotalMb = o.optInt("memoryTotalMb", 0),
                memoryAvailMb = o.optInt("memoryAvailMb", 0),
                vulkanFormats = o.optString("vulkanFormats", ""),
                atlasesOk = if (o.has("atlasesOk")) o.getBoolean("atlasesOk") else null,
                atlasesComesBack = if (o.has("atlasesComesBack")) o.getBoolean("atlasesComesBack") else null,
                atlasesCopies = if (o.has("atlasesCopies")) o.getBoolean("atlasesCopies") else null,
                fault = o.optString("fault", ""),
                speed = o.optJSONArray("speed")?.objects()?.map(SpeedSample::fromJson).orEmpty(),
                error = o.optString("error", ""),
            )
        }
    }

    private data class ExecResult(val exitCode: Int, val timedOut: Boolean, val output: String)

    private val HIDE_STEPS = listOf(
        emptyList(),
        listOf("VK_EXT_extended_dynamic_state3", "VK_EXT_color_write_enable", "VK_EXT_vertex_input_dynamic_state"),
        listOf("VK_EXT_extended_dynamic_state3", "VK_EXT_color_write_enable", "VK_EXT_vertex_input_dynamic_state", "VK_EXT_extended_dynamic_state2"),
        listOf("VK_EXT_extended_dynamic_state3", "VK_EXT_color_write_enable", "VK_EXT_vertex_input_dynamic_state", "VK_EXT_extended_dynamic_state2", "VK_EXT_extended_dynamic_state"),
    )

    private val RE_GATED = Regex("""drivercheck: zink gated off: ([^\n]+)""")
    private val RE_PROBE_OK = Regex("""drivercheck: zink probe ok: ([^\n]+)""")
    private val RE_MEMORY = Regex("""drivercheck: memory (\d+) MB, (\d+) MB available""")
    private val RE_FORMATS = Regex("""drivercheck: formats (Vulkan [^\n]+)""")
    private val RE_ATLASES = Regex("""drivercheck: atlases draws=(\d) comesBack=(\d) copies=(\d) takes=(-?\d+) of=(\d+)""")
    private val RE_SPEED = Regex("""speedtest: (\d+)x(\d+) (\d+) frames in (\d+(?:\.\d+)?) ms""")
    private val RE_FAULT = Regex("""JM atom \d+ failed[^\n]*|DEVICE LOST[^\n]*|VK_ERROR_DEVICE_LOST[^\n]*""")

    fun driverKey(choice: BackendChoice, customDriverId: String? = null): String =
        if (choice == BackendChoice.ZINK_CUSTOM && !customDriverId.isNullOrBlank()) "custom:$customDriverId"
        else choice.id

    fun readRecord(settings: Settings, key: String): Record? =
        settings.driverCheckJson(key)?.let { runCatching { Record.fromJson(it) }.getOrNull() }

    data class Recommendation(
        val backend: BackendChoice,
        val customDriverId: String,
        val resolutionScale: Int,
        val spriteQuality: SpriteQuality,
        val lightGraphics: Boolean,
        val lightLoading: Boolean,
        val astcCache: Boolean,
        val fromSpeedTest: Boolean,
    )

    private const val SPEED_GAME_SHARE = 0.28
    private const val SPEED_ENOUGH = 0.5

    /** Predicts frame time (ms/frame) at targetW x targetH from measured speedtest samples. */
    fun predictedMsAt(measured: List<SpeedSample>, targetW: Int, targetH: Int): Double? {
        val valid = measured.filter { it.frames > 0 && it.elapsedMs > 0.0 && it.width > 0 && it.height > 0 }
        if (valid.isEmpty()) return null
        val fine = valid.maxBy { it.width.toLong() * it.height }
        val coarse = valid.minBy { it.width.toLong() * it.height }
        val finePx = fine.width.toLong() * fine.height
        val coarsePx = coarse.width.toLong() * coarse.height
        val perMpx = if (finePx == coarsePx) {
            fine.msPerFrame / (finePx / 1e6)
        } else {
            ((fine.msPerFrame - coarse.msPerFrame) / ((finePx - coarsePx) / 1e6)).coerceAtLeast(0.0)
        }
        val fixedMs = if (finePx == coarsePx) 0.0 else (fine.msPerFrame - perMpx * finePx / 1e6).coerceAtLeast(0.0)
        val ms = fixedMs + perMpx * (targetW.toLong() * targetH) / 1e6
        return ms.takeIf { it > 0.0 }
    }

    /**
     * Fits measured speedtest samples to a linear pixel-cost model (adapted from PocketFoundry
     * SpeedTest.kt) and picks the finest scale <= DEFAULT_SCALE meeting the 30+ FPS gameplay floor.
     */
    fun fitResolution(
        measured: List<SpeedSample>,
        nativeW: Int,
        nativeH: Int,
        targetFps: Int = 60,
    ): Pair<Int, Boolean>? {
        val target = targetFps * SPEED_ENOUGH / SPEED_GAME_SHARE
        val scales = DisplaySize.SCALES.filter { it <= DisplaySize.DEFAULT_SCALE }
        var hasModel = false
        for (scale in scales) {
            val (w, h) = DisplaySize.scaled(nativeW, nativeH, scale)
            val ms = predictedMsAt(measured, w, h) ?: continue
            hasModel = true
            if (1000.0 / ms >= target) {
                return scale to false
            }
        }
        return if (hasModel) scales.last() to true else null
    }

    /** Recommends backend + graphics settings using saved DriverProbe checks when available. */
    fun recommend(
        profile: BackendPlanner.DeviceProfile,
        settings: Settings,
        installed: List<DriverStore.InstalledDriver>,
        ramGb: Int,
        lowRam: Boolean,
        nativeW: Int,
        nativeH: Int,
    ): Recommendation {
        val defaultChoice = BackendPlanner.defaultBackendFor(profile)
        val candidates = ArrayList<Pair<BackendChoice, String>>()
        candidates += defaultChoice to ""
        if (profile.hasVulkan11 && profile.sdkInt >= 28) {
            for (drv in installed) {
                if (drv.vendor == Vendor.UNKNOWN || drv.vendor == profile.vendor) {
                    candidates += BackendChoice.ZINK_CUSTOM to drv.id
                }
            }
        }
        if (profile.hasVulkan11 && profile.systemZinkSupported) {
            candidates += BackendChoice.ZINK_SYSTEM to ""
        }
        if (defaultChoice != BackendChoice.LTW_NATIVE) {
            candidates += BackendChoice.LTW_NATIVE to ""
        }

        val (refW, refH) = DisplaySize.scaled(nativeW, nativeH, DisplaySize.DEFAULT_SCALE)
        val scored = candidates.map { (choice, customId) ->
            val rec = readRecord(settings, driverKey(choice, customId.ifBlank { null }))
            val bestMs = rec?.takeIf { it.passed }?.let { predictedMsAt(it.speed, refW, refH) }
            Triple(choice to customId, rec, bestMs)
        }

        val defaultEntry = scored.first()
        val chosen = when {
            defaultEntry.second != null && !defaultEntry.second!!.passed -> {
                scored.filter { it.second?.passed == true && it.third != null }.minByOrNull { it.third!! }
                    ?: scored.firstOrNull { it.second == null || it.second!!.passed }
                    ?: Triple(BackendChoice.LTW_NATIVE to "", null, null)
            }
            defaultEntry.third != null -> {
                scored.filter { it.second?.passed == true && it.third != null }.minByOrNull { it.third!! }
                    ?: defaultEntry
            }
            else -> defaultEntry
        }

        val (choice, customId) = chosen.first
        val hasNativeBc = when (choice) {
            BackendChoice.FREEDRENO_KGSL, BackendChoice.ZINK_CUSTOM, BackendChoice.ZINK_SYSTEM -> true
            BackendChoice.LTW_NATIVE -> profile.stockGlesHasBc
        }
        val small = lowRam || ramGb <= 4
        val tier = when {
            small -> SpriteQuality.LOW
            ramGb <= 6 -> SpriteQuality.MEDIUM
            else -> SpriteQuality.HIGH
        }
        val fit = chosen.second?.takeIf { it.passed }?.let { fitResolution(it.speed, nativeW, nativeH) }
        val scale = fit?.first ?: if (small) 65 else DisplaySize.DEFAULT_SCALE
        val light = (fit?.second ?: false) || small
        return Recommendation(
            backend = choice,
            customDriverId = customId,
            resolutionScale = scale,
            spriteQuality = tier,
            lightGraphics = light,
            lightLoading = small,
            astcCache = !hasNativeBc,
            fromSpeedTest = fit != null,
        )
    }

    /** Fast (<150ms) Vulkan baseline probe for System Vulkan (Mesa 26.3 VK_KHR_maintenance5 gate). */
    fun probeSystemZink(context: Context): Boolean {
        val paths = Paths(context)
        val settings = Settings(context)
        if (!paths.binDriverCheck.isFile || !Gpu.hasVulkan(context)) {
            settings.systemZinkProbed = true
            settings.systemZinkCapOk = false
            settings.systemZinkCapReason = "Vulkan 1.1+ not available"
            return false
        }
        paths.ensureRuntimeDirs()
        BackendPlanner.writeTimelineLayerManifest(paths)
        val env = baseProbeEnv(paths)
        env["VK_LAYER_PATH"] = paths.vkLayers.absolutePath
        val res = runTool(paths.binDriverCheck, listOf("zink-probe"), env, timeoutSec = 10)
        val ok = !res.timedOut && res.exitCode == 0
        val reason = RE_GATED.find(res.output)?.groupValues?.get(1)?.trim()
            ?: RE_PROBE_OK.find(res.output)?.groupValues?.get(1)?.trim()
            ?: if (ok) "Meets Mesa 26.3 Vulkan baseline" else "System Vulkan probe failed (exit ${res.exitCode})"
        settings.systemZinkProbed = true
        settings.systemZinkCapOk = ok
        settings.systemZinkCapReason = reason
        LauncherLog.write(paths.launcherLog, "System Vulkan probe: ${if (ok) "OK" else "GATED"} ($reason)")
        return ok
    }

    /** Full native driver check + texture/atlas check + 2-resolution speed test. */
    fun runFullCheck(
        context: Context,
        choice: BackendChoice,
        customDriver: DriverStore.InstalledDriver?,
        onStep: (String, Float) -> Unit,
    ): Record {
        val paths = Paths(context)
        val settings = Settings(context)
        paths.ensureRuntimeDirs()
        BackendPlanner.writeTimelineLayerManifest(paths)

        val key = driverKey(choice, customDriver?.id)
        val rendererStr = Gpu.renderer.orEmpty()
        val vendor = Vendor.fromCode(FactorioNative.nativeClassifyGpuVendor(rendererStr))
        val profile = BackendPlanner.DeviceProfile(
            vendor = vendor,
            renderer = rendererStr,
            hasKgsl = File("/dev/kgsl-3d0").canRead(),
            hasVulkan11 = Gpu.hasVulkan(context),
            stockGlesHasBc = "BC" in Gpu.textureFormats,
            systemZinkSupported = settings.systemZinkProbed && settings.systemZinkCapOk,
            systemZinkReason = settings.systemZinkCapReason,
            sdkInt = Build.VERSION.SDK_INT,
        )

        val isLtw = choice == BackendChoice.LTW_NATIVE
        val isZink = choice == BackendChoice.ZINK_SYSTEM || choice == BackendChoice.ZINK_CUSTOM
        val isKgsl = choice == BackendChoice.FREEDRENO_KGSL

        val env = baseProbeEnv(paths)
        env["FA_EGL_LIBRARY"] = if (isLtw) paths.libLtw.absolutePath else paths.libEglMesa.absolutePath
        // LTW@ec0e899+ translates desktop OpenGL 3.3 Core to GLES 3.2..3.0 internally.
        env["FA_GLES_CONTEXT"] = "0"

        var useBypass = !isLtw
        if (isKgsl) {
            env["MESA_LOADER_DRIVER_OVERRIDE"] = "kgsl"
            if (settings.freedrenoSysmem) env["FD_MESA_DEBUG"] = "sysmem"
            if (settings.freedrenoUbwcFix) env["FD_DEV_FEATURES"] = "enable_tp_ubwc_flag_hint=1"
        } else if (isZink) {
            env["MESA_LOADER_DRIVER_OVERRIDE"] = "zink"
            env["MESA_GL_VERSION_OVERRIDE"] = "4.6"
            env["MESA_GLSL_VERSION_OVERRIDE"] = "460"
            if (paths.libTimelineLayer.isFile) env["VK_LAYER_PATH"] = paths.vkLayers.absolutePath
            if (choice == BackendChoice.ZINK_CUSTOM && customDriver != null) {
                env["FA_VULKAN_DRIVER_LIB"] = customDriver.libraryName
                env["FA_VULKAN_DRIVER_DIR"] = customDriver.dir.absolutePath
                if (customDriver.isQualcommProprietary && settings.useQglConfig && paths.qglConfig.isFile) {
                    env["FA_QGL_CONFIG"] = paths.qglConfig.absolutePath
                }
            }
        } else {
            val glesProvider = GLESProvider.nativeProvider()
            glesProvider.setEnvironment(env)
            useBypass = glesProvider.requiresNamespace()
            env["LIBGL_NOERROR"] = "1"
            env["force_glsl_extensions_warn"] = "true"
            env["allow_higher_compat_version"] = "true"
            env["allow_glsl_extension_directive_midshader"] = "true"
        }
        env["FA_MOJOEXEC_BYPASS"] = if (useBypass) "1" else "0"
        BackendPlanner.parseExtraOptions(settings.driverOptions(key)).forEach { (k, v) -> env[k] = v }

        val fullLog = StringBuilder()
        fun logSection(title: String, out: String) {
            fullLog.append("── ").append(title).append('\n')
            fullLog.append(out.trim()).append("\n\n")
        }

        // 1. Zink Vulkan capability pre-flight
        var needsTimelines = false
        if (isZink) {
            onStep("Checking Vulkan capabilities", 0.1f)
            val probe = runTool(paths.binDriverCheck, listOf("zink-probe"), env, timeoutSec = 15)
            logSection("zink-probe (${choice.label})", probe.output)
            if (probe.timedOut || probe.exitCode != 0) {
                val reason = RE_GATED.find(probe.output)?.groupValues?.get(1)?.trim()
                    ?: "Vulkan driver lacks Mesa 26.3 baseline"
                if (choice == BackendChoice.ZINK_SYSTEM) {
                    settings.systemZinkProbed = true
                    settings.systemZinkCapOk = false
                    settings.systemZinkCapReason = reason
                }
                val rec = Record(passed = false, gated = true, gatedReason = reason, error = reason)
                saveResult(paths, settings, key, rec, fullLog.toString())
                return rec
            }
            if ("VK_LAYER_KHRONOS_timeline_semaphore required" in probe.output) {
                needsTimelines = true
                env["VK_INSTANCE_LAYERS"] = "VK_LAYER_KHRONOS_timeline_semaphore"
            }
            if (choice == BackendChoice.ZINK_SYSTEM) {
                settings.systemZinkProbed = true
                settings.systemZinkCapOk = true
                settings.systemZinkCapReason = RE_PROBE_OK.find(probe.output)?.groupValues?.get(1)?.trim()
                    ?: "Meets Mesa 26.3 Vulkan baseline"
            }
        }

        // 2. OpenGL draw check (with Zink extension-hiding ladder)
        val steps = if (isZink) HIDE_STEPS else listOf(emptyList())
        var drawPassed = false
        var chosenHidden = emptyList<String>()
        var drawOutput = ""
        for ((idx, hide) in steps.withIndex()) {
            onStep("Drawing test picture", 0.25f + idx * 0.05f)
            val stepEnv = HashMap(env)
            if (hide.isNotEmpty()) stepEnv["ZINK_HIDE_EXTENSIONS"] = hide.joinToString(",")
            val res = runTool(paths.binDriverCheck, emptyList(), stepEnv, timeoutSec = 25)
            logSection("drivercheck (step $idx)", res.output)
            drawOutput = res.output
            if ("KHR_timeline_semaphore is required" in res.output && !needsTimelines) {
                needsTimelines = true
                env["VK_INSTANCE_LAYERS"] = "VK_LAYER_KHRONOS_timeline_semaphore"
                stepEnv["VK_INSTANCE_LAYERS"] = "VK_LAYER_KHRONOS_timeline_semaphore"
                val retry = runTool(paths.binDriverCheck, emptyList(), stepEnv, timeoutSec = 25)
                logSection("drivercheck (timeline layer retry)", retry.output)
                drawOutput = retry.output
                if (!retry.timedOut && retry.exitCode == 0) {
                    drawPassed = true
                    chosenHidden = hide
                    break
                }
            }
            if (!res.timedOut && res.exitCode == 0) {
                drawPassed = true
                chosenHidden = hide
                break
            }
        }

        val fault = RE_FAULT.find(fullLog)?.value?.trim().orEmpty()
        val memMatch = RE_MEMORY.find(drawOutput)
        val memTotal = memMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val memAvail = memMatch?.groupValues?.get(2)?.toIntOrNull() ?: 0
        val rendererLine = drawOutput.lines()
            .firstOrNull { it.startsWith("drivercheck: ") && "memory" !in it && "picture" !in it && "zink" !in it && "no S3TC" !in it && "no RGTC" !in it }
            ?.removePrefix("drivercheck: ")?.trim().orEmpty()

        if (!drawPassed || fault.isNotEmpty()) {
            val err = when {
                fault.isNotEmpty() -> "GPU fault: $fault"
                "the picture is wrong" in drawOutput -> "Wrong picture"
                "no OpenGL 3.3 context" in drawOutput -> "No OpenGL 3.3 context"
                else -> "Couldn't draw"
            }
            val rec = Record(
                passed = false,
                renderer = rendererLine,
                memoryTotalMb = memTotal,
                memoryAvailMb = memAvail,
                fault = fault,
                error = err,
            )
            saveResult(paths, settings, key, rec, fullLog.toString())
            return rec
        }

        if (chosenHidden.isNotEmpty()) env["ZINK_HIDE_EXTENSIONS"] = chosenHidden.joinToString(",")

        // 3. Atlas / BCn texture check (skip on LTW without native BC where S3TC isn't present)
        var formats = ""
        var atlasesOk: Boolean? = null
        var atlasesBack: Boolean? = null
        var atlasesCopies: Boolean? = null
        val checkTextures = !isLtw || (choice == BackendChoice.LTW_NATIVE && profile.stockGlesHasBc)
        if (checkTextures) {
            onStep("Checking compressed atlases", 0.55f)
            val texRes = runTool(paths.binDriverCheck, listOf("textures"), env, timeoutSec = 45)
            logSection("drivercheck textures", texRes.output)
            formats = RE_FORMATS.find(texRes.output)?.groupValues?.get(1)?.trim().orEmpty()
            RE_ATLASES.find(texRes.output)?.let { m ->
                atlasesOk = m.groupValues[1] == "1"
                atlasesBack = m.groupValues[2] == "1"
                atlasesCopies = m.groupValues[3] == "1"
            }
        }

        // 4. Native speed test at canonical default scale and half resolution (apples-to-apples across drivers)
        onStep("Running speed test", 0.75f)
        val (fullW, fullH) = DisplaySize.scaled(context, DisplaySize.DEFAULT_SCALE)
        val (halfW, halfH) = DisplaySize.scaled(fullW, fullH, 50)
        val speedEnv = HashMap(env)
        speedEnv["vblank_mode"] = "0"
        val speedRes = runTool(
            paths.binSpeedTest,
            listOf("${fullW}x$fullH", "${halfW}x$halfH"),
            speedEnv,
            timeoutSec = 35,
        )
        logSection("speedtest", speedRes.output)
        val samples = RE_SPEED.findAll(speedRes.output).map { m ->
            SpeedSample(
                width = m.groupValues[1].toInt(),
                height = m.groupValues[2].toInt(),
                frames = m.groupValues[3].toInt(),
                elapsedMs = m.groupValues[4].toDouble(),
            )
        }.toList()

        val finalFault = RE_FAULT.find(fullLog)?.value?.trim().orEmpty()
        val rec = Record(
            passed = finalFault.isEmpty(),
            renderer = rendererLine,
            hiddenExtensions = chosenHidden,
            needsTimelines = needsTimelines,
            memoryTotalMb = memTotal,
            memoryAvailMb = memAvail,
            vulkanFormats = formats,
            atlasesOk = atlasesOk,
            atlasesComesBack = atlasesBack,
            atlasesCopies = atlasesCopies,
            fault = finalFault,
            speed = samples,
            error = if (finalFault.isNotEmpty()) "GPU fault" else "",
        )
        onStep("Done", 1.0f)
        saveResult(paths, settings, key, rec, fullLog.toString())
        return rec
    }

    private fun saveResult(paths: Paths, settings: Settings, key: String, rec: Record, logText: String) {
        settings.setDriverCheckJson(key, rec.toJson())
        runCatching {
            paths.driverCheckLog.parentFile?.mkdirs()
            paths.driverCheckLog.writeText(logText)
        }
        val speedNote = rec.speedSummary().takeIf { it.isNotEmpty() }?.let { " · $it" }.orEmpty()
        LauncherLog.write(paths.launcherLog, "Driver check ($key): ${rec.brief}$speedNote")
    }

    private fun baseProbeEnv(paths: Paths): LinkedHashMap<String, String> = linkedMapOf(
        "HOME" to paths.home.absolutePath,
        "TMPDIR" to paths.tmp.absolutePath,
        "LD_LIBRARY_PATH" to paths.nativeLibs.absolutePath,
        "FA_NATIVE_LIB_DIR" to paths.nativeLibs.absolutePath,
        "LIBGL_DRIVERS_PATH" to paths.nativeLibs.absolutePath,
        "MESA_SHADER_CACHE_DIR" to paths.shaderCache.absolutePath,
        "MESA_GLSL_CACHE_DIR" to paths.shaderCache.absolutePath,
    )

    private fun runTool(bin: File, args: List<String>, env: Map<String, String>, timeoutSec: Long): ExecResult {
        if (!bin.isFile) return ExecResult(127, false, "Missing native probe binary: ${bin.path}")
        val pb = ProcessBuilder(listOf(bin.absolutePath) + args)
        pb.redirectErrorStream(true)
        pb.environment().putAll(env)
        val proc = pb.start()
        val out = StringBuilder()
        val reader = Thread {
            runCatching {
                proc.inputStream.bufferedReader().use { r ->
                    val buf = CharArray(4096)
                    while (true) {
                        val n = r.read(buf)
                        if (n < 0) break
                        out.append(buf, 0, n)
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!finished) proc.destroyForcibly()
        reader.join(2000)
        val code = if (finished) proc.exitValue() else 124
        return ExecResult(code, !finished, out.toString())
    }
}
