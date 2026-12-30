# Subsystem: Android App Shell (Launcher, Game Process, Drivers & Storage)
Last Verified: 2026-12-30 | Repo Pin: `9e04e65`

## Scope & Entry Points
- **Owns:** `app/build.gradle`, `app/lint.xml`, `app/proguard-rules.pro`, `app/src/main/AndroidManifest.xml`, `app/src/main/java/io/github/cozmicat123/factorio/{LauncherActivity,GameActivity}.kt`, `core/{drivers,game,runtime,saves,system}/`, `ui/{kit,screens,stage}/`, `app/src/main/res/`, and JUnit tests `app/src/test/java/io/github/cozmicat123/factorio/{BackendPlannerTest,StorageAndSentinelTest,FakePrefs}.kt`.
- **Does NOT own:** Native ELF loader/JNI C code (`docs/native-runtime.md`) or Mesa/LTW/`gl_layer` C/patch sources (`docs/graphics-backends.md`).
- **Entry points:** `LauncherActivity.kt` (launcher UI + first-start system Vulkan probe), `GameActivity.kt` (isolated `:game` process hosting `SurfaceView` + `fa-main` thread), `core/game/GameService.kt` (`:game` `specialUse` Foreground Service), `core/saves/GameFilesProvider.kt` (`DocumentsProvider` SAF export, `${applicationId}.files`).

## Execution & Data Flow
1. `LauncherActivity.kt:75-122` ensures runtime dirs, applies one-time `Settings.applyAutoPresets()`, runs background `DriverProbe.probeSystemZink()` (`libfa_drivercheck.so zink-probe`), imports Factorio `.tar.xz` via `GameImport.kt` -> `Archives.kt` (`NativeXz` -> `xz_jni.c`) into `getFilesDir()`, and manages drivers via `DriverDialog.kt` (`DriverCatalog.kt` + `DriverStore.kt`).
2. `GameActivity.kt:78-118` builds `BackendPlanner.DeviceProfile`, resolves `LaunchPlan` via `BackendPlanner.plan()`, writes `config.ini` + `:game` markers via `FactorioConfig.write(Settings.gameStatePrefs(this), ...)`, marks `BootSentinel`, and applies `plan.env` via `FactorioNative.nativeSetEnv()`.
3. `GameActivity.kt:130-275` loads `mojoexec` (`preloadVulkan` + `prepareEgl`), initializes `MojoSDL` (`SDLSubsystem`) + `SurfaceViewSurfaceProvider`, starts `GameService` + `FactorioLogWatch`, spawns `fa-main` (`FactorioNative.nativeRunFactorio`), and tears down via `finishAndExit()` (`finishAndRemoveTask()` + `FactorioNative.nativeExit()`).

## Invariants & Non-Obvious Traps (`VERIFIED`)
- **UI & Build Stack (`app/build.gradle`, `pin: f69dcfe`):** Kotlin shell + 4 Java bridges (`FactorioNative`, `GLESConstants`, `GLESProvider`, `SurfaceViewSurfaceProvider`), JVM 17, `compileSdk 36`, `minSdk 29`, `targetSdk 34`, `appcompat:1.8.0`, `core-ktx:1.13.1`, `commons-compress:1.28.0`, R8 release minification, `useLegacyPackaging = true` (both `jniLibs` and `dex`, required for `mojoexec`, `LIBGL_DRIVERS_PATH`, and Android 10+ W^X exec of `libfa_drivercheck.so`/`libfa_speedtest.so`), classic View widgets (zero Compose/Material 3; Pocket Foundry `ui/` replaced in Phase 3B).
- **Manifest invariants (`AndroidManifest.xml:22-31,46-82`, `pin: 48015f9`):** Intentionally omits `android:isGame` / `appCategory="game"` (OEM game modes halve UPS; note: not enforced by CI); sets `allowBackup="false"`, `allowNativeHeapPointerTagging="false"`, `hasFragileUserData="true"`; runs `GameActivity` and `GameService` in `:game`.
- **Zero-Root / Zero-FUSE Storage (`GameFilesProvider.kt`, `Archives.kt`, `pin: 48015f9`):** Game binaries and atlas caches stay in `getFilesDir()`. `GameFilesProvider` exposes `factorio/` via SAF (hides dotfiles and root `player-data.json`, blocks path traversal, unnumbers `mod (1).zip` duplicates); no `MANAGE_EXTERNAL_STORAGE`. `Archives.kt` blocks traversal and symlink escapes (`linkTarget` canonical check).
- **Surface, Input & Lifecycle (`GameActivity.kt`, `SurfaceViewSurfaceProvider.java`, `pin: 48015f9`):** `SurfaceView` only (no `TextureView`/ASR); `onBack` sends `KEYCODE_ESCAPE` (`GameActivity.kt:225-231`); `GameActivity.kt:158-171` bridges `SDLClipboard`; `GameActivity.kt:199-218` provides Phase 3 direct touch->mouse smoke (Phase 4 adds full Gamepad + Mouse & Keys overlay, fake-gamepad filtering, cursor coalescing, IME gating, ADPF ticks).
- **Separate `SharedPreferences` files (`Settings.kt:39-93,123-128,152-171`, `pin: f69dcfe`):** `factorio_android` stores UI/launcher settings using synchronous `edit(commit = true)` so `:game` reads fresh values immediately; `factorio_game_state` isolates `:game` applied-config markers (`lightApplied`, `lowVramApplied`, `uncompressedApplied`, `lightLoadingApplied`, `noGpuMemoryApplied`, `atlasCacheMaker`) so `:main` writes never clobber them.
- **Queued Phase 3B Defects (5 remaining; do NOT edit during Phase 2B):**
  1. `POST_NOTIFICATIONS` timing: `LauncherActivity.kt:222-233` requests permission inside `play()` right before `startActivity(GameActivity)` -> move to first-launch `onCreate` with persisted flag.
  2. `Preferred video driver -> Wayland/X11` guard: `FactorioConfig.kt` + `SDL_VIDEO_DRIVER=android` missing from `BackendPlanner.kt:210-275`.
  3. Main Menu `540p`–`720p` UI clipping: `FactorioConfig.kt:129-132` hardcodes `custom-proportional-ui-scale=1.25`.
  4. `astcCache` clobbered to `false`: `DriverProbe.kt:278` (`astcCache = !hasNativeBc` in `recommend()`) applied unconditionally by `SettingsScreen.kt:70`.
  5. `GameService` cross-process notification Quit fallback: `AndroidManifest.xml:66` (`:game`), `GameService.kt:34-39`, `GameActivity.kt:56-64`.

## Blast-Radius Table (Read Before Editing)
| If You Change | Must Also Inspect / Update | Verification Command |
| --- | --- | --- |
| `BackendPlanner.kt` or `DriverProbe.kt` | `BackendPlannerTest.kt` (11 tests), `GameActivity.kt:78-150`, `native/graphics/{drivercheck,gpu_gating}.c` | `./gradlew :app:testDebugUnitTest :app:lintDebug` + on-device Check & launch |
| `DriverStore.kt`, `DriverCatalog.kt`, or `DriverDialog.kt` | `Settings.kt`, `BackendPlanner.kt`, `StorageAndSentinelTest.kt` (7 tests) | JUnit tests + install/check/reset/remove driver `.zip` on device |
| `FactorioConfig.kt` or `Settings.kt` | `SettingsScreen.kt`, `GameActivity.kt:93-103`, `StorageAndSentinelTest.kt` | JUnit tests + verify `config.ini` & prefs across `:game` launch |
| `AndroidManifest.xml` or `app/build.gradle` | `proguard-rules.pro`, `lint.xml`, `.github/workflows/android-apk-ci.yml` | `android-apk-ci.yml` (Lint + Debug/R8 Release + `zipalign -c -P 16 -v 4`) |

## 2026-12-29 Audit Remediation Status (`VERIFIED`, `pin: f69dcfe`)
- **Phase 2B (`audit/phase2b-hardening`, `core/` only):**
  - [x] `Settings.kt:39-93,152-171`: Switched cross-process writes to `edit(commit = true)`.
  - [x] `Http.kt` & `Util.kt`: Removed dead `Http.post()` and dead `JSONArray.strings()`.
  - [x] `FactorioNative.java` & `factorio_jni.c`: Dropped unused duplicate `nativeUnwrapAngleName` JNI wrapper (`Gpu.kt:28-36` owns pure-Kotlin ANGLE unwrapping).
  - [ ] `DriverProbe.kt:159-160`: Recalibrate `SPEED_GAME_SHARE = 0.28` / `SPEED_ENOUGH = 0.5` against live OP12 + Mali-G57 (`LXX507`) FPS during Phase 3B on-device APK verification.
  - [x] `DriverProbe.parseRenderer` & `GL_CUSTOM` `.zip` import: Verified live on OP12 `f69dcfe` APK (3 Turnip zips, `kgsl`, `ltw`, `zink-system` gated, `mobileglues-glcustom.zip` imported & probed cleanly).
- **Phase 3B (`feat/phase3b-mojo-ui` — full UI replacement):**
  - Add GPU-detected external driver catalog options (`Panfrost` for Mali once fixed, `RadeonSI` for Xclipse; no `MobileGlues`) and an optional Vulkan-1.1+-gated `ANGLE` control (system toggle if present, external download button if absent, feeding `GLESProvider` under `LTW`).
  - Delete all 16 Pocket Foundry UI files under `app/src/main/java/io/github/cozmicat123/factorio/ui/` (`ui/kit/*`, `ui/stage/*`, `ui/screens/*` + `res/font/titillium_web_*.ttf`) and build a clean MojoLauncher-aligned Android UI.
  - Land the 5 remaining queued app-shell fixes above, and either wire or prune dead `Saves.kt:36-129` & `GameFilesProvider.kt:155-169` (`unnumberMods`).
