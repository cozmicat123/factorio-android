package io.github.cozmicat123.factorio

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import git.artdeell.mojoexec.MojoExec
import git.mojo.sdl.SDL
import git.mojo.sdl.SDLActivity
import git.mojo.sdl.SDLClipboard
import io.github.cozmicat123.factorio.core.drivers.DriverCatalog.Vendor
import io.github.cozmicat123.factorio.core.drivers.DriverStore
import io.github.cozmicat123.factorio.core.drivers.Gpu
import io.github.cozmicat123.factorio.core.game.FactorioConfig
import io.github.cozmicat123.factorio.core.game.FactorioLogWatch
import io.github.cozmicat123.factorio.core.game.GameService
import io.github.cozmicat123.factorio.core.runtime.BackendPlanner
import io.github.cozmicat123.factorio.core.runtime.BootSentinel
import io.github.cozmicat123.factorio.core.runtime.FactorioNative
import io.github.cozmicat123.factorio.core.runtime.SurfaceViewSurfaceProvider
import io.github.cozmicat123.factorio.core.system.DisplaySize
import io.github.cozmicat123.factorio.core.system.LauncherLog
import io.github.cozmicat123.factorio.core.system.Paths
import io.github.cozmicat123.factorio.core.system.Settings
import io.github.cozmicat123.factorio.ui.kit.FullScreenActivity
import io.github.cozmicat123.factorio.ui.kit.MATCH
import io.github.cozmicat123.factorio.ui.kit.add
import io.github.cozmicat123.factorio.ui.kit.onBack
import java.io.File
import kotlin.concurrent.thread

/**
 * Dedicated :game process hosting MojoSDL's native SurfaceView and the in-process ELF loader.
 */
class GameActivity : FullScreenActivity(scaled = false) {
    private val paths by lazy { Paths(this) }
    private val settings by lazy { Settings(this) }
    private val surfaceProvider = SurfaceViewSurfaceProvider()

    @Volatile private var gameThreadStarted = false
    @Volatile private var renderWidth = 0
    @Volatile private var renderHeight = 0
    private var logWatch: FactorioLogWatch? = null

    private val quitReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == GameService.BROADCAST_QUIT) {
                LauncherLog.write(paths.launcherLog, "Quit requested from notification")
                runCatching { SDLActivity.nativeSendQuit() }
                window.decorView.postDelayed({ finishAndExit(0) }, 4000)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        if (!paths.gameBinary.isFile) {
            LauncherLog.write(paths.launcherLog, "Aborting launch: ${paths.gameBinary} missing")
            finishAndRemoveTask()
            return
        }
        paths.ensureRuntimeDirs()

        val renderer = Gpu.renderer.orEmpty()
        val vendor = Vendor.fromCode(FactorioNative.nativeClassifyGpuVendor(renderer))
        val profile = BackendPlanner.DeviceProfile(
            vendor = vendor,
            renderer = renderer,
            hasKgsl = File("/dev/kgsl-3d0").canRead(),
            hasVulkan11 = Gpu.hasVulkan(this),
            stockGlesHasBc = "BC" in Gpu.textureFormats,
            systemZinkSupported = settings.systemZinkProbed && settings.systemZinkCapOk,
            systemZinkReason = settings.systemZinkCapReason,
            sdkInt = Build.VERSION.SDK_INT,
        )
        val customDriver = DriverStore.find(paths, settings.customDriverId)
        val plan = BackendPlanner.plan(profile, settings, paths, customDriver)

        BackendPlanner.writeTimelineLayerManifest(paths)
        FactorioConfig.write(
            prefs = Settings.gameStatePrefs(this),
            settings = settings,
            paths = paths,
            cacheMakerId = plan.cacheMakerId,
            useGlesRoute = plan.forceGlesContext,
            hasNativeBc = plan.hasNativeBc,
            useAstcLayer = plan.useAstcCache,
            useLowLayer = plan.useLowSprites,
            useGpuCompression = plan.useGpuCompression,
        )

        BootSentinel.markBootStarting(paths, plan.resolvedBackend.id)
        LauncherLog.write(
            paths.launcherLog,
            "Launching Factorio: backend=${plan.resolvedBackend.id}, egl=${File(plan.eglLibraryForMojoExec).name}, " +
                "glLayer=${plan.useGlLayer}, astc=${plan.useAstcCache}, low=${plan.useLowSprites}, " +
                "custom=${plan.customDriver?.name ?: "none"}",
        )
        for (warn in plan.warnings) {
            LauncherLog.write(paths.launcherLog, "WARN: $warn")
        }

        for ((k, v) in plan.env) {
            FactorioNative.nativeSetEnv(k, v)
        }

        val (rw, rh) = DisplaySize.scaled(this, settings.resolutionScale)
        renderWidth = rw
        renderHeight = rh
        val refreshRate = if (Build.VERSION.SDK_INT >= 30) {
            display?.refreshRate ?: 60f
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay?.refreshRate ?: 60f
        }

        System.loadLibrary("mojoexec")
        MojoExec.setNativeLibraryDir(paths.nativeLibs.absolutePath)
        MojoExec.setUseBigCoreAffinity(settings.bigCoreAffinity)
        if (plan.customDriver != null) {
            MojoExec.configureCustomVulkanDriver(plan.customDriver.libraryName, plan.customDriver.dir.absolutePath)
            if (plan.useQglConfig) {
                MojoExec.setQglConfigPath(paths.qglConfig.absolutePath)
            }
            MojoExec.preloadVulkan()
        }
        val eglReady = MojoExec.prepareEgl(
            plan.eglLibraryForMojoExec,
            plan.useNamespaceBypass,
            plan.forceGlesContext,
            plan.glesMajorVersion,
        )
        if (!eglReady) {
            LauncherLog.write(paths.launcherLog, "ERROR: MojoExec.prepareEgl failed for ${plan.eglLibraryForMojoExec}")
            finishAndExit(3)
            return
        }

        // Initialize MojoSDL and register every static callback field (MojoSDL invokes
        // cursorCallback and grabListener without null checks in SDLActivity.java:157,200,206).
        SDL.initialize()
        SDL.setContext(this)
        SDL.setupJNI()
        SDLActivity.setCursorCallback { /* cursor bitmap updated; Phase 4 draws cursor overlay */ }
        SDLActivity.setCursorWarpCallback { _, _ -> }
        SDLActivity.setGrabListener { /* relative mouse grab state; Phase 4 wires pointer capture */ }
        SDLActivity.setClipboard(object : SDLClipboard {
            override fun getClipboardString(): String = runCatching {
                val cm = getSystemService(ClipboardManager::class.java)
                val clip = cm?.primaryClip
                if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(this@GameActivity).toString() else ""
            }.getOrDefault("")

            override fun setClipboardString(text: String) {
                runCatching {
                    val cm = getSystemService(ClipboardManager::class.java)
                    cm?.setPrimaryClip(ClipData.newPlainText("Factorio", text))
                }
            }
        })

        val loadSavePath = intent.getStringExtra(EXTRA_LOAD_SAVE)
        val surfaceView = surfaceProvider.create(
            this,
            renderWidth,
            renderHeight,
            object : SurfaceViewSurfaceProvider.SurfaceCallback {
                override fun onSurfaceAvailable(surface: Surface, width: Int, height: Int) {
                    SDLActivity.setNativeSurface(surface)
                    SDLActivity.nativeSetScreenResolution(renderWidth, renderHeight, renderWidth, renderHeight, 1.0f, refreshRate)
                    SDLActivity.onNativeSurfaceCreated()
                    SDLActivity.onNativeSurfaceChanged()
                    startGameOnce(loadSavePath)
                }

                override fun onSurfaceResized(width: Int, height: Int) {
                    SDLActivity.nativeSetScreenResolution(renderWidth, renderHeight, renderWidth, renderHeight, 1.0f, refreshRate)
                    SDLActivity.onNativeResize()
                }

                override fun onSurfaceDestroyed() {
                    SDLActivity.onNativeSurfaceDestroyed()
                }
            },
        )

        // Direct touch -> SDL mouse bridge for Phase 3 smoke (Phase 4 adds full control overlay).
        surfaceView.setOnTouchListener { view, event ->
            val vw = view.width.coerceAtLeast(1).toFloat()
            val vh = view.height.coerceAtLeast(1).toFloat()
            val x = (event.x / vw) * renderWidth
            val y = (event.y / vh) * renderHeight
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    SDLActivity.onNativeMouse(0, MotionEvent.ACTION_MOVE, x, y, false)
                    SDLActivity.onNativeMouseButton(1, 1)
                }
                MotionEvent.ACTION_MOVE -> {
                    SDLActivity.onNativeMouse(0, MotionEvent.ACTION_MOVE, x, y, false)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    SDLActivity.onNativeMouse(0, MotionEvent.ACTION_MOVE, x, y, false)
                    SDLActivity.onNativeMouseButton(1, 0)
                }
            }
            true
        }

        val root = FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            add(surfaceView, MATCH, MATCH)
        }
        setContentView(root)
        onBack {
            if (gameThreadStarted) {
                SDLActivity.onNativeKeyDown(KeyEvent.KEYCODE_ESCAPE)
                SDLActivity.onNativeKeyUp(KeyEvent.KEYCODE_ESCAPE)
            }
            true
        }

        ContextCompat.registerReceiver(
            this,
            quitReceiver,
            IntentFilter(GameService.BROADCAST_QUIT),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        GameService.start(this, paused = false)

        logWatch = FactorioLogWatch(
            logFile = paths.factorioLog,
            onOpenGlReady = {
                BootSentinel.markBootSucceeded(paths)
                LauncherLog.write(paths.launcherLog, "Factorio OpenGL initialized — boot sentinel cleared")
            },
            onFatalSignal = { reason ->
                LauncherLog.write(paths.launcherLog, "FATAL: $reason")
                finishAndExit(4)
            },
        ).also { it.start() }
    }

    private fun startGameOnce(loadSavePath: String?) {
        if (gameThreadStarted) return
        gameThreadStarted = true
        val args = ArrayList<String>().apply {
            add("--config")
            add(paths.config.absolutePath)
            if (!loadSavePath.isNullOrBlank()) {
                add("--load-game")
                add(loadSavePath)
            }
        }.toTypedArray()

        thread(name = "fa-main") {
            SDLActivity.nativeInitMainThread()
            val rc = FactorioNative.nativeRunFactorio(
                paths.gameBinary.absolutePath,
                paths.libBionicExtras.absolutePath,
                args,
            )
            LauncherLog.write(paths.launcherLog, "Factorio exited with code $rc")
            finishAndExit(rc)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            return super.onKeyDown(keyCode, event)
        }
        return SDLActivity.onNativeKeyDown(keyCode) || super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            return super.onKeyUp(keyCode, event)
        }
        return SDLActivity.onNativeKeyUp(keyCode) || super.onKeyUp(keyCode, event)
    }

    override fun onPause() {
        super.onPause()
        if (gameThreadStarted && settings.pauseInBackground) {
            runCatching { SDLActivity.nativePause() }
        }
        GameService.start(this, paused = true)
    }

    override fun onResume() {
        super.onResume()
        if (gameThreadStarted && settings.pauseInBackground) {
            runCatching { SDLActivity.nativeResume() }
        }
        GameService.start(this, paused = false)
    }

    override fun onDestroy() {
        logWatch?.stop()
        runCatching { unregisterReceiver(quitReceiver) }
        GameService.stop(this)
        super.onDestroy()
    }

    private fun finishAndExit(code: Int) {
        logWatch?.stop()
        GameService.stop(this)
        runCatching { finishAndRemoveTask() }
        runCatching { Thread.sleep(150) }
        FactorioNative.nativeExit(code)
    }

    companion object {
        const val EXTRA_LOAD_SAVE = "load_save"
    }
}
