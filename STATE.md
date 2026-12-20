# STATE.md — factorio-android
Active Phase: Phase 3 — Android App Shell, Storage & Audio (HARD STOP: do NOT start Phase 4 until every Phase 0–3 bug is audited, fixed, and hardware-verified)
Next: Run live G57 audit (`shared_prefs`, `libvulkan_panfrost.so` compiled debug flags, `/proc/$GPID/environ`, and `debuggerd -b` + `/proc/$GPID/task/*/comm` + `logcat --pid` on hung LTW Exit), inspect Ahmedoope's logs if received, then batch all verified Phase 3 fixes into one clean CI commit and run full multi-device Phase 0–3 verification.
Stop When: Every verified Phase 0–3 bug is fixed (LTW Exit hang + Notification Quit, `astcCache` clobber, `POST_NOTIFICATIONS` timing, `Wayland`/`X11` video driver guard, `540p`–`720p` UI scale, PanVK/Ahmedoope artifacts diagnosed or worked around), CI (`native-ci.yml`, `graphics-backends.yml`, `android-apk-ci.yml`) is green on `main`, and live tests pass across OnePlus 12, OnePlus 12R, and Mali-G57 (plus community Mali-G615 / Xclipse where available).

## Setup, Targets & Pins
- **Repo:** `~/factorio-android` (Trunk-Based `main`) = `https://github.com/cozmicat123/factorio-android`
- **Pack / ROM:** `/sdcard/Download/pack-factorio-android.txt` (`./pack.sh`, excludes `KNOWLEDGE.md`); deep verified reference in `KNOWLEDGE.md` (read on demand).
- **Dev & Test Hardware:** Primary: OnePlus 12 (`CPH2573`, Adreno 750, YAAP Android 17 `SDK 37`, unrooted Termux-only, `/dev/kgsl-3d0`, 27W TEC cooler). Secondary owned: OnePlus 12R (Adreno 740), Lava Blaze 2 5G (`LXX507`, Mali-G57 MC2 `v9`, 6 GB RAM, `1208×540` @ 90 Hz, wireless ADB via `wadb peer` + `com.tpn.adbautoenable`). Community testers: POCO X6 Pro (Dark, Mali-G615 MC6 `v10`), Galaxy S22 Ultra (JimVulkan, Xclipse 920), Ahmedoope (pending device/backend/logs).
- **Pinned Submodules:** `BionicExtras` (`2e8a3741`), `mimalloc` v3.7.2 (`d152301e`, `MI_OPT_ARCH=OFF`), `mojoexec` (`52e770a6`), `MojoSDL` (`b997051f`), `astc-encoder` v5.7.1 (`0affb51a`).
- **Pinned Graphics Sources:** Mesa `26.3.2` (`a517285df2`), `MojoLauncher/LTW` (`0d2adfb90f`), `KhronosGroup/Vulkan-ExtensionLayer` (`vulkan-sdk-1.4.370.0`).
- **Verified Reference Custom Vulkan Drivers:** Turnip `Banners-AIO v27.0.0`, Qualcomm `v886.6` (`vulkan.adr886.so`), `JimVulkan/mali-panvk` (`Mesa 27.0.0-devel-f434375`, `libvulkan_panfrost.so`), `JimVulkan/radv-xclipse v1.9.5` (`vulkan.radeon.so`).

## Locked Architecture & CI Invariants (details in KNOWLEDGE.md §4–10)
- **Runtime:** C17 in-process ELF loader (`native/core/`, untouched Factorio PIE + `mrs tpidr_el0` via `TLS_SLOT_APP=2`) + 2-layer Bionic shim + static `mimalloc` + `_exit()` (`nativeExit` in `factorio_jni.c:164–171`).
- **Window / Input / Audio:** `MojoSDL` (`SDL 3.5.0`, `SurfaceView`, NO `TextureView`/ASR) + `libSDL3_bridge.so` (`SDL3_DYNAMIC_API`, `1315` slots); `AAudio` (`SDL_ANDROID_LOW_LATENCY_AUDIO=0`, `SDL_AUDIO_DEVICE_SAMPLE_FRAMES=2048`).
- **Graphics:** `mojoexec` AdrenoTools `.zip` importer (`SDK >= 28`); CI Mesa `26.3.2` (`Zink` + `Freedreno KGSL`); Khronos timeline layer; patched `LTW` (native GLES only; `LTW · ANGLE` removed in `0079cd8`); `libfactorio_gl_layer.so` (ASTC 4x4 disk cache + Low-sprite BC halving + GL 4.1->3.3 clamp); `fa-drivercheck` + `fa-speedtest`.
- **Active CI Workflows (green on `0079cd8`):** `native-ci.yml`, `graphics-backends.yml`, `android-apk-ci.yml` (`lint`, JUnit, 16 KB `zipalign`).

## Open Phase 3 Audit & Bug Ledger (VERIFIED vs. HYPOTHESIS)
### A. Verified in Code (ready to batch once Section B live audits finish)
1. **`POST_NOTIFICATIONS` pops up on exit:** `LauncherActivity.kt:222–233` launches permission right before `startActivity(GameActivity)` without waiting. Fix: prompt once on first app launch (`onCreate` + persisted `notifPrompted` flag).
2. **`Preferred video driver -> Wayland / X11` bricks startup:** `FactorioConfig.kt` does not reset `linux-preferred-video-driver=auto` and `BackendPlanner.kt` leaves `SDL_VIDEO_DRIVER` unset. Fix: force both on every launch.
3. **Main Menu clipping at `540p`–`720p`:** `FactorioConfig.kt:129–132` hardcodes `custom-proportional-ui-scale=1.25`. Fix: scale default UI scale based on render height (e.g., `1.0` below `720px`).
4. **`astcCache` clobbered to `false` on non-BC GPUs:** `DriverProbe.kt:263` sets `astcCache = !hasNativeBc` (`false` when PanVK is recommended) and `SettingsScreen.kt:70` overwrites `settings.astcCache`, leaving LTW uncompressed (`1100 MB`) if switched back later. Fix: do not overwrite `settings.astcCache` to `false` when recommending a BC-capable backend.
5. **Notification Quit on wedged `:game`:** `GameService.kt:34–38` dismisses notification and broadcasts `BROADCAST_QUIT` inside `:game` (`AndroidManifest.xml:66`); `GameActivity.kt:56–64` calls `SDLActivity.nativeSendQuit()` + 4 s `decorView.postDelayed`. Fix: move `GameService` to main process with reliable cross-process kill fallback.
6. **Cross-process prefs durability:** `Settings.setDriverOptions()` (`Settings.kt:39`) uses async `apply()`; flush synchronously (`commit = true`) for `:game` reads.

### B. Unverified / Needs Live Hardware or Log Audit First
1. **Mali-G57 `LTW` Exit hang:** `factorio-current.log` stops at `Quitting: user-quit.` (never reaches `Goodbye`); `gl_layer.c` has no destructor/atexit and `astc=false` ruled out ASTC workers. **Need:** live G57 `debuggerd -b`, `/proc/$GPID/task/*/comm`, `logcat --pid` while hung.
2. **Mali-G57 `PanVK` flashing horizontal black strips:** Captured on external camera (`24951`–`24957`); vanishes during screenrecording; unaffected by Disable HW overlays or `PANVK_DEBUG=noafbc`/`sync`. **Need:** live G57 `/proc/$GPID/environ` + `libvulkan_panfrost.so` string scan + test `60 Hz` vs `90 Hz` and `ZINK_DEBUG=sync`.
3. **Ahmedoope's blocky 1×1 terrain/water transitions:** Confirmed in screenshots (`24837`–`24841`); absent on Mali-G57. **Need:** his device/GPU, backend, and `Logs -> Factorio` + `Logs -> Launcher`.
4. **Hardware test matrix remaining:** OnePlus 12 (Adreno 750), OnePlus 12R (Adreno 740 UBWC), Mali-G57 (LTW+ASTC & PanVK), POCO X6 Pro (Mali-G615), Galaxy S22 Ultra (Xclipse 920).

## Milestones & Log
- [x] Phase 0 (2026-12-18) · [x] Phase 1 (`50246881709`) · [x] Phase 2 (`50346738289` + `50527419979`, 4-GPU verified)
- [ ] Phase 3: Android App Shell, Storage & Audio (final audit & fix pass — code head `0079cd8`)
- [ ] Phase 4: Playable Controls, Input & Lifecycle Polish · [ ] Phase 5: Final Audit, Thermal Endurance & Release
- 2026-12-20: Phase 3 shell + fixes (`0079cd8`, CI green); verified G57 `LTW` (`4.2 ms`) & `PanVK` (`4.1 ms`) checks + Factorio `2.1.25` boot; audited remaining Phase 3 bugs into Section A (verified) & Section B (pending live G57/Ahmedoope data).
