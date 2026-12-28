# Subsystem: Android App Shell (Launcher, Game Process, Drivers & Storage)
Last Verified: 2026-12-28 | Repo Pin: `48015f9`

## Scope & Entry Points
- **Owns:** `app/build.gradle`, `app/lint.xml`, `app/proguard-rules.pro`, `app/src/main/AndroidManifest.xml`, `app/src/main/java/io/github/cozmicat123/factorio/{LauncherActivity,GameActivity}.kt`, `core/{drivers,game,runtime,saves,system}/`, `ui/{kit,screens,stage}/`, `app/src/main/res/`, and JUnit suite `app/src/test/java/io/github/cozmicat123/factorio/{BackendPlannerTest,StorageAndSentinelTest,FakePrefs}.kt`.
- **Does NOT own:** Native ELF loader/JNI C implementations (`docs/native-runtime.md`) or Mesa/LTW/gl_layer C/patch sources (`docs/graphics-backends.md`).
- **Entry points:** `LauncherActivity.kt` (main launcher UI), `GameActivity.kt` (isolated `:game` process hosting `SurfaceView` + native Factorio), `core/game/GameService.kt` (Foreground Service keeping paused game alive), `core/saves/GameFilesProvider.kt` (`DocumentsProvider` SAF export).

## Execution & Data Flow
1. `LauncherActivity.kt` initializes `Paths`, `Settings`, and `Phone`/GPU profile, runs system Vulkan probe via `DriverProbe.kt`, imports Factorio `.tar.xz` via `GameImport.kt` -> `Archives.kt` -> `xz_jni.c` into `getFilesDir()`, and lets the user pick/import drivers in `DriverDialog.kt` (`DriverCatalog.kt` + `DriverStore.kt`).
2. Before game start, `FactorioConfig.kt` reconciles `config.ini` presets (Sprite Quality, Low-VRAM, FPS cap, UI scale) and `BackendPlanner.kt` builds the exact `plan.env` map (applying per-driver custom `NAME=value` options last via `parseExtraOptions(settings.driverOptions(driverKey))`).
3. `GameActivity.kt` runs in `:game`, sets `plan.env` via `FactorioNative.nativeSetEnv`, clears `BootSentinel` once `FactorioLogWatch.kt` sees `Initialised OpenGL`, and tears down cleanly via `finishAndRemoveTask()` + `nativeExit` (`_exit`).

## Invariants & Non-Obvious Traps (`VERIFIED`)
- **UI & Build Stack (`pin: 48015f9`):** Kotlin app shell + 4 Java runtime/JNI bridges (`FactorioNative`, `GLESConstants`, `GLESProvider`, `SurfaceViewSurfaceProvider`), JVM 17 target, `minSdk 29`, SDK 36 / build-tools 36.0.0, R8 release minification, 8 flat sharp-cornered classic Android View widgets in `ui/kit/` (zero Jetpack Compose / Material 3).
- **No `android:isGame` / `appCategory="game"` (`pin: 48015f9`):** Enforced by `android-apk-ci.yml`; OEM game modes halve Factorio UPS.
- **Zero-Root / Zero-FUSE Storage (`pin: 48015f9`):** Factorio binaries and atlas caches run strictly inside `getFilesDir()`. User data (`saves/`, `mods/`, `config/`, `blueprints/`, `scenarios/`) is exposed via `GameFilesProvider` (`DocumentsProvider`; zero `MANAGE_EXTERNAL_STORAGE`). Importer strips archive symlink escapes, refuses headless server archives, deduplicates `mod (1).zip`, and strips `.tmp.zip`.
- **Surface, Input & Lifecycle (`pin: 0079cd8`):** `SurfaceViewSurfaceProvider` (`SurfaceView` only, no `TextureView`/ASR); `back -> Escape`; filter fake gamepads (require `AXIS_X/Y` or `AXIS_HAT_X/Y`); coalesce cursor redraws (~16 ms); inject large blueprints via SDL clipboard (> 20k chars avoids Gboard ANR); auto-show IME only on recent tap/key focus; Foreground Service (`specialUse`) keeps paused sessions alive; Phase 4 adds dual Gamepad + Mouse & Keys overlay with auto-hide on hardware input.
- **ADPF & Memory Defaults:** Default `low-vram-mode=true`; activate ADPF hints only during factory ticks (off during map load, else 2x slower load; back off after 8 refusals).
- **Queued Phase 3B Defects (do NOT edit during Phase 2B):**
  1. `POST_NOTIFICATIONS` timing (`LauncherActivity.kt:222-233` -> first-launch `onCreate` with persisted flag).
  2. `Preferred video driver -> Wayland/X11` guard (`FactorioConfig.kt` + `SDL_VIDEO_DRIVER=android` in `BackendPlanner.kt`).
  3. Main Menu `540p`–`720p` UI clipping (`FactorioConfig.kt:129-132` hardcoded `1.25` scale).
  4. `astcCache` clobbered to `false` (`DriverProbe.kt:263` + `SettingsScreen.kt:70`).
  5. `GameService` cross-process notification Quit fallback (`AndroidManifest.xml:66`, `GameService.kt:34-38`, `GameActivity.kt:56-64`).
  6. Cross-process `Settings.setDriverOptions()` sync `commit = true` (`Settings.kt:39`).

## Blast-Radius Table (Read Before Editing)
| If You Change | Must Also Inspect / Update | Verification Command |
| --- | --- | --- |
| `BackendPlanner.kt` or `DriverProbe.kt` | `BackendPlannerTest.kt`, `GameActivity.kt`, `native/graphics/{drivercheck,gpu_gating}.c` | `./gradlew :app:testDebugUnitTest :app:lintDebug` + on-device Check & launch |
| `DriverStore.kt` or `DriverDialog.kt` | `Settings.kt`, `BackendPlanner.kt`, `StorageAndSentinelTest.kt` | JUnit tests + install/check/reset/remove driver `.zip` on device |
| `FactorioConfig.kt` or `Settings.kt` | `SettingsScreen.kt`, `GameActivity.kt` (`:game` cross-process prefs) | JUnit tests + verify `config.ini` & `factorio_android.xml` across `:game` launch |
| `AndroidManifest.xml` or `app/build.gradle` | `proguard-rules.pro`, `lint.xml`, `.github/workflows/android-apk-ci.yml` | `android-apk-ci.yml` (Lint + Debug/R8 Release + `zipalign -c -P 16 -v 4`) |
