# STATE.md — factorio-android
Active Phase: Phase 2B — Graphics Backend Hardening & Phase 0–2 Verification (aware of Phase 3 head `0079cd8`; HARD STOP before Phase 3B)
Next: Run a quick read-only Phase 0–1 invariant sanity check, then audit and harden all graphics backends using Phase 3 hardware findings — (1) live G57 `LTW` Exit hang trace (`debuggerd -b` + `/proc/$GPID/task/*/comm` + `logcat --pid`) & `astc=true` vs `false` check; (2) test `zenithblue` PanVK `v26.3.1` (`Mesa-PanVK-Android-v26.3.1-795ca7ff-adrenotools.zip`, `jm-v9 024` black-dash fix, `PANVK_BC_MODE=exact` check) on G57; (3) decide Mali LTW fix vs. optional importable Bionic MobileGlues `.zip`; (4) audit Adreno LTW (`gl_layer` bypass when `!low && !astc`, `Compression.GPU`) + OnePlus 12/12R Freedreno/Turnip/UBWC; (5) confirm Phase 0–2 invariants and CI green.
Stop When: Every Phase 0–2 graphics/runtime defect uncovered in Phase 3 is root-caused, fixed or cleanly scoped, CI (`native-ci.yml`, `graphics-backends.yml`, `android-apk-ci.yml`) is green on `main`, and hardware checks pass across OnePlus 12, OnePlus 12R, and Mali-G57 (plus Mali-G615 / Xclipse where available) — then advance to Phase 3B (App Shell).

## Setup, Targets & Pins
- **Repo:** `~/factorio-android` (Trunk-Based `main`, code head `0079cd8`) = `https://github.com/cozmicat123/factorio-android`
- **Pack / ROM:** `/sdcard/Download/pack-factorio-android.txt` (`./pack.sh`, excludes `KNOWLEDGE.md`).
- **KNOWLEDGE.md Index (read on demand):** `§1` Maintainer/Target · `§2` Factorio arm64 ELF · `§3` glibc->Bionic ABI · `§4` Upstream Graphics · `§5` PocketFoundry 110-release Pitfalls · `§6` Phase 1 Loader/CI · `§7` Phase 2A–2B Mesa/LTW/Timeline · `§8` Phase 2C UX/Surface · `§9` Phase 2D Mesa 26.3 Zink Gating · `§10` Phase 2E 4-GPU Benchmarks · `§11` Phase 3A App Shell/JNI.
- **Hardware:** OnePlus 12 (`CPH2573`, Adreno 750, YAAP Android 17 `SDK 37`, `/dev/kgsl-3d0`, 27W TEC), OnePlus 12R (Adreno 740), Lava Blaze 2 5G (`LXX507`, Mali-G57 MC2 `v9`, 6 GB RAM, `1208x540` @ 90 Hz, `wadb peer`). Testers: POCO X6 Pro (Dark, Mali-G615), Galaxy S22 Ultra (JimVulkan, Xclipse 920), Ahmedoope (Mali-G615, 12 GB).
- **Submodules & Sources:** `BionicExtras` (`2e8a3741`), `mimalloc` v3.7.2 (`d152301e`, `MI_OPT_ARCH=OFF`), `mojoexec` (`52e770a6`), `MojoSDL` (`b997051f`), `astc-encoder` v5.7.1 (`0affb51a`); Mesa `26.3.2` (`a517285df2`), `MojoLauncher/LTW` (`0d2adfb90f`), Khronos timeline layer (`vulkan-sdk-1.4.370.0`).
- **Reference Custom Vulkan Drivers:** Turnip `Banners-AIO v27.0.0`, Qualcomm `v886.6` (`vulkan.adr886.so`), `zenithblue-oss/panvk-kbase-android` `v26.3.1` (`Mesa-PanVK-Android-v26.3.1-795ca7ff-adrenotools.zip`), `JimVulkan/mali-panvk` (`Mesa 27.0.0-devel-f434375`), `JimVulkan/radv-xclipse v1.9.5` (`vulkan.radeon.so`).

## Locked Architecture & CI Invariants (details in KNOWLEDGE.md §4–10)
- **Runtime:** C17 ELF loader (`native/core/`, untouched Factorio PIE, `TLS_SLOT_APP=2`) + 2-layer Bionic shim + static `mimalloc` + `_exit()` (`nativeExit` in `factorio_jni.c:164-171`).
- **Window / Input / Audio:** `MojoSDL` (`SDL 3.5.0`, `SurfaceView`, no `TextureView`/ASR) + `libSDL3_bridge.so` (`SDL3_DYNAMIC_API`, `1315` slots); `AAudio` (`SDL_ANDROID_LOW_LATENCY_AUDIO=0`, `SDL_AUDIO_DEVICE_SAMPLE_FRAMES=2048`).
- **Graphics:** `mojoexec` AdrenoTools `.zip` importer (`SDK >= 28`); CI Mesa `26.3.2` (`Zink` + `Freedreno KGSL`); Khronos timeline layer; patched `LTW` (7 patches, native GLES only — `LTW · ANGLE` dropped in `0079cd8`); `libfactorio_gl_layer.so` (ASTC 4x4 cache + Low-sprite BC halving + GL 4.1->3.3 clamp); `fa-drivercheck` + `fa-speedtest`.
- **CI Workflows (green on `0079cd8`):** `native-ci.yml`, `graphics-backends.yml`, `android-apk-ci.yml` (`lint`, JUnit, 16 KB `zipalign`).

## Phase 2B Audit & Hardening Ledger (VERIFIED vs. HYPOTHESIS)
1. **Mali-G57 `PanVK` flashing horizontal black strips (UNVERIFIED):** Seen on JimVulkan `Mesa 27.0.0-devel-f434375` (`24951`-`24957`), vanishes during screenrecording; unaffected by Disable HW overlays or `PANVK_DEBUG=noafbc`/`sync`. **Audit:** inspect `/proc/$GPID/environ` & `.so` strings, test `zenithblue` `v26.3.1` (`jm-v9 024` cache-clean fix; check `PANVK_BC_MODE=exact`) + PocketFoundry `panvk-kbase-26.json` env vars (`DRIRC_CONFIGURATION`, `PANVK_KBASE_TILER_IR=0`, `PANVK_KBASE_HEAP_CHUNKS=10,400`).
2. **Mali-G57 `LTW` Exit hang (UNVERIFIED):** `factorio-current.log` stops at `Quitting: user-quit.` (never hits `Goodbye`) on all 3 `ltw-native` runs (`astc=false`); `gl_layer.c` has no destructor/`atexit`. **Audit:** live G57 `debuggerd -b`, thread `comm`, `logcat --pid` while hung.
3. **Mali-G615 Ahmedoope (`checks.txt` — pre-`0079cd8` APK):** Blocky 1x1 terrain/water occurred on `ltw-angle` (`astc=true`), while `ltw-native` (`astc=true`) exited `code -1` in 3 s on 2nd launch. Verified `gl_layer.c:2846` only intercepts `GL_RGBA`/`GL_UNSIGNED_BYTE`. **Audit:** test `astc=true` on G57 `ltw-native` and re-test Ahmed on `0079cd8+` `ltw-native` + `PanVK v26.3.1`.
4. **Mali GLES Policy (LTW vs. optional MobileGlues import):** PocketFoundry restricts `LTW` to `*Adreno*` and uses `MobileGlues` (14 patches) on Mali. Fix `LTW` on Mali if trace shows a clean bug; ONLY if LTW hits a hard Mali GLES wall, add optional downloadable/importable Bionic MobileGlues `.zip` (keep out of base APK).
5. **Adreno `LTW` full potential (VERIFIED IN CODE, NEEDS OP12 TEST):** `patches/ltw/` is clean for Adreno, but `BackendPlanner.kt:161` wraps `LTW` in `gl_layer` even when `!low && !astc`, and `BackendPlanner.kt:261-267` excludes `LTW_NATIVE` from `Compression.GPU`. Audit `gl_layer.c` `version_hooks` and test Adreno `LTW` `fa-drivercheck` (`atlasesCopies`) + live gameplay on OnePlus 12.
6. **External Gallium Mesa Hook (DEFER):** `JimVulkan/mali-panfrost` targets Bifrost (not Valhall yet); keep Zink + AdrenoTools intact and defer external Mesa `.zip` loading until Valhall Panfrost matures.

## Queued for Phase 3B (App Shell — do NOT work on these in Phase 2B)
1. `POST_NOTIFICATIONS` timing (`LauncherActivity.kt:222-233` -> first-launch `onCreate` w/ persisted flag).
2. `Preferred video driver -> Wayland/X11` guard (`FactorioConfig.kt` + `SDL_VIDEO_DRIVER=android` in `BackendPlanner.kt`).
3. Main Menu `540p`-`720p` UI clipping (`FactorioConfig.kt:129-132` hardcoded `1.25` scale).
4. `astcCache` clobbered to `false` (`DriverProbe.kt:263` + `SettingsScreen.kt:70`).
5. `GameService` cross-process notification Quit fallback (`AndroidManifest.xml:66`, `GameService.kt:34-38`, `GameActivity.kt:56-64`).
6. Cross-process `Settings.setDriverOptions()` sync `commit = true` (`Settings.kt:39`).

## Milestones & Log
- [x] Phase 0 (2026-12-18) · [x] Phase 1 (`50246881709`) · [x] Phase 2 (`50346738289` + `50527419979`, 4-GPU verified) · [x] Phase 3A (`0079cd8`, app shell/storage/audio/JNI built)
- [ ] Phase 2B: Graphics Backend Hardening & Phase 0–2 Verification (active — aware of Phase 3 head `0079cd8`)
- [ ] Phase 3B: Android App Shell Final Fixes & Multi-Device Verification
- [ ] Phase 4: Playable Controls, Input & Lifecycle Polish · [ ] Phase 5: Final Audit, Thermal Endurance & Release
- 2026-12-23: Full kit audit & hardening — updated `AGENTS.md` (28L, F->P adversarial audit gate + why clauses), `pack.sh` (line caps & dirty-doc guard), `run.sh` (fd leak fix), `KNOWLEDGE.md` (retired 6 live-code contradictions), `native-ci.yml` (strict UBSan on `test_sdl3_bridge`), and split pre-Phase-4 work into Phase 2B -> Phase 3B.
