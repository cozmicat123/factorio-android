# STATE.md — factorio-android
Active Phase: Phase 2B — Graphics Backend Hardening & Phase 0–2 Verification (code head `51e202d`; HARD STOP before Phase 3B)
Next: (1) Audit actual BC formats requested by Factorio 2.1.25 arm64 (`BC1`/`BC3`/`BC4`/`BC5`/`BC7`) before any Vulkan BC1–3 / BC4->`EAC_R11` wrapper work; (2) fix two minor OP12 findings (`drv_check_custom:<id>` saving empty `"renderer":""` in `factorio_android.xml`; check why `lowVramApplied=true` tripped on 16 GB RAM); (3) design/wire generic external Bionic OpenGL/EGL `.zip` loader (supports Gallium Mesa bundles like `Panfrost`/`RadeonSI`/newer `Freedreno` or standalone Bionic `MobileGlues` without bloating base APK); (4) when Mali-G57 is in hand: live `LTW` Exit hang trace (`debuggerd -b` + thread `comm` + `logcat --pid`), `astc=true` vs `false` check, test `zenithblue` PanVK `v26.3.1` (`jm-v9 024` + `PANVK_BC_MODE=exact`), and decide Mali `LTW` fix vs optional Bionic `MobileGlues` `.zip` + optional zero-service Android 14–16 `BOOT_COMPLETED` `wadb` helper APK.
Stop When: Every Phase 0–2 graphics/runtime defect is root-caused and verified fail-to-pass, CI (`native-ci.yml`, `graphics-backends.yml`, `android-apk-ci.yml`) is green on `main`, and hardware checks pass across OnePlus 12, OnePlus 12R, and Mali-G57 (plus Mali-G615 / Xclipse where available) — then advance to Phase 3B (App Shell).

## Setup, Targets & Pins
- **Repo:** `~/factorio-android` (Trunk-Based `main`, code head `51e202d`) = `https://github.com/cozmicat123/factorio-android`
- **Pack / ROM:** `/sdcard/Download/pack-factorio-android.txt` (`./pack.sh`, excludes `KNOWLEDGE.md`).
- **KNOWLEDGE.md Index (read on demand):** `§1` Maintainer/Target · `§2` Factorio arm64 ELF · `§3` glibc->Bionic ABI · `§4` Upstream Graphics · `§5` PocketFoundry 110-release Pitfalls · `§6` Phase 1 Loader/CI · `§7` Phase 2A–2B Mesa/LTW/Timeline · `§8` Phase 2C UX/Surface · `§9` Phase 2D Mesa 26.3 Zink Gating · `§10` Phase 2E 4-GPU Benchmarks · `§11` Phase 3A App Shell/JNI.
- **Hardware & Tooling:** OnePlus 12 (`CPH2573`, Adreno 750, YAAP Android 17 `SDK 37`, `/dev/kgsl-3d0`, 27W TEC), OnePlus 12R (Adreno 740), Lava Blaze 2 5G (`LXX507`, Mali-G57 MC2 `v9`, 6 GB RAM, `1208x540` @ 90 Hz, `wadb peer`). Testers: POCO X6 Pro (Dark, Mali-G615), Galaxy S22 Ultra (JimVulkan, Xclipse 920), Ahmedoope (Mali-G615, 12 GB). Zero-daemon `wadb` v2 installed in Termux (auto-promotes to `tcpip 5555`; verified `MANAGE_DEBUGGING` is `signature|privileged` on SDK 37 so unrooted boot helper APK only applies to Android 14–16).
- **Submodules & Sources:** `BionicExtras` (`2e8a3741`), `mimalloc` v3.7.2 (`d152301e`, `MI_OPT_ARCH=OFF`), `mojoexec` (`52e770a6`), `MojoSDL` (`b997051f`), `astc-encoder` v5.7.1 (`0affb51a`); Mesa `26.3.2` (`a517285df2`, 10 patches incl. `05-freedreno-kgsl-wait-timeout-ms.patch`), `MojoLauncher/LTW` (`0d2adfb90f`), Khronos timeline layer (`vulkan-sdk-1.4.370.0`).
- **Reference Custom Vulkan Drivers:** Turnip `Banners-AIO v27.0.0`, Qualcomm `v886.6`, `zenithblue-oss/panvk-kbase-android` `v26.3.1` (staged `.cache/p2b-panvk-26.3.1/`, passes `gpu_gating.c`), `JimVulkan/mali-panvk`, `JimVulkan/radv-xclipse v1.9.5`.

## Locked Architecture & CI Invariants (details in KNOWLEDGE.md §4–10)
- **Runtime:** C17 ELF loader (`native/core/`, untouched Factorio PIE, `TLS_SLOT_APP=2`) + 2-layer Bionic shim + static `mimalloc` + `_exit()` (`nativeExit`). Phase 0–1 live gate VERIFIED (`factorio-cli --version` on `2.1.23`, `test_gl_layer` passing).
- **Window / Input / Audio:** `MojoSDL` (`SDL 3.5.0`, `SurfaceView`, no `TextureView`/ASR) + `libSDL3_bridge.so` (`1315` slots); `AAudio` (`SDL_ANDROID_LOW_LATENCY_AUDIO=0`, `SDL_AUDIO_DEVICE_SAMPLE_FRAMES=2048`).
- **Graphics:** Built-in `LTW` (native GLES) + Mesa `26.3.2` (`Zink` + `Freedreno KGSL`) + Khronos timeline layer + `libfactorio_gl_layer.so` (ASTC 4x4 cache + Low-sprite BC halving; bypassed on Adreno `LTW` when `!low && !astc`) + `mojoexec` AdrenoTools `.zip` importer + `fa-drivercheck` / `fa-speedtest` (adaptive chunked double-buffered fences).
- **CI Workflows (all 3 green on `51e202d`):** `native-ci.yml` (`51249256085`), `graphics-backends.yml` (`51249256120`), `android-apk-ci.yml` (`51249256148`).

## Phase 2B Audit & Hardening Ledger (VERIFIED vs. OPEN)
1. **OP12 / Adreno 750 (`51e202d` — VERIFIED):** Fixed `kgsl_pipe_wait` ns->ms timeout bug via `patches/mesa/05-freedreno-kgsl-wait-timeout-ms.patch` (fail-to-pass witness: `glClientWaitSync(10ms)` went from `46.5ms CONDITION_SATISFIED` to `9.3ms TIMEOUT_EXPIRED`); fixed offscreen KGSL `fa-speedtest` 3.5x stall via chunked fences (`1.78` -> `0.48 ms/f`); verified Adreno `LTW` stubs `glCopyImageSubData` (`copies=0`, keep `Compression.GPU` off) and bypassed no-op `gl_layer` on `LTW` when `!low && !astc`. Live Factorio `2.1.25` Steam arm64 passed clean exit 0 on `freedreno-kgsl` (`0.8 ms/f` @ `2376x1080`), `ltw-native` (`0.7 ms/f`), and `zink-custom` (`Banners-AIO 1223-r2`, `0.9 ms/f`).
2. **OP12 minor follow-ups (OPEN, code-only):** `drv_check_custom:<id>` stored `"renderer":""` in `factorio_android.xml`; check why `lowVramApplied=true` was recorded on 16 GB RAM; verify actual BC formats Factorio `2.1.25` uses before considering any Vulkan BC1–3 / BC4->`EAC_R11` wrapper.
3. **External Native OpenGL/EGL `.zip` Loader (OPEN, code-only):** Keep `LTW` + `Mesa (Zink+Freedreno)` built-in; add one generic runtime-swapped Bionic `.zip` loader for external Gallium Mesa (`Panfrost` once Valhall lands, `RadeonSI`, newer `Freedreno`) or standalone Bionic `MobileGlues` (if Mali needs it).
4. **Mali-G57 `PanVK` flashing horizontal black strips (OPEN — needs G57):** JimVulkan confirmed his PanVK port is still buggy on JM Mali GPUs; test `zenithblue` `v26.3.1` (`jm-v9 024` + `PANVK_BC_MODE=exact`) + PocketFoundry `panvk-kbase-26.json` env vars on G57.
5. **Mali-G57 `LTW` Exit hang & G615 `astc=true` (OPEN — needs G57):** Capture `debuggerd -b`, thread `comm`, and `logcat --pid` on G57 `LTW` exit hang; test `astc=true` on G57 `ltw-native`; fix `LTW` on Mali or fall back to optional downloadable Bionic `MobileGlues` `.zip`.

## Queued for Phase 3B (App Shell — do NOT work on these in Phase 2B)
1. `POST_NOTIFICATIONS` timing (`LauncherActivity.kt:222-233` -> first-launch `onCreate` w/ persisted flag).
2. `Preferred video driver -> Wayland/X11` guard (`FactorioConfig.kt` + `SDL_VIDEO_DRIVER=android` in `BackendPlanner.kt`).
3. Main Menu `540p`-`720p` UI clipping (`FactorioConfig.kt:129-132` hardcoded `1.25` scale).
4. `astcCache` clobbered to `false` (`DriverProbe.kt:263` + `SettingsScreen.kt:70`).
5. `GameService` cross-process notification Quit fallback (`AndroidManifest.xml:66`, `GameService.kt:34-38`, `GameActivity.kt:56-64`).
6. Cross-process `Settings.setDriverOptions()` sync `commit = true` (`Settings.kt:39`).

## Milestones & Log
- [x] Phase 0 · [x] Phase 1 (`50246881709`) · [x] Phase 2 (`50346738289` + `50527419979`) · [x] Phase 3A (`0079cd8`)
- [ ] Phase 2B: Graphics Backend Hardening & Phase 0–2 Verification (active — OP12 verified on `51e202d`, Mali-G57 + BC/external-GL loader pending)
- [ ] Phase 3B: Android App Shell Final Fixes & Multi-Device Verification · [ ] Phase 4: Controls & Lifecycle · [ ] Phase 5: Final Audit & Release
- 2026-12-23 (`51e202d`): Closed Phase 0–1 live gate, fixed KGSL wait timeout units + chunked `speedtest.c` + Adreno `LTW` `gl_layer` bypass, verified live on OnePlus 12 (`2.1.25`), installed zero-daemon `wadb` v2.
