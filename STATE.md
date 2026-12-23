# STATE.md — factorio-android
Active Phase: Phase 2B — Graphics Backend Hardening & Phase 0–2 Verification (head `51e202d`; HARD STOP before Phase 3B)
Next: (1) Audit Factorio `2.1.25` exact compressed texture formats (BC1/BC3/BC4/etc.) before any Mali/Xclipse BC4->EAC_R11 transcode work; (2) fix two small OP12 findings (`drv_check_custom` empty `renderer` field, `lowVramApplied=true` on 16 GB RAM) and evaluate a generic external Bionic Mesa/GL `.zip` loader (ready for Valhall Panfrost / newer Freedreno / conditional MobileGlues); (3) when Mali-G57 is in hand, run live `LTW` Exit hang trace (`debuggerd -b` + thread `comm` + `logcat --pid`), `astc=true` vs `false` check, and `zenithblue` PanVK `v26.3.1` (`PANVK_BC_MODE=exact`) test.
Stop When: Every Phase 0–2 graphics/runtime defect uncovered in Phase 3 is root-caused, fixed or cleanly scoped, CI (`native-ci.yml`, `graphics-backends.yml`, `android-apk-ci.yml`) is green on `main`, and hardware checks pass across OnePlus 12, OnePlus 12R, and Mali-G57 (plus Mali-G615 / Xclipse where available) — then advance to Phase 3B (App Shell).

## Setup, Targets & Pins
- **Repo:** `~/factorio-android` (Trunk-Based `main`, code head `51e202d`) = `https://github.com/cozmicat123/factorio-android`
- **Pack / ROM:** `/sdcard/Download/pack-factorio-android.txt` (`./pack.sh`, excludes `KNOWLEDGE.md`).
- **KNOWLEDGE.md Index (read on demand):** `§1` Maintainer/Target · `§2` Factorio arm64 ELF · `§3` glibc->Bionic ABI · `§4` Upstream Graphics · `§5` PocketFoundry 110-release Pitfalls · `§6` Phase 1 Loader/CI · `§7` Phase 2A–2B Mesa/LTW/Timeline · `§8` Phase 2C UX/Surface · `§9` Phase 2D Mesa 26.3 Zink Gating · `§10` Phase 2E 4-GPU Benchmarks · `§11` Phase 3A App Shell/JNI.
- **Hardware:** OnePlus 12 (`CPH2573`, Adreno 750, YAAP Android 17 `SDK 37`, `/dev/kgsl-3d0`, 27W TEC), OnePlus 12R (Adreno 740), Lava Blaze 2 5G (`LXX507`, Mali-G57 MC2 `v9`, 6 GB RAM, `1208x540` @ 90 Hz, `wadb peer`). Testers: POCO X6 Pro (Dark, Mali-G615), Galaxy S22 Ultra (JimVulkan, Xclipse 920), Ahmedoope (Mali-G615, 12 GB).
- **Tooling:** `wadb` v2 (zero-daemon CLI in `$PREFIX/bin/wadb`, auto-promotes to `tcpip 5555`). Verified `MANAGE_DEBUGGING` is `signature|privileged` on YAAP SDK 37 (no unrooted boot helper on OP12; optional zero-service boot helper only applies to Android 14–16 like G57).
- **Submodules & Sources:** `BionicExtras` (`2e8a3741`), `mimalloc` v3.7.2 (`d152301e`, `MI_OPT_ARCH=OFF`), `mojoexec` (`52e770a6`), `MojoSDL` (`b997051f`), `astc-encoder` v5.7.1 (`0affb51a`); Mesa `26.3.2` (`a517285df2`, + `05-freedreno-kgsl-wait-timeout-ms.patch`), `MojoLauncher/LTW` (`0d2adfb90f`), Khronos timeline layer (`vulkan-sdk-1.4.370.0`).
- **Reference Custom Vulkan Drivers:** Turnip `Banners-AIO v27.0.0`, Qualcomm `v886.6` (`vulkan.adr886.so`), `zenithblue-oss/panvk-kbase-android` `v26.3.1` (`Mesa-PanVK-Android-v26.3.1-795ca7ff-adrenotools.zip`), `JimVulkan/mali-panvk`, `JimVulkan/radv-xclipse v1.9.5` (`vulkan.radeon.so`), `JimVulkan/mesa-unified-drivers` (Panfrost Bifrost; Valhall pending).

## Locked Architecture & CI Invariants (details in KNOWLEDGE.md §4–10)
- **Runtime:** C17 ELF loader (`native/core/`, untouched Factorio PIE, `TLS_SLOT_APP=2`) + 2-layer Bionic shim + static `mimalloc` + `_exit()` (`nativeExit` in `factorio_jni.c:164-171`).
- **Window / Input / Audio:** `MojoSDL` (`SDL 3.5.0`, `SurfaceView`, no `TextureView`/ASR) + `libSDL3_bridge.so` (`SDL3_DYNAMIC_API`, `1315` slots); `AAudio` (`SDL_ANDROID_LOW_LATENCY_AUDIO=0`, `SDL_AUDIO_DEVICE_SAMPLE_FRAMES=2048`).
- **Graphics:** `mojoexec` AdrenoTools `.zip` importer (`SDK >= 28`); CI Mesa `26.3.2` (`Zink` + `Freedreno KGSL`); Khronos timeline layer; patched `LTW` (7 patches, native GLES only); `libfactorio_gl_layer.so` (ASTC 4x4 cache + Low-sprite BC halving; bypassed on Adreno `LTW` when `!low && !astc`); `fa-drivercheck` + `fa-speedtest` (adaptive chunked double-buffered fences).
- **CI Workflows (green on `51e202d`):** `native-ci.yml`, `graphics-backends.yml`, `android-apk-ci.yml` (`lint`, JUnit, 16 KB `zipalign`).

## Phase 2B Audit & Hardening Ledger (VERIFIED vs. HYPOTHESIS)
1. **Phase 0–1 Gate (VERIFIED — CLOSED):** `factorio-cli --version` live on `2.1.23`, `test_gl_layer` (ASTC + version shim + `--half`) passing, all 3 CI workflows green on `51e202d`.
2. **OnePlus 12 / Adreno 750 (`51e202d`, VERIFIED):**
   - `patches/mesa/05-freedreno-kgsl-wait-timeout-ms.patch` fixed `kgsl_pipe_wait` ns->ms bug (fail-to-pass witness: `glClientWaitSync(10ms)` went `46.5ms CONDITION_SATISFIED` -> `9.3ms TIMEOUT_EXPIRED`).
   - `speedtest.c` adaptive chunked fences fixed KGSL offscreen stall (`1.78` -> `0.48 ms/f` at `1782x810`).
   - `BackendPlanner.kt:161` bypassed no-op `gl_layer` on Adreno `LTW` when `!low && !astc`; `Compression.GPU` stays disabled on `LTW` (`glCopyImageSubData` stubbed, `copies=0`).
   - Live Factorio `2.1.25` (Steam arm64) verified clean `exit 0` on `Freedreno KGSL` (`0.8 ms/f`), `Turnip Banners-AIO` (`0.9 ms/f`), and `LTW` (`0.7 ms/f`) at `2376x1080` with zero ART/CheckJNI/native crashes.
   - Minor non-blocking follow-ups: `drv_check_custom` saved `"renderer":""` in prefs; `lowVramApplied=true` set on 16 GB RAM.
3. **Mali-G57 `PanVK` flashing horizontal black strips (UNVERIFIED — BLOCKED ON G57):** Seen on JimVulkan `Mesa 27.0.0-devel` (JimVulkan noted JM Mali is still buggy). **Audit:** test `zenithblue` `v26.3.1` (`jm-v9 024` cache-clean fix + `PANVK_BC_MODE=exact`) + PocketFoundry `panvk-kbase-26.json` env vars.
4. **Mali-G57 `LTW` Exit hang (UNVERIFIED — BLOCKED ON G57):** Stops at `Quitting: user-quit.` on `ltw-native` (`astc=false`). **Audit:** live G57 `debuggerd -b`, thread `comm`, `logcat --pid`, plus `astc=true` check.
5. **Mali GLES & External Native GL/Mesa Policy (OPEN):** Keep `LTW` + `Mesa (Zink + Freedreno)` built-in; keep `Turnip`/`PanVK`/`RADV` as downloadable Vulkan ICD zips; evaluate one generic downloadable/importable Bionic OpenGL/EGL `.zip` loader for `Panfrost` (once Valhall lands), newer `Freedreno`, or conditional Bionic `MobileGlues` (only if Mali `LTW` hits a hard wall).
6. **Factorio BC Format Usage (UNVERIFIED):** Verify exact `GL_COMPRESSED_*` formats Factorio `2.1.25` uploads (BC1/BC3/BC4/etc.) before considering any BC4->`EAC_R11` wrapper on BC1–3-only GPUs.

## Queued for Phase 3B (App Shell — do NOT work on these in Phase 2B)
1. `POST_NOTIFICATIONS` timing (`LauncherActivity.kt:222-233` -> first-launch `onCreate` w/ persisted flag).
2. `Preferred video driver -> Wayland/X11` guard (`FactorioConfig.kt` + `SDL_VIDEO_DRIVER=android` in `BackendPlanner.kt`).
3. Main Menu `540p`-`720p` UI clipping (`FactorioConfig.kt:129-132` hardcoded `1.25` scale).
4. `astcCache` clobbered to `false` (`DriverProbe.kt:263` + `SettingsScreen.kt:70`).
5. `GameService` cross-process notification Quit fallback (`AndroidManifest.xml:66`, `GameService.kt:34-38`, `GameActivity.kt:56-64`).
6. Cross-process `Settings.setDriverOptions()` sync `commit = true` (`Settings.kt:39`).

## Milestones & Log
- [x] Phase 0 (2026-12-18) · [x] Phase 1 (`50246881709`) · [x] Phase 2 (`50346738289` + `50527419979`, 4-GPU verified) · [x] Phase 3A (`0079cd8`, app shell/storage/audio/JNI built)
- [ ] Phase 2B: Graphics Backend Hardening & Phase 0–2 Verification (active — OP12 verified on `51e202d`, Mali-G57 + BC/external-Mesa items open)
- [ ] Phase 3B: Android App Shell Final Fixes & Multi-Device Verification
- [ ] Phase 4: Playable Controls, Input & Lifecycle Polish · [ ] Phase 5: Final Audit, Thermal Endurance & Release
- 2026-12-23: Landed `51e202d` (KGSL ns->ms wait fix, chunked speedtest fences, Adreno LTW `gl_layer` bypass), closed Phase 0–1 gate, verified live Factorio `2.1.25` on OP12 across KGSL/Turnip/LTW, and shipped `wadb` v2.
