package io.github.cozmicat123.factorio.core.runtime

import io.github.cozmicat123.factorio.core.drivers.DriverCatalog.Vendor
import io.github.cozmicat123.factorio.core.drivers.DriverProbe
import io.github.cozmicat123.factorio.core.drivers.DriverStore
import io.github.cozmicat123.factorio.core.drivers.DriverStore.DriverKind
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.Settings
import io.github.cozmicat123.factorio.core.system.Settings.BackendChoice
import io.github.cozmicat123.factorio.core.system.Settings.SpriteQuality

/**
 * Pure, testable backend selection & environment planner for Option A runtime.
 * Enforces hardware gating, Mesa 26.3 Zink rules, external Bionic OpenGL/EGL .zip loading,
 * toggle-incompatibility rules, per-driver probe results/options, and libfactorio_gl_layer.so chaining.
 */
object BackendPlanner {
    data class DeviceProfile(
        val vendor: Vendor,
        val renderer: String,
        val hasKgsl: Boolean,
        val hasVulkan11: Boolean,
        val stockGlesHasBc: Boolean,
        val systemZinkSupported: Boolean,
        val systemZinkReason: String,
        val sdkInt: Int,
    ) {
        val stockGlesIsAngle: Boolean get() = renderer.startsWith("ANGLE (")
    }

    data class BackendAvailability(
        val choice: BackendChoice,
        val available: Boolean,
        val reason: String,
    )

    data class LaunchPlan(
        val resolvedBackend: BackendChoice,
        val eglLibraryForMojoExec: String,
        val mojoExecNativeDir: String,
        val useNamespaceBypass: Boolean,
        val forceGlesContext: Boolean,
        val glesMajorVersion: Int,
        val useGlesRoute: Boolean,
        val glesProviderType: String,
        val customDriver: DriverStore.InstalledDriver?,
        val useQglConfig: Boolean,
        val useGlLayer: Boolean,
        val useAstcCache: Boolean,
        val useLowSprites: Boolean,
        val hasNativeBc: Boolean,
        val useGpuCompression: Boolean,
        val cacheMakerId: String,
        val env: Map<String, String>,
        val warnings: List<String>,
    )

    fun defaultBackendFor(profile: DeviceProfile): BackendChoice =
        if (profile.vendor == Vendor.ADRENO && profile.hasKgsl) BackendChoice.FREEDRENO_KGSL
        else BackendChoice.LTW_NATIVE

    fun canUseAngle(profile: DeviceProfile): Boolean =
        profile.hasVulkan11 && !profile.stockGlesIsAngle

    fun availableBackends(
        profile: DeviceProfile,
        hasCustomDriver: Boolean,
        hasCustomGlDriver: Boolean = false,
    ): List<BackendAvailability> = listOf(
        BackendAvailability(
            BackendChoice.FREEDRENO_KGSL,
            profile.vendor == Vendor.ADRENO && profile.hasKgsl,
            if (profile.vendor != Vendor.ADRENO) "Adreno GPUs only"
            else if (!profile.hasKgsl) "/dev/kgsl-3d0 not accessible"
            else "Mesa 26.3.2 Gallium Freedreno over /dev/kgsl-3d0",
        ),
        BackendAvailability(
            BackendChoice.ZINK_CUSTOM,
            profile.hasVulkan11 && profile.sdkInt >= 28 && hasCustomDriver,
            when {
                !profile.hasVulkan11 -> "Requires Vulkan 1.1+"
                profile.sdkInt < 28 -> "Requires Android 9+"
                !hasCustomDriver -> "Import or download a Vulkan driver first"
                else -> "Mesa 26.3.2 Zink with custom Vulkan driver"
            },
        ),
        BackendAvailability(
            BackendChoice.ZINK_SYSTEM,
            profile.hasVulkan11 && profile.systemZinkSupported,
            when {
                !profile.hasVulkan11 -> "Requires Vulkan 1.1+"
                !profile.systemZinkSupported ->
                    profile.systemZinkReason.ifBlank { "Not probed yet or lacks Mesa 26.3 Zink baseline (VK_KHR_maintenance5)" }
                else -> "Mesa 26.3.2 Zink on system Vulkan"
            },
        ),
        BackendAvailability(
            BackendChoice.GL_CUSTOM,
            profile.sdkInt >= 28 && hasCustomGlDriver,
            when {
                profile.sdkInt < 28 -> "Requires Android 9+"
                !hasCustomGlDriver -> "Import an external Bionic OpenGL/EGL driver .zip first"
                else -> "External Bionic OpenGL/EGL driver"
            },
        ),
        BackendAvailability(
            BackendChoice.LTW_NATIVE,
            true,
            "LTW OpenGL-to-GLES 3 wrapper",
        ),
    )

    fun parseExtraOptions(raw: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (token in raw.trim().split(Regex("""\s+"""))) {
            val eq = token.indexOf('=')
            if (eq > 0) {
                val k = token.substring(0, eq).trim()
                val v = token.substring(eq + 1).trim()
                if (k.matches(Regex("""[A-Za-z_][A-Za-z0-9_]*"""))) {
                    out[k] = v
                }
            }
        }
        return out
    }

    fun plan(
        profile: DeviceProfile,
        settings: Settings,
        paths: Paths,
        customDriver: DriverStore.InstalledDriver?,
    ): LaunchPlan {
        val warnings = ArrayList<String>()
        val requested = settings.backend
        val usableCustomVulkan = customDriver?.takeIf {
            it.kind == DriverKind.VULKAN &&
                profile.hasVulkan11 &&
                profile.sdkInt >= 28 &&
                (it.vendor == Vendor.UNKNOWN || it.vendor == profile.vendor)
        }
        val usableCustomGl = customDriver?.takeIf {
            it.kind == DriverKind.OPENGL &&
                profile.sdkInt >= 28 &&
                (it.vendor == Vendor.UNKNOWN || it.vendor == profile.vendor)
        }
        val resolved = when (requested) {
            BackendChoice.FREEDRENO_KGSL ->
                if (profile.vendor == Vendor.ADRENO && profile.hasKgsl) BackendChoice.FREEDRENO_KGSL
                else {
                    warnings += "Freedreno KGSL unavailable on ${profile.vendor.label}; falling back to OpenGL ES (LTW)."
                    BackendChoice.LTW_NATIVE
                }
            BackendChoice.ZINK_CUSTOM ->
                if (usableCustomVulkan != null) BackendChoice.ZINK_CUSTOM
                else {
                    warnings += "No compatible custom Vulkan driver selected; falling back to default backend."
                    defaultBackendFor(profile)
                }
            BackendChoice.ZINK_SYSTEM ->
                if (profile.hasVulkan11 && profile.systemZinkSupported) BackendChoice.ZINK_SYSTEM
                else {
                    warnings += "System Vulkan lacks Mesa 26.3 Zink baseline; falling back to default backend."
                    defaultBackendFor(profile)
                }
            BackendChoice.GL_CUSTOM ->
                if (usableCustomGl != null) BackendChoice.GL_CUSTOM
                else {
                    warnings += "No compatible external OpenGL/EGL driver selected; falling back to default backend."
                    defaultBackendFor(profile)
                }
            BackendChoice.LTW_NATIVE -> BackendChoice.LTW_NATIVE
        }

        val activeCustom = when (resolved) {
            BackendChoice.ZINK_CUSTOM -> usableCustomVulkan
            BackendChoice.GL_CUSTOM -> usableCustomGl
            else -> null
        }
        val driverKey = DriverProbe.driverKey(resolved, activeCustom?.id)
        val probeRecord = DriverProbe.readRecord(settings, driverKey)

        val isLtw = resolved == BackendChoice.LTW_NATIVE
        val isZink = resolved == BackendChoice.ZINK_CUSTOM || resolved == BackendChoice.ZINK_SYSTEM
        val isKgsl = resolved == BackendChoice.FREEDRENO_KGSL
        val glCustom = activeCustom?.takeIf { resolved == BackendChoice.GL_CUSTOM }
        val useGlesRoute = isLtw || (glCustom != null && glCustom.isGlesWrapper)
        val preferAngle = useGlesRoute && settings.useAngle && canUseAngle(profile)
        val glesProvider = if (useGlesRoute) GLESProvider.getGlesProvider(paths.angle, preferAngle) else null

        val hasNativeBc = when {
            isKgsl -> true
            isZink -> true
            glCustom != null -> !glCustom.isGlesWrapper || profile.stockGlesHasBc
            else -> profile.stockGlesHasBc
        }

        // On non-BC GPUs (Mali/PowerVR/Xclipse), ASTC 4x4 beats raw RGBA8 by 4x VRAM and
        // gl_layer.c only halves BC1-BC5; SpriteQuality.LOW still uses Factorio's normal-res sprites.
        val useAstcCache = !hasNativeBc && settings.astcCache
        val useLowSprites = hasNativeBc && settings.spriteQuality == SpriteQuality.LOW
        // GPU texture compression is enabled only on verified Adreno desktop-GL drivers (never Mali/PanVK or Xclipse).
        val useGpuCompression = canUseGpuCompression(profile, resolved, probeRecord, useLowSprites, useAstcCache)
        val useGlLayer = useLowSprites || useAstcCache

        val baseEglPath = when {
            glCustom != null -> glCustom.libraryFile.absolutePath
            isLtw -> paths.libLtw.absolutePath
            else -> paths.libEglMesa.absolutePath
        }
        val eglForMojoExec = if (useGlLayer) paths.libGlLayer.absolutePath else baseEglPath
        val mojoExecNativeDir = if (glCustom != null) {
            "${glCustom.dir.absolutePath}:${paths.nativeLibs.absolutePath}"
        } else {
            paths.nativeLibs.absolutePath
        }

        val env = LinkedHashMap<String, String>()
        env["HOME"] = paths.home.absolutePath
        env["TMPDIR"] = paths.tmp.absolutePath
        env["SDL3_DYNAMIC_API"] = paths.libSdl3Bridge.absolutePath
        env["FACTORIO_SDL_LIBRARY"] = paths.libSdl3.absolutePath
        env["SDL_VIDEO_DRIVER"] = "android"
        env["SDL_ANDROID_LOW_LATENCY_AUDIO"] = "0"
        env["SDL_AUDIO_DEVICE_SAMPLE_FRAMES"] = "2048"
        env["SDL_TOUCH_MOUSE_EVENTS"] = "1"
        env["SDL_MOUSE_TOUCH_EVENTS"] = "0"
        env["MESA_SHADER_CACHE_DIR"] = paths.shaderCache.absolutePath
        env["MESA_GLSL_CACHE_DIR"] = paths.shaderCache.absolutePath
        env["LIBGL_DRIVERS_PATH"] = glCustom?.dir?.absolutePath ?: paths.nativeLibs.absolutePath
        if (settings.detailedLogs) {
            env["FACTORIO_LOADER_LOG"] = "1"
            env["MESA_DEBUG"] = "1"
            env["EGL_LOG_LEVEL"] = "debug"
        } else {
            env["FACTORIO_LOADER_LOG"] = "0"
        }

        var useBypass = !isLtw
        if (isKgsl) {
            env["MESA_LOADER_DRIVER_OVERRIDE"] = "kgsl"
            if (settings.freedrenoSysmem) env["FD_MESA_DEBUG"] = "sysmem"
            if (settings.freedrenoUbwcFix) env["FD_DEV_FEATURES"] = "enable_tp_ubwc_flag_hint=1"
        } else if (isZink) {
            env["MESA_LOADER_DRIVER_OVERRIDE"] = "zink"
            env["MESA_GL_VERSION_OVERRIDE"] = "4.6"
            env["MESA_GLSL_VERSION_OVERRIDE"] = "460"
        } else if (glCustom != null) {
            useBypass = true
            if (glCustom.mesaDriver.isNotBlank()) {
                env["MESA_LOADER_DRIVER_OVERRIDE"] = glCustom.mesaDriver
            }
            if (glCustom.isGlesWrapper) {
                glesProvider?.setEnvironment(env)
                env["LIBGL_NOERROR"] = "1"
                env["force_glsl_extensions_warn"] = "true"
                env["allow_higher_compat_version"] = "true"
                env["allow_glsl_extension_directive_midshader"] = "true"
                if (glCustom.libraryName.contains("mobileglues", ignoreCase = true)) {
                    env["MG_DIR_PATH"] = paths.shaderCache.absolutePath
                }
            }
            glCustom.defaultEnv.forEach { (k, v) -> env[k] = v }
        } else {
            val provider = glesProvider ?: GLESProvider.nativeProvider()
            provider.setEnvironment(env)
            useBypass = provider.requiresNamespace()
            env["LIBGL_NOERROR"] = "1"
            env["force_glsl_extensions_warn"] = "true"
            env["allow_higher_compat_version"] = "true"
            env["allow_glsl_extension_directive_midshader"] = "true"
        }

        if (useGlLayer) {
            env["FA_GL_LAYER_EGL"] = baseEglPath
            env["FA_GL_LAYER_GL"] = baseEglPath
            if (useLowSprites) {
                env["FA_GL_LAYER_HALF"] = "1"
            }
            if (useAstcCache) {
                env["FA_GL_LAYER_ASTC"] = paths.astcCache.absolutePath
                env["FA_GL_LAYER_ASTC_PINS"] = paths.atlasCacheNames.absolutePath
            }
        }

        // Apply per-driver custom NAME=value testing options last so user overrides take effect.
        parseExtraOptions(settings.driverOptions(driverKey)).forEach { (k, v) -> env[k] = v }

        val useQgl = resolved == BackendChoice.ZINK_CUSTOM && activeCustom != null &&
            activeCustom.isQualcommProprietary && settings.useQglConfig && paths.qglConfig.isFile

        val cacheMaker = buildString {
            append(resolved.id)
            if (activeCustom != null) append(":").append(activeCustom.id)
            if (preferAngle && glesProvider != null && glesProvider !is GLESProvider.NativeGLESProvider) {
                append(":angle")
            }
        }

        return LaunchPlan(
            resolvedBackend = resolved,
            eglLibraryForMojoExec = eglForMojoExec,
            mojoExecNativeDir = mojoExecNativeDir,
            useNamespaceBypass = useBypass,
            forceGlesContext = false,
            glesMajorVersion = 0,
            useGlesRoute = useGlesRoute,
            glesProviderType = glesProvider?.type().orEmpty(),
            customDriver = activeCustom,
            useQglConfig = useQgl,
            useGlLayer = useGlLayer,
            useAstcCache = useAstcCache,
            useLowSprites = useLowSprites,
            hasNativeBc = hasNativeBc,
            useGpuCompression = useGpuCompression,
            cacheMakerId = cacheMaker,
            env = env,
            warnings = warnings,
        )
    }

    fun canUseGpuCompression(
        profile: DeviceProfile,
        backend: BackendChoice,
        probeRecord: DriverProbe.Record?,
        useLowSprites: Boolean,
        useAstcCache: Boolean,
    ): Boolean = profile.vendor == Vendor.ADRENO &&
        (backend == BackendChoice.FREEDRENO_KGSL || backend == BackendChoice.ZINK_CUSTOM || backend == BackendChoice.ZINK_SYSTEM) &&
        !useLowSprites &&
        !useAstcCache &&
        probeRecord?.passed == true &&
        probeRecord.atlasesOk == true &&
        probeRecord.atlasesCopies == true
}
