package io.github.cozmicat123.factorio.core.runtime

import io.github.cozmicat123.factorio.core.drivers.DriverCatalog.Vendor
import io.github.cozmicat123.factorio.core.drivers.DriverStore
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.Settings
import io.github.cozmicat123.factorio.core.system.Settings.BackendChoice
import io.github.cozmicat123.factorio.core.system.Settings.SpriteQuality
import java.io.File

/**
 * Pure, testable backend selection & environment planner for Option A runtime.
 * Enforces hardware gating, Mesa 26.3 Zink rules, toggle-incompatibility rules,
 * and clean libfactorio_gl_layer.so chaining.
 */
object BackendPlanner {
    data class DeviceProfile(
        val vendor: Vendor,
        val renderer: String,
        val hasKgsl: Boolean,
        val hasVulkan11: Boolean,
        val hasSystemAngle: Boolean,
        val stockGlesIsAngle: Boolean,
        val stockGlesHasBc: Boolean,
        val systemZinkSupported: Boolean,
        val systemZinkReason: String,
        val sdkInt: Int,
    )

    data class BackendAvailability(
        val choice: BackendChoice,
        val available: Boolean,
        val reason: String,
    )

    data class LaunchPlan(
        val resolvedBackend: BackendChoice,
        val eglLibraryForMojoExec: String,
        val useNamespaceBypass: Boolean,
        val forceGlesContext: Boolean,
        val glesMajorVersion: Int,
        val customDriver: DriverStore.InstalledDriver?,
        val useQglConfig: Boolean,
        val useGlLayer: Boolean,
        val useAstcCache: Boolean,
        val useLowSprites: Boolean,
        val hasNativeBc: Boolean,
        val cacheMakerId: String,
        val env: Map<String, String>,
        val warnings: List<String>,
    )

    fun availableBackends(profile: DeviceProfile, hasCustomDriver: Boolean): List<BackendAvailability> = listOf(
        BackendAvailability(BackendChoice.AUTO, true, "Best safe default for ${profile.vendor.label}"),
        BackendAvailability(
            BackendChoice.FREEDRENO_KGSL,
            profile.vendor == Vendor.ADRENO && profile.hasKgsl,
            if (profile.vendor != Vendor.ADRENO) "Adreno GPUs only"
            else if (!profile.hasKgsl) "/dev/kgsl-3d0 not accessible"
            else "Native Mesa 26.3 Gallium Freedreno on KGSL",
        ),
        BackendAvailability(
            BackendChoice.ZINK_CUSTOM,
            profile.hasVulkan11 && profile.sdkInt >= 28 && hasCustomDriver,
            when {
                !profile.hasVulkan11 -> "Requires Vulkan 1.1+"
                profile.sdkInt < 28 -> "Requires Android 9+"
                !hasCustomDriver -> "Import or download a custom Vulkan driver first"
                else -> "Mesa 26.3 Zink via mojoexec custom Vulkan driver"
            },
        ),
        BackendAvailability(
            BackendChoice.ZINK_SYSTEM,
            profile.hasVulkan11 && profile.systemZinkSupported,
            when {
                !profile.hasVulkan11 -> "Requires Vulkan 1.1+"
                !profile.systemZinkSupported ->
                    profile.systemZinkReason.ifBlank { "System Vulkan lacks Mesa 26.3 Zink baseline (VK_KHR_maintenance5)" }
                else -> "Mesa 26.3 Zink on system Vulkan"
            },
        ),
        BackendAvailability(
            BackendChoice.LTW_NATIVE,
            true,
            "Patched LTW OpenGL-to-GLES 3 wrapper",
        ),
        BackendAvailability(
            BackendChoice.LTW_ANGLE,
            profile.hasSystemAngle && !profile.stockGlesIsAngle,
            when {
                profile.stockGlesIsAngle -> "System GLES already runs on ANGLE"
                !profile.hasSystemAngle -> "System ANGLE library not present on this ROM"
                else -> "Patched LTW over /system/lib64 ANGLE"
            },
        ),
    )

    fun resolveAutoBackend(profile: DeviceProfile, customDriver: DriverStore.InstalledDriver?): BackendChoice {
        if (customDriver != null && profile.hasVulkan11 && profile.sdkInt >= 28 &&
            (customDriver.vendor == Vendor.UNKNOWN || customDriver.vendor == profile.vendor)
        ) {
            return BackendChoice.ZINK_CUSTOM
        }
        if (profile.vendor == Vendor.ADRENO && profile.hasKgsl) {
            return BackendChoice.FREEDRENO_KGSL
        }
        return BackendChoice.LTW_NATIVE
    }

    fun plan(
        profile: DeviceProfile,
        settings: Settings,
        paths: Paths,
        customDriver: DriverStore.InstalledDriver?,
    ): LaunchPlan {
        val warnings = ArrayList<String>()
        val requested = settings.backend
        val usableCustom = customDriver?.takeIf {
            profile.hasVulkan11 && profile.sdkInt >= 28 &&
                (it.vendor == Vendor.UNKNOWN || it.vendor == profile.vendor)
        }
        val resolved = when (requested) {
            BackendChoice.AUTO -> resolveAutoBackend(profile, usableCustom)
            BackendChoice.FREEDRENO_KGSL ->
                if (profile.vendor == Vendor.ADRENO && profile.hasKgsl) BackendChoice.FREEDRENO_KGSL
                else {
                    warnings += "Freedreno KGSL unavailable on ${profile.vendor.label}; falling back to Patched LTW."
                    BackendChoice.LTW_NATIVE
                }
            BackendChoice.ZINK_CUSTOM ->
                if (usableCustom != null) BackendChoice.ZINK_CUSTOM
                else {
                    warnings += "No compatible custom Vulkan driver selected; falling back to auto default."
                    resolveAutoBackend(profile, null)
                }
            BackendChoice.ZINK_SYSTEM ->
                if (profile.hasVulkan11 && profile.systemZinkSupported) BackendChoice.ZINK_SYSTEM
                else {
                    warnings += "System Vulkan lacks Mesa 26.3 Zink requirements; falling back to safe default."
                    resolveAutoBackend(profile, usableCustom)
                }
            BackendChoice.LTW_ANGLE ->
                if (profile.hasSystemAngle && !profile.stockGlesIsAngle) BackendChoice.LTW_ANGLE
                else BackendChoice.LTW_NATIVE
            BackendChoice.LTW_NATIVE -> BackendChoice.LTW_NATIVE
        }

        val isLtw = resolved == BackendChoice.LTW_NATIVE || resolved == BackendChoice.LTW_ANGLE
        val isZink = resolved == BackendChoice.ZINK_CUSTOM || resolved == BackendChoice.ZINK_SYSTEM
        val isKgsl = resolved == BackendChoice.FREEDRENO_KGSL
        val useAngle = resolved == BackendChoice.LTW_ANGLE

        // Native BC availability per backend (verified on 4 GPUs in Phase 2 Step 2E).
        val hasNativeBc = when {
            isKgsl -> true
            isZink -> true // Turnip, QCOM, PanVK (BCn emu), and RADV all pass textures BC=yes
            useAngle -> false // QCOM/Mali system ANGLE drops GL_EXT_texture_compression_s3tc
            else -> profile.stockGlesHasBc
        }

        val useLowSprites = settings.spriteQuality == SpriteQuality.LOW
        val useAstcCache = !useLowSprites && !hasNativeBc && settings.astcCache
        val useGlLayer = useLowSprites || useAstcCache || isLtw

        val baseEglPath = if (isLtw) paths.libLtw.absolutePath else paths.libEglMesa.absolutePath
        val eglForMojoExec = if (useGlLayer) paths.libGlLayer.absolutePath else baseEglPath

        val env = LinkedHashMap<String, String>()
        env["HOME"] = paths.home.absolutePath
        env["TMPDIR"] = paths.tmp.absolutePath
        env["SDL3_DYNAMIC_API"] = paths.libSdl3Bridge.absolutePath
        env["FACTORIO_SDL_LIBRARY"] = paths.libSdl3.absolutePath
        env["SDL_ANDROID_LOW_LATENCY_AUDIO"] = "0"
        env["SDL_TOUCH_MOUSE_EVENTS"] = "1"
        env["SDL_MOUSE_TOUCH_EVENTS"] = "0"
        env["MESA_SHADER_CACHE_DIR"] = paths.shaderCache.absolutePath
        env["MESA_GLSL_CACHE_DIR"] = paths.shaderCache.absolutePath
        env["LIBGL_DRIVERS_PATH"] = paths.nativeLibs.absolutePath
        env["FACTORIO_LOADER_LOG"] = if (settings.detailedLogs) "1" else "0"

        var useBypass = !isLtw
        if (isKgsl) {
            env["MESA_LOADER_DRIVER_OVERRIDE"] = "kgsl"
            if (settings.freedrenoSysmem) env["FD_MESA_DEBUG"] = "sysmem"
            if (settings.freedrenoUbwcFix) env["FD_DEV_FEATURES"] = "enable_tp_ubwc_flag_hint=1"
        } else if (isZink) {
            env["MESA_LOADER_DRIVER_OVERRIDE"] = "zink"
            env["MESA_GL_VERSION_OVERRIDE"] = "4.6"
            env["MESA_GLSL_VERSION_OVERRIDE"] = "460"
            if (paths.libTimelineLayer.isFile) {
                env["VK_LAYER_PATH"] = paths.vkLayers.absolutePath
            }
        } else {
            val glesProvider = GLESProvider.getGlesProvider(useAngle)
            glesProvider.setEnvironment(env)
            useBypass = glesProvider.requiresNamespace()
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

        val activeCustom = if (resolved == BackendChoice.ZINK_CUSTOM) usableCustom else null
        val useQgl = activeCustom != null && activeCustom.isQualcommProprietary &&
            settings.useQglConfig && paths.qglConfig.isFile

        val cacheMaker = buildString {
            append(resolved.id)
            if (activeCustom != null) append(":").append(activeCustom.id)
        }

        return LaunchPlan(
            resolvedBackend = resolved,
            eglLibraryForMojoExec = eglForMojoExec,
            useNamespaceBypass = useBypass,
            forceGlesContext = isLtw,
            glesMajorVersion = 3,
            customDriver = activeCustom,
            useQglConfig = useQgl,
            useGlLayer = useGlLayer,
            useAstcCache = useAstcCache,
            useLowSprites = useLowSprites,
            hasNativeBc = hasNativeBc,
            cacheMakerId = cacheMaker,
            env = env,
            warnings = warnings,
        )
    }

    /** Writes Khronos timeline-semaphore layer JSON manifest pointing at our bundled .so. */
    fun writeTimelineLayerManifest(paths: Paths) {
        if (!paths.libTimelineLayer.isFile) return
        paths.vkLayers.mkdirs()
        val manifest = File(paths.vkLayers, "VkLayer_khronos_timeline_semaphore.json")
        manifest.writeText(
            """
            {
              "file_format_version": "1.1.2",
              "layer": {
                "name": "VK_LAYER_KHRONOS_timeline_semaphore",
                "type": "GLOBAL",
                "library_path": "${paths.libTimelineLayer.absolutePath}",
                "api_version": "1.2.131",
                "implementation_version": "1",
                "description": "Khronos timeline semaphore emulation layer",
                "device_extensions": [
                  {
                    "name": "VK_KHR_timeline_semaphore",
                    "spec_version": "2",
                    "entrypoints": [
                      "vkGetSemaphoreCounterValueKHR",
                      "vkWaitSemaphoresKHR",
                      "vkSignalSemaphoreKHR"
                    ]
                  }
                ]
              }
            }
            """.trimIndent() + "\n",
        )
    }
}
