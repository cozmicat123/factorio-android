# STATE.md — factorio-android
Active Phase: Phase 2 — Graphics Backends, AdrenoTools & On-Device Benchmark (HARD STOP: do NOT start Phase 3 in this chat)
Next: Audit MojoLauncher/PocketFoundry GPU-detection & edge-case gating; wire mojoexec unified AdrenoTools driver manager (Turnip, QCOM + qgl_config.txt, Mali PanVK, Exynos RADV), Khronos timeline-semaphore layer, CI-built Mesa 27.x (Zink + Freedreno KGSL + llvmpipe), patched LTW (7 Factorio patches + system/plugin ANGLE toggle), standalone GL BCn->ASTC/ETC2/EAC + Low-sprite shim with disk cache, hardware auto-presets, toggle-incompatibility gates, and automated driver self-check; benchmark on OnePlus 12 to lock defaults.
Stop When: All Phase 2 rendering backends (Zink+Turnip, Freedreno KGSL, patched LTW+ANGLE, standalone BCn/Low-sprite shim, llvmpipe fallback), GPU-vendor/toggle gating, and automated driver self-check build cleanly in CI (with ASan/UBSan tests) and complete on-device benchmark/validation on OnePlus 12 with defaults recorded in STATE.md and green CI on main.

## Setup, Targets & Pins
- **Repo:** `~/factorio-android` (Trunk-Based `main`; short branches only when needed; Git tags for releases) = `https://github.com/cozmicat123/factorio-android`
- **Pack / ROM:** `/sdcard/Download/pack-factorio-android.txt` (`./pack.sh`, excludes `KNOWLEDGE.md`); deep verified reference in `KNOWLEDGE.md` (read on demand).
- **Dev machine:** OnePlus 12 (`CPH2573`), YAAP Vanilla Android 17 (`SDK 37`), unrooted Termux-only, `/dev/kgsl-3d0` accessible, 27W TEC cooler.
- **Local test assets (untracked):** Full Linux `arm64` Factorio `.tar.xz` downloaded in `~/storage/downloads/` (verify `linux-arm64`, unpack into gitignored `.cache/` for testing; never commit or delete).
- **Project target:** Public — unrooted Android `arm64-v8a` (`minSdk 29`), Adreno + Mali + PowerVR + Xclipse, zero `proot`/X11/`libhybris`, zero telemetry.
- **Pinned Submodules (Phase 1):** `BionicExtras` (`2e8a3741`), `mimalloc` v3.7.2 (`d152301e`), `mojoexec` (`52e770a6`), `MojoSDL` (`b997051f`). Reference Adreno driver: `Turnip-v27.0.0-20261215-r2-Banners-AIO.zip` (`3ce7068f30`).

## Locked Architecture, UX Gating & CI Invariants (details in KNOWLEDGE.md §4–6)
- **Runtime (Option A):** C17 in-process ELF loader (`native/core/`, untouched Factorio PIE + `mrs tpidr_el0` via `TLS_SLOT_APP=2`) + 2-layer Bionic shim (`BionicExtras` + Layer 2 ABI overrides + static `mimalloc` w/ Bionic pointer fallback) + `_exit()` on game end. Zero C++ offset hooks.
- **Window / Input / Audio:** `MojoSDL` (`SDL 3.5.0`) + `libSDL3_bridge.so` (`SDL_DYNAPI_entry` via `SDL3_DYNAMIC_API`, `1315` slots); `AAudio` (`SDL_ANDROID_LOW_LATENCY_AUDIO=0`).
- **Graphics (`RenderBackend`):** `mojoexec` unified AdrenoTools `.zip` importer (`SDK >= 28`: Turnip, QCOM + `qgl_config.txt`, `mali-panvk`, `radv-xclipse`); Khronos timeline-semaphore layer; CI Mesa 27.x (`Zink` + `Freedreno KGSL` + `llvmpipe`); patched `LTW` (7 patches + ANGLE toggle); standalone disk-cached GL BCn->ASTC/ETC2/EAC + Low-sprite shim; automated driver self-check. Excluded: `MobileGlues`, Legacy Zink (23.0.4), `leegao/bcn_layer`, `Pipetto-crypto`.
- **UX Gating & Safety (Phases 2–4):** Strict GPU-vendor backend & `.zip` soname gating (block mismatched-vendor crash loops); first-launch hardware auto-presets (RAM/GPU/BCn/Vulkan -> sprite tier, `low-vram-mode`, cold-memory eviction, BCn shim, default backend); UI+runtime toggle-incompatibility matrix with 1-line reasons; 2-crash boot-sentinel Safe Mode; Foreground Service (`specialUse`/`dataSync`); `finishAndRemoveTask()` clean restart; NO `android:isGame`.
- **Storage, Controls, UI & Languages:** `getFilesDir()` (raw F2FS/ext4) + `DocumentsProvider` + optional `MANAGE_EXTERNAL_STORAGE` + multithreaded `liblzma`; dual Gamepad + Mouse & Keys overlay; flat dark classic Android Views (zero Compose/Material bloat); **C17** native + **Java 17** (`coreLibraryDesugaring` OFF, `minSdk 29`, R8).
- **CI & Testing (`.github/workflows/native-ci.yml`, `paths-ignore: ['**/*.md']`, `concurrency`):**
  - **Active (green run `50246881709`):** `bash -n`, `shellcheck -S error`, YAML/secret/binary guards; strict `-Werror` flags on `native/`; NDK `clang-tidy` (`--warnings-as-errors=*`); host ASan+UBSan `test_sdl3_bridge`; NDK ELF audit (AArch64, 16 KB `PT_LOAD`, NX `GNU_STACK`, zero `TEXTREL`/`libc++_shared.so`, `PT_TLS >= 64` on executables, `SDL_DYNAPI_entry`).
  - **Planned:** Phase 2 adds `ccache`, SHA-keyed Mesa/LTW artifact cache, and ASan+UBSan tests (ELF bounds, Layer 2 ABI shims, BCn/ASTC transcoder, disk-cache headers, GL shim). Phase 3 adds `gradle/actions/setup-gradle`, `./gradlew lint`, JUnit tests (gating/presets/sanitizer), and 16 KB `zipalign`. Never cache raw CMake `build/` dirs or lint `third_party/`.

## File Map (compact)
- `AGENTS.md` / `STATE.md` / `KNOWLEDGE.md`: Rules, rolling RAM (<= 80–100 lines, packed), deep ROM (not packed).
- `CMakeLists.txt` / `.github/workflows/native-ci.yml`: Top-level CMake + NDK/ASan/clang-tidy/ELF-audit CI.
- `native/core/` & `native/sdl_bridge/` & `native/tests/`: C17 ELF loader, 2-layer Bionic shim, `SDL3_bridge`, ASan+UBSan tests.
- `third_party/`: Pinned unmodified submodules (`BionicExtras`, `mimalloc`, `mojoexec`, `MojoSDL`).
- `pack.sh` / `run.sh`: Handoff packer and auto-cleaning, auto-chunking Termux runner.

## Decision Log & Dead Ends (do not retry failed paths)
| Decision | Why (with evidence) | Dead Ends Ruled Out |
| --- | --- | --- |
| Option A Android-native Bionic + `SDL3_DYNAMIC_API` | Zero X11/glibc/`libhybris` overhead; enables AdrenoTools `.zip`; untouched Factorio binary | `proot`/VM/X11/`libhybris`; on-disk ELF patching; C++ offset hooks |
| `MojoSDL` + `mojoexec` + `AAudio` (`LOW_LATENCY=0`) | Unified AdrenoTools (Turnip/QCOM/PanVK/RADV) + `qgl_config.txt` + built-in audio (29 vs 119 ms/s CPU) | Custom audio socket bridge; `android:isGame` (halves UPS) |
| CI Mesa 27.x + timeline layer + patched `LTW` (+ ANGLE) + GL BCn shim | `LTW` handles GL 4.1 (`<= 3.3` used); PanVK + disk-cached GL BCn shim beat `bcn_layer`/Legacy Zink | `MobileGlues`, Legacy Zink (23.0.4), `leegao/bcn_layer`, `Pipetto-crypto` |
| `getFilesDir()` + `DocumentsProvider` + C17/Java 17 | Raw F2FS speed, rootless Files-app access, zero desugaring/Compose bloat | Running from FUSE `/sdcard` by default; `coreLibraryDesugaring` / Compose |
| Strict CI (`clang-tidy`, ASan/UBSan, 16KB/NX ELF audit) | Caught real nullability bug (`info->dlpi_phdr`) & NX stack gap early without slowing iteration | Linting `third_party/` submodules; whitespace-only CI blockers |

## Verified Facts (Phase 0 & Phase 1 — do not re-research)
- Factorio `2.1.23` demo `arm64`: loads via `factorio-cli` on Android 17 OnePlus 12 (`370248` rela, `422` jmprel, `298` TLS sites, `0` unresolved); passes `--version` & `--create`.
- Factorio `2.1.25` headless `space-age` `arm64`: passes `--version`, `--create`, and 2x 1000-tick `--benchmark` (`372915` rela, `422` jmprel, `299` TLS sites, `0` unresolved; `0.306`/`0.323 ms` avg, deterministic checksum `2957781511`).
- NDK 27 CI (`50246881709`): all 7 ARM64 targets build cleanly with 16 KB align, NX stack, zero `TEXTREL`, clean `clang-tidy`, and passing ASan+UBSan `test_sdl3_bridge` (`1315` slots).

## Milestones & Open Items
- [x] Phase 0: Deep Research Gate & Go/No-Go Verdict (GO — 2026-12-18)
- [x] Phase 1: Core Native Loader, Bionic Shim & Headless Smoke (2026-12-18, CI `50246881709`)
- [ ] Phase 2: Graphics Backends, AdrenoTools & On-Device Benchmark
- [ ] Phase 3: Android App Shell, Storage & Audio
- [ ] Phase 4: Playable Controls, Input & Lifecycle Polish
- [ ] Phase 5: Final Audit, Thermal Endurance & Release

## Log
- 2026-12-18: Phase 0 complete (Option A signed off, `KNOWLEDGE.md` & `run.sh` created).
- 2026-12-18: Phase 1 complete (4 submodules, C17 loader + 2-layer Bionic shim + `mimalloc` + `SDL3_bridge`, Factorio 2.1.23/2.1.25 smoke/benchmark, BCn audit, UX gating + CI/caching gates, green NDK CI); advanced to Phase 2.
