# STATE.md — factorio-android
Active Phase: Phase 3 — Android App Shell, Storage & Audio (HARD STOP: do NOT start Phase 4 in this chat)
Next: Audit reusable `MojoLauncher` (`v3_openjdk`) Java/UI utilities + choose exact flat utilitarian Android View style with owner, scaffold lean Java 17 Gradle Android app (`minSdk 29`, no Compose/Material 3 bloat, no `android:isGame`, 16 KB `zipalign`), wire `getFilesDir()` + multithreaded native `liblzma` `.tar.xz` unpack + `DocumentsProvider` + Foreground Service + `MojoSDL` (`SurfaceView`, `AAudio` `LOW_LATENCY=0`) + `libSDL3_bridge.so`, and boot live on-screen Factorio on OnePlus 12.
Stop When: Clean Java 17 Gradle APK builds in CI (`setup-gradle`, `./gradlew lint`, JUnit tests, 16 KB `zipalign -c -P 16`), imports/unpacks Linux `arm64` Factorio `.tar.xz` into `getFilesDir()` with `DocumentsProvider` access, runs live on-screen Factorio (video + `AAudio` sound, no `android:isGame`, 2-crash Safe Mode sentinel) on OnePlus 12, and all CI workflows are green on `main`.

## Setup, Targets & Pins
- **Repo:** `~/factorio-android` (Trunk-Based `main`; short branches only when needed; Git tags for releases) = `https://github.com/cozmicat123/factorio-android`
- **Pack / ROM:** `/sdcard/Download/pack-factorio-android.txt` (`./pack.sh`, excludes `KNOWLEDGE.md`); deep verified reference in `KNOWLEDGE.md` (read on demand).
- **Dev & Test Hardware:** Primary: OnePlus 12 (`CPH2573`, Adreno 750, YAAP Android 17 `SDK 37`, unrooted Termux-only, `/dev/kgsl-3d0`, 27W TEC cooler). Verified test GPUs: Lava Blaze 2 5G (Mali-G57 MC2 `v9`), POCO X6 Pro (`2311DRK48G`, Mali-G615 MC6 `v10`), Galaxy S22 Ultra (`SM-S908B`, Xclipse 920).
- **Local test assets (untracked):** Full Linux `arm64` Factorio `.tar.xz` in `~/storage/downloads/`; built Phase 2 `.so`/bin artifacts in `.cache/p2-built/`; upstream snapshots in `.cache/upstream-ref/`.
- **Project target:** Public — unrooted Android `arm64-v8a` (`minSdk 29`), Adreno + Mali + PowerVR + Xclipse, zero `proot`/X11/`libhybris`, zero telemetry.
- **Pinned Submodules:** `BionicExtras` (`2e8a3741`), `mimalloc` v3.7.2 (`d152301e`, `MI_OPT_ARCH=OFF`), `mojoexec` (`52e770a6`), `MojoSDL` (`b997051f`), `astc-encoder` v5.7.1 (`0affb51a`).
- **Pinned Graphics Sources (Step 2B):** Mesa `26.3.2` (`a517285df2`), `MojoLauncher/LTW` (`0d2adfb90f`), `KhronosGroup/Vulkan-ExtensionLayer` (`vulkan-sdk-1.4.370.0`).
- **Verified Reference Custom Vulkan Drivers:** Turnip `Banners-AIO v27.0.0`, Qualcomm `v886.6` (`vulkan.adr886.so`), `JimVulkan/mali-panvk v1.7.0 r11` (`libvulkan_panfrost.so`), `JimVulkan/radv-xclipse v1.9.5` (`vulkan.radeon.so`).

## Locked Architecture, Provisional Defaults & CI Invariants (details in KNOWLEDGE.md §4–10)
- **Runtime (Option A):** C17 in-process ELF loader (`native/core/`, untouched Factorio PIE + `mrs tpidr_el0` via `TLS_SLOT_APP=2`) + 2-layer Bionic shim (`BionicExtras` + Layer 2 ABI overrides + API-29 fallbacks + offline Steamworks stubs + static `mimalloc` baseline `arm64-v8a` w/ NDK `-moutline-atomics`) + `_exit()` on game end (also avoids proprietary Vulkan blob `FINI_ARRAY` teardown crashes like QCOM `vkbhidlbase.so`). Zero C++ offset hooks.
- **Window / Input / Audio:** `MojoSDL` (`SDL 3.5.0`, native `SurfaceView` — NO `TextureView`/ASR) + `libSDL3_bridge.so` (`SDL_DYNAPI_entry` via `SDL3_DYNAMIC_API`, `1315` slots); `AAudio` (`SDL_ANDROID_LOW_LATENCY_AUDIO=0`).
- **Graphics (`RenderBackend`):** `mojoexec` unified AdrenoTools `.zip` importer (`SDK >= 28`: Turnip, QCOM + `qgl_config.txt`, PanVK, RADV); CI Mesa `26.3.2` (`Zink` + `Freedreno KGSL`, no `llvmpipe`, no Mojo `"Denuvo"`, static `libdrm`); patched Khronos timeline layer; patched `LTW` (7 Factorio patches + ANGLE toggle); standalone `libfactorio_gl_layer.so` (ASTC 4x4 disk-cached shim + Low-sprite halving + GL 4.1->3.3 clamp); automated driver self-check. Excluded: `MobileGlues`, Legacy Zink (23.0.4), `leegao/bcn_layer`, `Pipetto-crypto`, `llvmpipe`.
- **Provisional Backend Defaults (lock final defaults after live on-screen Factorio benchmarks in Phase 3/5):**
  - **Adreno (`/dev/kgsl-3d0`):** `Freedreno KGSL` out-of-the-box (`Zink + Turnip/QCOM v886.6+` when custom `.zip` imported; `Patched LTW Native GLES` fallback; `ANGLE` optional only since QCOM ANGLE drops S3TC).
  - **Mali / Xclipse / PowerVR:** `Patched LTW Native GLES` + `gl_layer` ASTC 4x4 cache out-of-the-box (works without S3TC/custom driver; hide redundant ANGLE toggle when renderer already starts with `ANGLE (` as on Xclipse); `Zink + PanVK` (Mali) / `Zink + RADV` (Xclipse) opt-in full-BCn Vulkan 1.4 custom drivers; `Zink System` auto-gated by `fa_zink_check_vk_caps()`.
- **UX Gating, Storage, Controls & Languages:** Hybrid PocketFoundry gameplay/memory options + MojoLauncher native driver/resolution plumbing. Flat, sharp, utilitarian Android Views (zero Material 3 bloat, zero neon/glowing colors, zero flashy animations; exact style chosen at Phase 3 start). 2-crash boot-sentinel Safe Mode; Foreground Service; `finishAndRemoveTask()` clean restart; NO `android:isGame`. `getFilesDir()` + `DocumentsProvider` + optional `MANAGE_EXTERNAL_STORAGE` + multithreaded `liblzma`; **C17** native (minimal C++17 for `astcenc`) + **Java 17** (`coreLibraryDesugaring` OFF, `minSdk 29`, R8).
- **CI & Testing (`.github/workflows/native-ci.yml` + `graphics-backends.yml`, `concurrency`):**
  - **Active & Green:** `Native Android ARM64 CI` (`50527419979` on `906212a`: `bash -n`, `shellcheck`, YAML/secret/binary guards, `-Werror`, NDK `clang-tidy --warnings-as-errors=*`, host ASan+UBSan `test_sdl3_bridge` + `test_gl_layer` + `test_gpu_gating`, strict `DT_NEEDED`/16 KB/NX/symbol audits, uploads `native-android-arm64`) and `Graphics Backends Android ARM64 CI` (`50346738289`: `ccache` + SHA-keyed cache for Mesa `26.3.2`, timeline layer, patched `LTW`, plus ELF/anti-Denuvo audits).
  - **Phase 3 CI Addition:** `gradle/actions/setup-gradle`, `./gradlew lint`, JUnit tests, and `zipalign -c -P 16`.

## File Map (compact)
- `AGENTS.md` / `STATE.md` / `KNOWLEDGE.md`: Rules (upstream-first w/ `diff -u`), rolling RAM (packed), deep ROM (not packed).
- `CMakeLists.txt` / `.github/workflows/{native-ci,graphics-backends}.yml`: Top-level CMake + native & graphics CI.
- `native/core/`, `native/sdl_bridge/`, `native/gl_layer/`, `native/graphics/`, `native/tests/`: C17 ELF loader, 2-layer Bionic shim + API-29/Steam stubs, `SDL3_bridge`, `libfactorio_gl_layer.so`, `gpu_gating` + `fa-drivercheck`/`fa-speedtest`, ASan+UBSan tests.
- `patches/{mesa,ltw,timeline}/` & `scripts/graphics/`: 19 `--fuzz=0` patches (9 Mesa, 7 LTW, 3 timeline) + upstream-adapted NDK build scripts.
- `third_party/`: Pinned unmodified submodules (`BionicExtras`, `mimalloc`, `mojoexec`, `MojoSDL`, `astc-encoder`).
- `pack.sh` / `run.sh`: Handoff packer and auto-cleaning, auto-chunking Termux runner.

## Decision Log & Dead Ends (do not retry failed paths)
| Decision | Why (with evidence) | Dead Ends Ruled Out |
| --- | --- | --- |
| Option A Android-native Bionic + `SDL3_DYNAMIC_API` | Zero X11/glibc/`libhybris` overhead; enables AdrenoTools `.zip`; untouched Factorio binary | `proot`/VM/X11/`libhybris`; on-disk ELF patching; C++ offset hooks |
| `MojoSDL` (`SurfaceView`) + `mojoexec` + `AAudio` (`LOW_LATENCY=0`) | Unified AdrenoTools + `qgl_config.txt` + built-in audio; avoids `TextureView` Vulkan 90° flip | `TextureView`/ASR; custom audio socket bridge; `android:isGame` (halves UPS) |
| CI Mesa `26.3.2` (static `libdrm`, no `llvmpipe`) + timeline + patched `LTW` + `libfactorio_gl_layer.so` | Full source control w/ 5 Factorio Zink + 7 LTW + 3 timeline fixes + ASTC/Low-sprite shim; avoids Mojo `libEGL_mesa.so` trap | Shipping Mojo's `libEGL_mesa.so`; `llvmpipe`; `MobileGlues`; Legacy Zink; `leegao/bcn_layer`; `Pipetto-crypto` |
| Baseline `arm64-v8a` (`MI_OPT_ARCH=OFF`) + NDK `-moutline-atomics` | ARMv8.0 compatibility + runtime LSE atomics on ARMv9.2+; >95% CPU is in Wube's binary | Dual ARMv8/ARMv9 `.so` builds |
| Untouched Mesa `26.3.2` + split Zink Vulkan pre-flight gate | Upstream `26.2+` requires `VK_KHR_maintenance5`; stock QCOM/Mali/Xclipse blobs fail cleanly in `zink-probe` while Turnip/QCOM `v886.6`/PanVK `r11`/RADV `v1.9.5` all pass live | Downgrading Mesa to `26.1.8`; reverting `maint5`; porting `libhybris` compat layer |
| Synthetic `fa-speedtest` = functional + provisional only | Real gameplay shaders flip synthetic rankings (proven in `turnip-audit-a750`); lock final defaults on live Factorio in Phase 3/5 | Treating offscreen `speedtest` FPS as final default verdict |

## Verified Facts (do not re-research)
- Factorio `2.1.23` demo & `2.1.25` headless `space-age` `arm64`: load via `factorio-cli` (`0` unresolved); pass `--version`, `--create`, and 2x 1000-tick `--benchmark` (`0.306`/`0.323 ms`, checksum `2957781511`).
- Phase 2 Artifacts (CI `50346738289` & `50527419979`): `libEGL_mesa.so` (`380K`), `libgallium_dri.so` (`21M`), `libVkLayer_khronos_timeline_semaphore.so` (`323K`), `libltw.so` (`1.6M`), `libfactorio_gl_layer.so` (`467K` Termux / `2.3M` NDK), `libmojoexec.so`, `libSDL3.so`, `libSDL3_bridge.so`, `fa-drivercheck`, `fa-speedtest` — all 16 KB aligned, NX stack, strict `DT_NEEDED` allowlist.
- Step 2E Live 4-GPU Verification (2026-12-19, full numbers in `KNOWLEDGE.md §10`):
  - **OnePlus 12 (Adreno 750):** `Freedreno KGSL` (`MESA_LOADER_DRIVER_OVERRIDE=kgsl`), `Patched LTW` (Native + System ANGLE), `Zink + Turnip v27.0.0`, `Zink + QCOM v886.6`, and `gl_layer` (HALF + ASTC 4x4 `uploads`) all PASS; stock QCOM `0762.43` cleanly gated off on `VK_KHR_maintenance5`.
  - **Lava Blaze 2 5G (Mali-G57 MC2 `v9`):** Stock Vulkan 1.1 cleanly gated off; `Patched LTW` + `gl_layer` ASTC 4x4 `uploads` PASS; `Zink + PanVK v1.7.0 r11` PASS (`Vulkan 1.4`, `BC yes`, `draws=1 comesBack=1 copies=1`).
  - **POCO X6 Pro (Mali-G615 MC6 `v10`):** Stock Vulkan 1.3 cleanly gated off; `Patched LTW` + `gl_layer` ASTC 4x4 `uploads` PASS; `Zink + PanVK v1.7.0 r11` PASS (`Vulkan 1.4`, `BC yes`, zero panic).
  - **Galaxy S22 Ultra (Xclipse 920):** Stock Vulkan 1.3 cleanly gated off; stock GLES confirmed native `ANGLE` + `gl_layer` ASTC 4x4 `uploads` PASS; `Zink + RADV v1.9.5` (`vulkan.radeon.so`) + `gl_layer` HALF PASS (`Vulkan 1.4`, `BC yes`).

## Milestones & Open Items
- [x] Phase 0: Deep Research Gate & Go/No-Go Verdict (GO — 2026-12-18)
- [x] Phase 1: Core Native Loader, Bionic Shim & Headless Smoke (2026-12-18, CI `50246881709`)
- [x] Phase 2: Graphics Backends, AdrenoTools & On-Device Benchmark (2026-12-19, CI `50346738289` + `50527419979`, 4-GPU live verified)
- [ ] Phase 3: Android App Shell, Storage & Audio
- [ ] Phase 4: Playable Controls, Input & Lifecycle Polish
- [ ] Phase 5: Final Audit, Thermal Endurance & Release

## Log
- 2026-12-18: Phase 0 & Phase 1 complete (`50246881709`); Phase 2 Steps 2A (`c2e7619`) & 2B (`7885c33`) complete.
- 2026-12-19: Phase 2 Steps 2C (`9d0bfcd`), 2D (`ad11c1b`), and 2E (`a0c70a9`, `36d594a`, `906212a`, Native CI `50527419979`) complete: added NDK artifact upload, fixed `zink-probe` `mojoexec` preload order, added `_exit()` teardown for custom Vulkan blobs (QCOM `vkbhidlbase.so` `FINI_ARRAY` crash), fixed abbreviated Adreno soname detection (`vulkan.adr886.so`/`vulkan.ad*`), and live-verified all backends across Adreno 750, Mali-G57 `v9`, Mali-G615 `v10`, and Xclipse 920.
