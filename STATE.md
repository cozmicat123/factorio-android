# STATE.md — factorio-android
Active Phase: Phase 2 (Steps 2C–2E) — Graphics Backends, AdrenoTools & On-Device Benchmark (HARD STOP: do NOT start Phase 3 in this chat)
Next: Step 2C — inspect & adapt JulioFerrero/pocket-foundry's upstream GL BCn->ASTC 4x4 / Low-sprite shim (`ARM-software/astc-encoder` 5.7.1 + disk cache) with host ASan/UBSan tests; then Step 2D (`drivercheck`/`speedtest`, GPU-vendor & toggle gating) and Step 2E (on-device benchmark/validation on OnePlus 12 Adreno 750 + Dark's Mali device to lock defaults).
Stop When: All Phase 2 rendering backends (Zink+Turnip/system/PanVK/RADV, Freedreno KGSL, patched LTW+ANGLE, standalone BCn/ASTC/Low-sprite shim), GPU-vendor/toggle gating, and automated driver self-check build cleanly in CI (with ASan/UBSan tests) and complete on-device benchmark/validation on OnePlus 12 with defaults recorded in STATE.md and green CI on main.

## Setup, Targets & Pins
- **Repo:** `~/factorio-android` (Trunk-Based `main`; short branches only when needed; Git tags for releases) = `https://github.com/cozmicat123/factorio-android`
- **Pack / ROM:** `/sdcard/Download/pack-factorio-android.txt` (`./pack.sh`, excludes `KNOWLEDGE.md`); deep verified reference in `KNOWLEDGE.md` (read on demand).
- **Dev machine:** OnePlus 12 (`CPH2573`), YAAP Vanilla Android 17 (`SDK 37`), unrooted Termux-only, `/dev/kgsl-3d0` accessible, 27W TEC cooler; secondary test device: friend's (Dark) Mali phone.
- **Local test assets (untracked):** Full Linux `arm64` Factorio `.tar.xz` in `~/storage/downloads/`; built Step 2B `.so` artifacts in `.cache/p2-built/`; upstream script snapshots in `.cache/upstream-ref/`.
- **Project target:** Public — unrooted Android `arm64-v8a` (`minSdk 29`), Adreno + Mali + PowerVR + Xclipse, zero `proot`/X11/`libhybris`, zero telemetry.
- **Pinned Submodules (Phase 1):** `BionicExtras` (`2e8a3741`), `mimalloc` v3.7.2 (`d152301e`, `MI_OPT_ARCH=OFF`), `mojoexec` (`52e770a6`), `MojoSDL` (`b997051f`). Reference Adreno driver: `Turnip-v27.0.0-20261215-r2-Banners-AIO.zip` (`3ce7068f30`).
- **Pinned Graphics Sources (Step 2B):** Mesa `26.3.2` (`a517285df2`), `MojoLauncher/LTW` (`0d2adfb90f`), `KhronosGroup/Vulkan-ExtensionLayer` (`vulkan-sdk-1.4.370.0`).

## Locked Architecture, UX Gating & CI Invariants (details in KNOWLEDGE.md §4–6)
- **Runtime (Option A):** C17 in-process ELF loader (`native/core/`, untouched Factorio PIE + `mrs tpidr_el0` via `TLS_SLOT_APP=2`) + 2-layer Bionic shim (`BionicExtras` + Layer 2 ABI overrides + API-29 fallbacks + offline Steamworks stubs + static `mimalloc` baseline `arm64-v8a` w/ NDK `-moutline-atomics`) + `_exit()` on game end. Zero C++ offset hooks.
- **Window / Input / Audio:** `MojoSDL` (`SDL 3.5.0`) + `libSDL3_bridge.so` (`SDL_DYNAPI_entry` via `SDL3_DYNAMIC_API`, `1315` slots); `AAudio` (`SDL_ANDROID_LOW_LATENCY_AUDIO=0`).
- **Graphics (`RenderBackend`):** `mojoexec` unified AdrenoTools `.zip` importer (`SDK >= 28`: Turnip, QCOM + `qgl_config.txt`, `mali-panvk`, `radv-xclipse`); CI Mesa `26.3.2` (`Zink` + `Freedreno KGSL`, no `llvmpipe`, no Mojo `"Denuvo"` sabotage, static `libdrm`); patched Khronos timeline-semaphore layer; patched `LTW` (7 Factorio patches + ANGLE toggle); standalone disk-cached GL BCn->ASTC/ETC2/EAC + Low-sprite shim; automated driver self-check. Excluded: `MobileGlues`, Legacy Zink (23.0.4), `leegao/bcn_layer`, `Pipetto-crypto`, `llvmpipe`.
- **UX Gating & Safety (Phases 2–4):** Strict GPU-vendor backend & `.zip` soname gating; first-launch hardware auto-presets (RAM/GPU/BCn/Vulkan -> sprite tier, `low-vram-mode`, BCn shim, default backend); UI+runtime toggle-incompatibility matrix; 2-crash boot-sentinel Safe Mode; Foreground Service (`specialUse`/`dataSync`); `finishAndRemoveTask()` clean restart; NO `android:isGame`.
- **Storage, Controls, UI & Languages:** `getFilesDir()` (raw F2FS/ext4) + `DocumentsProvider` + optional `MANAGE_EXTERNAL_STORAGE` + multithreaded `liblzma`; dual Gamepad + Mouse & Keys overlay; flat dark classic Android Views (zero Compose/Material bloat); **C17** native + **Java 17** (`coreLibraryDesugaring` OFF, `minSdk 29`, R8).
- **CI & Testing (`.github/workflows/native-ci.yml` + `graphics-backends.yml`, `concurrency`):**
  - **Active & Green:** `Native Android ARM64 CI` (`50344116545`: `bash -n`, `shellcheck`, YAML/secret/binary guards, `-Werror`, NDK `clang-tidy --warnings-as-errors=*`, host ASan+UBSan `test_sdl3_bridge`, ELF audit) and `Graphics Backends Android ARM64 CI` (`50346738289`: `ccache` + SHA-keyed artifact cache for Mesa `26.3.2`, Khronos timeline layer, patched `LTW`, plus 16 KB/NX/no-TEXTREL/symbol/anti-Denuvo ELF audits).
  - **Planned:** Step 2C adds host ASan+UBSan tests (BCn/ASTC transcoder, disk-cache headers, GL shim) + strict `DT_NEEDED` allowlist. Phase 3 adds `gradle/actions/setup-gradle`, `./gradlew lint`, JUnit tests, and 16 KB `zipalign`.

## File Map (compact)
- `AGENTS.md` / `STATE.md` / `KNOWLEDGE.md`: Rules (upstream-first across everything w/ `diff -u`), rolling RAM (packed), deep ROM (not packed).
- `CMakeLists.txt` / `.github/workflows/{native-ci,graphics-backends}.yml`: Top-level CMake + native & graphics CI.
- `native/core/` & `native/sdl_bridge/` & `native/tests/`: C17 ELF loader, 2-layer Bionic shim + API-29/Steam stubs, `SDL3_bridge`, ASan+UBSan tests.
- `patches/{mesa,ltw,timeline}/` & `scripts/graphics/`: 19 `--fuzz=0` patches (9 Mesa, 7 LTW, 3 timeline) + upstream-adapted NDK build scripts (`mesa-android.crossfile`, `build-mesa.sh`, `build-ltw.sh`, `build-timeline.sh`).
- `third_party/`: Pinned unmodified submodules (`BionicExtras`, `mimalloc`, `mojoexec`, `MojoSDL`).
- `pack.sh` / `run.sh`: Handoff packer and auto-cleaning, auto-chunking Termux runner.

## Decision Log & Dead Ends (do not retry failed paths)
| Decision | Why (with evidence) | Dead Ends Ruled Out |
| --- | --- | --- |
| Option A Android-native Bionic + `SDL3_DYNAMIC_API` | Zero X11/glibc/`libhybris` overhead; enables AdrenoTools `.zip`; untouched Factorio binary | `proot`/VM/X11/`libhybris`; on-disk ELF patching; C++ offset hooks |
| `MojoSDL` + `mojoexec` + `AAudio` (`LOW_LATENCY=0`) | Unified AdrenoTools (Turnip/QCOM/PanVK/RADV) + `qgl_config.txt` + built-in audio | Custom audio socket bridge; `android:isGame` (halves UPS) |
| CI Mesa `26.3.2` (static `libdrm`, no `llvmpipe`) + timeline + patched `LTW` + GL ASTC shim | Full source control w/ 5 Factorio Zink + 7 LTW + 3 timeline fixes; avoids Mojo `libEGL_mesa.so` `arc4random_buf`/`nanosleep`/`environ` trap | Shipping Mojo's `libEGL_mesa.so`; `llvmpipe`; `MobileGlues`; Legacy Zink; `leegao/bcn_layer`; `Pipetto-crypto` |
| Baseline `arm64-v8a` (`MI_OPT_ARCH=OFF`) + NDK `-moutline-atomics` | Keeps ARMv8.0 compatibility while using LSE atomics on ARMv9.2+ at runtime; >95% CPU is in Wube's binary | Dual ARMv8/ARMv9 `.so` builds |
| Upstream-first for everything + `diff -u` provenance | Inherits battle-tested NDK/Meson/CMake setups (`whitebelyash`, `pocket-foundry`, `LTW`, Khronos) | Hand-writing build scripts from scratch |

## Verified Facts (do not re-research)
- Factorio `2.1.23` demo & `2.1.25` headless `space-age` `arm64`: load via `factorio-cli` on Android 17 OnePlus 12 (`0` unresolved); pass `--version`, `--create`, and 2x 1000-tick `--benchmark` (`0.306`/`0.323 ms`, deterministic checksum `2957781511`).
- Step 2A (`c2e7619`, Native CI `50344116545`): API-29 fallbacks, 11 Steam offline stubs, `MI_OPT_ARCH=OFF`, all 7 ARM64 targets + `clang-tidy` + ASan/UBSan pass.
- Step 2B (`7885c33`, Graphics CI `50346738289`): all 19 patches pass `--fuzz=0`; built & audited `.so` artifacts in `.cache/p2-built/`: `libEGL_mesa.so` (`380K`, `4f848ffd02`, zero `arc4random_buf`), `libgallium_dri.so` (`21M`, `36be3d3e6f`), `libVkLayer_khronos_timeline_semaphore.so` (`323K`, `3f6650603a`), `libltw.so` (`1.6M`, `878b332d65`).
- Step 2A/2B audit note: `patches/mesa/04` carries a harmless dead `bool ret = true;` line in `src/loader/loader.c` from upstream `whitebelyash/08-653d2838cc.patch` (`dri2_setup_device` is already skipped for `kgsl`); drop only if `04` is next modified.

## Milestones & Open Items
- [x] Phase 0: Deep Research Gate & Go/No-Go Verdict (GO — 2026-12-18)
- [x] Phase 1: Core Native Loader, Bionic Shim & Headless Smoke (2026-12-18, CI `50246881709`)
- [ ] Phase 2: Graphics Backends, AdrenoTools & On-Device Benchmark (**2A & 2B DONE**, **2C–2E remaining**)
- [ ] Phase 3: Android App Shell, Storage & Audio
- [ ] Phase 4: Playable Controls, Input & Lifecycle Polish
- [ ] Phase 5: Final Audit, Thermal Endurance & Release

## Log
- 2026-12-18: Phase 0 & Phase 1 complete (`50246881709`).
- 2026-12-18: Phase 2 Steps 2A (`c2e7619`, `50344116545`) & 2B (`7885c33`, `50346738289`) complete; Mesa `26.3.2` (`zink`+`freedreno` KGSL), patched `LTW`, and Khronos timeline layer built, audited, and downloaded to `.cache/p2-built/`.
- 2026-12-19: Audited Step 2A/2B code, patches, and build scripts; packed handoff for Steps 2C–2E in a fresh chat.
