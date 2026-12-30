# Subsystem: Android App Shell (Launcher, Game Process, Drivers & Storage)
Last Verified: 2026-12-30 | Repo Pin: `df0c458` (`feat/phase3b-mojo-ui`)

## Scope & Entry Points
- **Owns:** `app/build.gradle`, `app/lint.xml`, `app/proguard-rules.pro`, `app/src/main/AndroidManifest.xml`, `app/src/main/java/io/github/cozmicat123/factorio/{LauncherActivity,GameActivity}.*`, `core/{drivers,game,runtime,saves,system}/`, `ui/{mojo,fragments,prefs,drivers}/`, `ui/LogActivity.kt`, `app/src/main/res/`, and JUnit tests `app/src/test/java/io/github/cozmicat123/factorio/{BackendPlannerTest,StorageAndSentinelTest,FakePrefs}.kt`.
- **Does NOT own:** Native ELF loader/JNI C code (`docs/native-runtime.md`) or Mesa/LTW/`gl_layer` C/patch sources (`docs/graphics-backends.md`).
- **Entry points:** `LauncherActivity` (MojoLauncher host activity, `activity_mojo_ui.xml`, first-launch notification prompt, background `probeSystemZink`), `GameActivity.kt` (isolated `:game` process hosting `SurfaceView` + `fa-main` thread), `core/game/GameService.kt` (`:game` `specialUse` FGS with in-process Quit hook + watchdog), `core/saves/GameFilesProvider.kt` (`DocumentsProvider` SAF export, `${applicationId}.files`), `ui/LogActivity.kt` (`activity_logs.xml`).

## Execution & Data Flow
1. `LauncherActivity` ensures runtime dirs, cleans `.tmp.zip` saves, applies one-time `Settings.applyAutoPresets()`, prompts once for `POST_NOTIFICATIONS` on API 33+ (`skipNotificationPrompt`), runs background `DriverProbe.probeSystemZink()`, and hosts `MainMenuFragment` (`fragment_launcher.xml`) + `PreferenceFragmentCompat` screens (`MainPreferenceFragment`, `VideoPreferenceFragment`, `GamePreferenceFragment`, `ExperimentalPreferenceFragment`) with `ProgressLayout`.
2. Bottom bar (`SaveSpinner` + `MineButton`): before import, `MineButton` shows `IMPORT FACTORIO` and launches the `.tar.xz` picker (`GameImport.kt` -> `Archives.kt` -> `NativeXz`); after import, it flips to `PLAY` and `SaveSpinner` selects `Main Menu` or any save in `Saves.all(paths)`.
3. `VideoPreferenceFragment` hides incompatible/unavailable renderers (`Freedreno` Adreno+KGSL only, `Zink` only when system Vulkan probed OK or compatible Vulkan driver installed, `System Vulkan` switch only when probed OK, `ASTC` only when `!hasNativeBc`, `Ignore notch` only when `hasNotch(activity)`). `DriverConfigDialog` (`PackageSelector` subclass) manages installed Vulkan & OpenGL drivers, checks/benchmarks, env options, updates, and GPU-detected downloads (`DriverCatalog`: Adreno `Turnip Banners-AIO`, Mali `PanVK`, Xclipse `RADV` + `RadeonSI`; no `MobileGlues`). Under `LTW` on Vulkan 1.1+ non-stock-ANGLE GPUs, `use_angle` / `download_angle` wire `GLESProvider.SystemAngleProvider` (`/system/lib64`) or `AngleStore` (`files/angle/` extracted from `MojoLauncher/AnglePlugin@rel`).
4. `GameActivity.kt` runs `GameFilesProvider.unnumberMods(paths.mods)`, sets `sustainedPerformance`, resolves `LaunchPlan` (`SDL_VIDEO_DRIVER=android`, ANGLE provider if enabled, `libfactorio_gl_layer.so` if ASTC/Low), writes `config.ini` (`linux-preferred-video-driver=auto`, `custom-proportional-ui-scale=1.0` at `<=720p` else `1.25`) + `:game` markers via `FactorioConfig.write(Settings.gameStatePrefs(this), ...)`, loads `mojoexec` + `MojoSDL` (`SurfaceViewSurfaceProvider`), registers `GameService.onQuitRequested` (with 5s `:game` `_exit(0)` fallback), and runs `fa-main`.

## Invariants & Non-Obvious Traps (`VERIFIED`)
- **UI & Build Stack (`app/build.gradle`, `pin: df0c458`):** Mixed Kotlin (`core/`, `GameActivity.kt`, `LogActivity.kt`, JUnit tests) + verbatim upstream `MojoLauncher@803b104c` Java UI/widgets/XML/resources + 28 verbatim `portrait-sdp@ed33e89cbc` / `portrait-ssp@6c02fd739b` `values-sw*dp-port` buckets (`appcompat:1.8.0`, `core-ktx:1.13.1`, `preference:1.2.1`, `constraintlayout:2.2.1`, `recyclerview:1.3.2`, `commons-compress:1.28.0`; zero Compose, zero Material 3, zero JitPack). R8 release minification keeps `ui.**` via `proguard-rules.pro`. `useLegacyPackaging = true` for `jniLibs` and `dex`.
- **No-Translation Rule (`pin: df0c458`):** Pocket Foundry upstream files in `core/` are natively Kotlin — keep them in Kotlin. MojoLauncher upstream UI/insets files are natively Java — copy them verbatim in Java from `.cache/upstream-mojolauncher` and edit only the Factorio hooks.
- **Manifest invariants (`AndroidManifest.xml`, `pin: df0c458`):** Omits `android:isGame` / `appCategory="game"`; `allowBackup="false"`, `allowNativeHeapPointerTagging="false"`, `hasFragileUserData="true"`; `LauncherActivity` omits `configChanges` so portrait/landscape swaps `layout/` <-> `layout-land/` cleanly; `GameActivity` stays `sensorLandscape` in `:game`.
- **Separate `SharedPreferences` files (`Settings.kt`, `pin: f095927`):** All XML preferences use `android:persistent="false"` so every toggle writes synchronously through `Settings.kt` (`factorio_android`, `commit = true`) for `:game` parity; `factorio_game_state` isolates `:game` applied-config markers.
- **Surface & VSync (`pin: f095927`):** `SurfaceView` only (`SurfaceViewSurfaceProvider`). No `alternate_surface`/`TextureView` toggle and no `force_vsync` toggle.
- **`AnglePlugin` ELF verification (`pin: df0c458`):** `readelf -d` on `MojoLauncher/AnglePlugin@rel` arm64 `.so` files confirmed public NDK `DT_NEEDED` only (`libEGL_angle.so`: `libdl.so`, `libc.so`; `libGLESv2_angle.so`: `libdl.so`, `libm.so`, `libnativewindow.so`, `liblog.so`, `libc.so`), confirming `GLESProvider.ExternalAngleProvider.requiresNamespace() = false`.

## Blast-Radius Table (Read Before Editing)
| If You Change | Must Also Inspect / Update | Verification Command |
| --- | --- | --- |
| `BackendPlanner.kt` or `DriverProbe.kt` | `BackendPlannerTest.kt` (12 tests), `GameActivity.kt`, `VideoPreferenceFragment`, `native/graphics/{drivercheck,gpu_gating}.c` | `./gradlew :app:testDebugUnitTest :app:lintDebug` + on-device Check & launch |
| `DriverStore.kt`, `DriverCatalog.kt`, `AngleStore.kt`, or `DriverConfigDialog` | `Settings.kt`, `BackendPlanner.kt`, `GLESProvider.java`, `VideoPreferenceFragment` | JUnit tests + install/check/remove driver & ANGLE on device |
| `FactorioConfig.kt` or `Settings.kt` | `Video/Game/ExperimentalPreferenceFragment`, `GameActivity.kt`, `StorageAndSentinelTest.kt` (8 tests) | JUnit tests + verify `config.ini` & prefs across `:game` launch |
| `AndroidManifest.xml`, `app/build.gradle`, or `ui/mojo/*` | `proguard-rules.pro`, `lint.xml`, `.github/workflows/android-apk-ci.yml` | `android-apk-ci.yml` (20+ JUnit + Lint + Debug/R8 Release + `zipalign -c -P 16 -v 4`) |

## 2026-12-30 Full-Repo Provenance Audit & Subphase 3B-2/3B-3 Status (`pin: df0c458`)
- **Subphase 3B-2 Landed (`feat/phase3b-mojo-ui@df0c458`; CI `52802570181` queued during GitHub runner backlog):**
  - [x] Fixed `AndroidManifest.xml` (removed `configChanges` from `LauncherActivity`), `GameService.kt` (`if (!handled)` guard on `BROADCAST_QUIT`), `WindowInsetsHelper` + `GameActivity.kt` (`targetSdk 34` edge-to-edge on API 35–37, `displayCutout` safe insets, `FLAG_LAYOUT_IN_SCREEN`, focus re-apply, `launcher.log` inset print), and `PackageSelector.java` null-safe `onDismiss`.
  - [x] Generated all 28 verbatim `values-sw*dp-port/sdp_dimens.xml` buckets from `PojavLauncherTeam/portrait-sdp@ed33e89cbc` & `portrait-ssp@6c02fd739b` (no JitPack).
  - [x] Reworked layouts & strings to MojoLauncher proportions (single-line `MojoHeaderView`, padded `fitCenter` `edit_profile_button`, removed duplicate Import button, grouped `Renderer` / `Display and graphics`, `Game` / `Files and saves`, `Experimental`, concise human copy, preserved `safeModePrompt` & `LogActivity` tab on rotation).
  - [x] Audited all 238 tracked files for upstream provenance: `third_party/`, `patches/`, `native/`, `scripts/`, `app/.../core/` (except `WindowInsetsHelper.kt`), and `ui/mojo/*.java` are clean; identified 10 Mojo UI/insets files that were paraphrased into Kotlin in 3B-1.
- **Subphase 3B-3 Required Work (Next Chat):**
  1. **Replace 10 translated Kotlin Mojo UI/insets files with verbatim upstream Java** from `.cache/upstream-mojolauncher/app_mojo/src/main/java/` (changing only Factorio-specific hooks, keeping upstream structure/names/lifecycle intact):
     - `core/system/WindowInsetsHelper.kt` -> Java `Tools.setInsetsMode` + `hasNotch` (retaining our `targetSdk 34` API 35–37 edge-to-edge + `displayCutout` fix)
     - `LauncherActivity.kt` -> `BaseActivity.java` + `LauncherActivity.java`
     - `ui/fragments/MainMenuFragment.kt` -> `MainMenuFragment.java`
     - `ui/mojo/SaveSpinner.kt` -> `mcVersionSpinner.java` + `InstanceAdapter.java` (using clean `AppCompatTextView` or minimal inline `ExtendedView` drawable-sizing helper — no JitPack)
     - `ui/mojo/MojoHeaderView.kt` -> Java header matching `AccountSpinner.java` + `item_account.xml`
     - `ui/drivers/DriverConfigDialog.kt` -> `DriverConfigDialog.java` + `DriverViewAdapter.java` (with `ActivityResultLauncher` zip picker, catalog download, Test/Env/Update details, and lifecycle guards)
     - `ui/prefs/{Base,Main,Video,Game,Experimental}PreferenceFragment.kt` -> `LauncherPreferenceFragment.java` + `LauncherPreferenceVideoFragment.java` + `LauncherPreferenceMiscellaneousFragment.java` + `LauncherPreferenceExperimentalFragment.java`
  2. **Factorio in-game `config.ini` crash guards & full Phase 3B edge-case audit:**
     - Inspect real Factorio `2.1.25` `config.ini` keys / binary strings (e.g., `[sound]` `preferred-audio-driver` / `audio-backend`, `[graphics]` `linux-preferred-video-driver`, `preferred-screen-index`, `full-screen`, `optimize-for-low-vram`) and enforce safe Android overrides in `FactorioConfig.kt` + unit tests so in-game settings changes cannot break restart.
     - Audit every dialog, rotation, background/resume, empty-state, and permission edge case across the app shell before Phase 4.
  3. **CI + Live Verification + PR Merge:**
     - Confirm `Android APK CI` green (20+ JUnit, Lint, Debug & R8 Release, 16 KB zipalign).
     - Live OP12 verification: real Mojo UI visual parity (portrait & landscape), `Ignore notch` ON vs OFF (confirm `launcher.log` insets & visual cutout padding), `optimize-for-low-vram`, driver install/test/remove, Factorio launch & clean Quit.
     - Live Mali-G57 (`LXX507`, `adb install -r` preserving `2.2G` `/data/data/.../files/game`): Factorio launch on `LTW` + `ExternalAngleProvider` (`MojoLauncher/AnglePlugin`) + `DriverProbe.kt:159-160` `SPEED_GAME_SHARE` calibration.
     - Open PR `feat/phase3b-mojo-ui` -> `main`, confirm all 3 CI workflows green, and merge.
