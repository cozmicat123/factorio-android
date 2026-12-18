# STATE.md — factorio-android
Active Phase: Phase 2 — Graphics Backends, AdrenoTools & On-Device Benchmark (HARD STOP: do NOT start Phase 3 in this chat)
Next: Audit MojoLauncher/PocketFoundry GPU-detection and edge-case gating patterns; wire mojoexec unified AdrenoTools driver manager (Turnip, Qualcomm proprietary + qgl_config.txt, Mali PanVK, Exynos RADV), Khronos timeline-semaphore layer, CI-built Mesa 27.x (Zink + Freedreno KGSL + llvmpipe), patched LTW (7 Factorio patches + system/plugin ANGLE toggle), standalone GL BCn->ASTC/ETC2/EAC + Low-sprite shim with disk cache, hardware auto-presets, toggle-incompatibility gates, and automated driver self-check; benchmark on OnePlus 12 to lock defaults.
Stop When: All Phase 2 rendering backends (Zink+Turnip, Freedreno KGSL, patched LTW+ANGLE, standalone BCn/Low-sprite shim, llvmpipe fallback), GPU-vendor/toggle gating, and automated driver self-check build cleanly in CI (with ASan/UBSan tests for the BCn/GL shim) and complete on-device benchmark/validation on OnePlus 12 with defaults recorded in STATE.md and green CI on main.

## Setup, Targets & Pins
- **Repo:** `~/factorio-android` (Trunk-Based `main`; short-lived branches only when needed; Git tags for releases) = `https://github.com/cozmicat123/factorio-android`
- **Pack output:** `/sdcard/Download/pack-factorio-android.txt` (via `./pack.sh`; excludes `KNOWLEDGE.md`)
- **Deep ROM:** `KNOWLEDGE.md` (committed in repo; read on demand only; never trust blindly)
- **Dev machine:** OnePlus 12 (`CPH2573`), YAAP Vanilla Android 17 (`SDK 37`), unrooted Termux-only, `/dev/kgsl-3d0` accessible, 27W TEC cooler.
- **Local test assets (untracked):** Owner is staging the full Linux `arm64` Factorio `.tar.xz` in `~/storage/downloads/` before Phase 2 (verify `linux-arm64`, unpack into gitignored `.cache/` for testing; never commit or delete the archive).
- **Project target:** Public — unrooted Android `arm64-v8a` (`minSdk 29`), Adreno + Mali + PowerVR + Xclipse, zero `proot`/X11/`libhybris` overhead, zero telemetry.
- **Pinned Submodules (Phase 1):** `BionicExtras` (`2e8a3741`), `mimalloc` v3.7.2 (`d152301e`), `mojoexec` (`52e770a6`), `MojoSDL` (`b997051f`). Reference Adreno driver: `Turnip-v27.0.0-20261215-r2-Banners-AIO.zip` (`3ce7068f30`).

## Locked Architecture, UX Gating & CI Invariants
- **Runtime (Option A — True Android-Native):** C17 in-process ELF loader (`native/core/`, maps untouched Factorio PIE + `mrs tpidr_el0` trampoline via `TLS_SLOT_APP=2`) + 2-layer Bionic shim (`BionicExtras` submodule + isolated Layer 2 ABI overrides + static `mimalloc` with Bionic pointer fallback) + `_exit()` on game end. Zero Factorio C++ offset hooks.
- **Window / Input / Audio:** `MojoSDL` (`SDL 3.5.0`) + `libSDL3_bridge.so` (`SDL_DYNAPI_entry` via `SDL3_DYNAMIC_API`, `1315` slots in `SDL_dynapi_procs.h` order); built-in `AAudio` (`SDL_ANDROID_LOW_LATENCY_AUDIO=0`).
- **Graphics & AdrenoTools (Pluggable `RenderBackend`):** `mojoexec` unified AdrenoTools `.zip` importer (`SDK >= 28`: Turnip, Qualcomm proprietary + `qgl_config.txt`, `JimVulkan/mali-panvk`, `JimVulkan/radv-xclipse`); Khronos timeline-semaphore layer for Vulkan 1.1; CI-built Mesa 27.x (`Zink` + `Freedreno KGSL` + `llvmpipe`); patched `LTW` (7 Factorio patches + system/plugin ANGLE toggle); standalone GL BCn->ASTC/ETC2/EAC + Low-sprite shim with disk cache; automated driver self-check. Excluded from core: `MobileGlues`, Legacy Zink (Mesa 23.0.4), `leegao/bcn_layer`, `Pipetto-crypto` Vulkan wrapper.
- **UX First-Launch Stability & Exhaustive Gating (Phases 2–4):** Audit `MojoLauncher` and `PocketFoundry` patterns and gate all unsafe combinations/edge cases (not just a narrow list):
  - **Strict GPU-vendor driver & backend gating:** Probe GPU vendor + device nodes (`Adreno`/`/dev/kgsl-3d0`, `Mali`/`/dev/mali0`, `Xclipse`, `PowerVR`); hide incompatible backends/drivers per vendor and inspect imported AdrenoTools `.zip` metadata/sonames (`libvulkan_freedreno.so`, `libvulkan_panfrost.so`, `libvulkan_radeon.so`, `vulkan.adreno.so`) to block mismatched-vendor crash loops.
  - **First-launch hardware detection & auto-presets:** Detect RAM, GPU vendor/renderer, native BCn support, and Vulkan version to auto-select safe defaults (`<= 4 GB` RAM -> Low sprites + `low-vram-mode=true` + cold-memory eviction ON; `6 GB` -> Medium; `>= 8 GB` -> High; non-BCn GPU -> disk-cached ASTC/ETC2 shim ON; best verified backend per vendor).
  - **Toggle-incompatibility matrix (UI + runtime gates):** Disable conflicting toggle combinations with 1-line inline reasons (e.g., ANGLE off outside `LTW` or when stock GLES is already ANGLE; custom Vulkan `.zip` gated to Zink; `qgl_config.txt` gated to Qualcomm proprietary; GL BCn transcoder off on HW-BCn GPUs unless debug-forced; plus any additional conflicts found).
  - **Crash-loop safe-mode guard & lifecycle:** Pre-launch boot sentinel cleared on menu/main loop (2 consecutive early crashes -> one-tap Safe Mode / Reset Graphics); Foreground Service (`specialUse`/`dataSync`) with notification & cancel; `finishAndRemoveTask()` clean restart; NO `android:isGame`.
- **Storage, Controls, UI & Languages:** Raw ext4/F2FS `getFilesDir()` + `DocumentsProvider` (`saves/`/`mods/`/`config/`/`blueprints/`/`scenarios/`) + optional `MANAGE_EXTERNAL_STORAGE` + multithreaded `liblzma`; dual Gamepad + Mouse & Keys overlay; one cohesive flat dark classic Android Views UI (zero Compose/Material bloat); **C17** native + **Java 17** (`coreLibraryDesugaring` OFF, `minSdk 29`, R8).
- **CI & Code-Quality Gates (`.github/workflows/native-ci.yml`):**
  - **Active (Phase 1, verified green run `50244254668`):** `bash -n`, `shellcheck -S error`, YAML check, tracked-binary/secret scan; strict `-Wall -Wextra -Werror -Wshadow -Wundef -Wnull-dereference -Wstrict-prototypes -Wmissing-prototypes -Werror=format-security` on `native/` only; NDK `clang-tidy` (`clang-analyzer-*` + high-signal `bugprone-*`, `--warnings-as-errors=*`); host ASan+UBSan unit tests (`test_sdl3_bridge`); NDK ELF security/ABI audit (AArch64, 16 KB `PT_LOAD` on `.so`, NX `GNU_STACK`, zero `TEXTREL`, zero `libc++_shared.so`, `PT_TLS >= 64` on executables, `SDL_DYNAPI_entry` export).
  - **Planned & Caching:** `paths-ignore: ['**/*.md']` + `concurrency` active. Phase 2 adds `ccache` (`CMAKE_{C,CXX}_COMPILER_LAUNCHER=ccache`), SHA-keyed Mesa/LTW artifact caching (upstream commit + patch SHA256 + NDK version), and ASan+UBSan tests for ELF bounds, Layer 2 ABI shims, BCn->ASTC/ETC2 transcoder, disk-cache headers, and GL shim state machine. Phase 3 adds `gradle/actions/setup-gradle` (wrapper checksum + Gradle build/dependency cache), `./gradlew lint`, JUnit tests (GPU-vendor gating, toggle matrix, auto-presets, `.tar.xz` path-traversal sanitizer), and `zipalign -c -P 16 -v 4` on R8 release APK. Never cache raw CMake `build/` dirs; skip formatting-only blockers and linting `third_party/`.

## File Map (compact)
- `AGENTS.md` / `STATE.md` / `KNOWLEDGE.md`: Rules, rolling RAM (<= 100 lines, packed), deep ROM (not packed).
- `CMakeLists.txt`: Top-level CMake (C17/16 KB align, `BionicExtras`, `mimalloc`, optional `mojoexec`+`MojoSDL`, `factorio_loader`, `SDL3_bridge`, `factorio-cli`).
- `native/core/`: `loader.h`, `log.c`, `tls_slow.S`, `tls_aarch64.c`, `alloc_mimalloc.c`, `abi_overrides.c`, `elf_loader.c`, `entry_cli.c`.
- `native/sdl_bridge/`: `sdl3_bridge.c` (`SDL_DYNAPI_entry` bridge).
- `native/tests/`: `mock_sdl3.c`, `test_sdl3_bridge.c` (ASan+UBSan unit test).
- `third_party/`: Pinned unmodified submodules (`BionicExtras`, `mimalloc`, `mojoexec`, `MojoSDL`).
- `.github/workflows/native-ci.yml`: Native ARM64 NDK build, `clang-tidy`, ASan+UBSan host tests, lint/hygiene, ELF security audit.
- `pack.sh` / `run.sh`: Handoff packer and auto-cleaning, auto-chunking Termux command runner.

## Decision Log & Dead Ends (do not retry failed paths)
| Decision | Why (with evidence) | Dead Ends Ruled Out |
| --- | --- | --- |
| Option A Android-native Bionic + `SDL3_DYNAMIC_API` | Zero X11/glibc/`libhybris` overhead; enables AdrenoTools `.zip`; keeps Factorio binary untouched | `proot`/VM/X11/`libhybris`; on-disk ELF patching; Factorio C++ offset hooks |
| `MojoSDL` + `mojoexec` + `AAudio` (`LOW_LATENCY=0`) | Unified AdrenoTools (Turnip/QCOM/PanVK/RADV) + `qgl_config.txt` + built-in audio (29 vs 119 ms/s CPU) | Custom audio socket bridge; `android:isGame` (halves UPS) |
| CI Mesa 27.x + timeline layer + patched `LTW` (+ ANGLE) + GL ASTC/ETC2 shim | `LTW` handles Factorio GL 4.1 request (`<= 3.3` features); PanVK + disk-cached GL BCn shim beat `bcn_layer`/Legacy Zink | `MobileGlues`, Legacy Zink (23.0.4), `leegao/bcn_layer`, `Pipetto-crypto` wrapper in core |
| `getFilesDir()` + `DocumentsProvider` + C17/Java 17 | Raw F2FS speed, rootless Files-app copy/move, zero desugaring/Compose bloat | Running from FUSE `/sdcard` by default; `coreLibraryDesugaring` / Compose |
| Strict CI (`clang-tidy`, ASan/UBSan, 16KB/NX ELF audit) | Caught real nullability bug (`info->dlpi_phdr`) & NX stack gap early without slowing iteration | Linting `third_party/` submodules; whitespace-only CI blockers |

## Verified Facts (Phase 0 & Phase 1 — do not re-research)
- Factorio `2.1.23` demo `arm64` PIE loads cleanly via `factorio-cli` on Android 17 OnePlus 12 (`370248` rela, `422` jmprel, `298` TLS sites, `0` unresolved) and passes `--version` + `--create` (demo binary restricts `--benchmark` on non-demo maps).
- Factorio `2.1.25` headless `space-age` `arm64` PIE passes `--version`, `--create`, and 2x 1000-tick `--benchmark` (`372915` rela, `422` jmprel, `299` TLS sites, `0` unresolved; `0.306 ms` / `0.323 ms` avg, deterministic checksum `2957781511`).
- GitHub Actions NDK 27 build (`native-ci.yml`, run `50244254668` on `61334f9`) builds all 7 ARM64 targets (`factorio-cli`, `libbionicextras.so`, `libSDL3_bridge.so`, `libSDL3.so`, `libmojoexec.so`, `liblinkerhook.so`, `libfopenhook.so`) with 16 KB alignment, NX stack, zero `TEXTREL`, clean `clang-tidy`, and passing ASan+UBSan `test_sdl3_bridge` (`1315` slots).

## Milestones & Open Items
- [x] Phase 0: Deep Research Gate & Go/No-Go Verdict (GO — signed off 2026-12-18)
- [x] Phase 1: Core Native Loader, Bionic Shim & Headless Smoke (signed off 2026-12-18, CI run `50244254668`)
- [ ] Phase 2: Graphics Backends, AdrenoTools & On-Device Benchmark
- [ ] Phase 3: Android App Shell, Storage & Audio
- [ ] Phase 4: Playable Controls, Input & Lifecycle Polish
- [ ] Phase 5: Final Audit, Thermal Endurance & Release

## Log
- 2026-12-18: Completed Phase 0 deep research & locked Option A; created `KNOWLEDGE.md` and `run.sh`.
- 2026-12-18: Completed Phase 1: pinned 4 submodules, built C17 ELF loader + 2-layer Bionic shim + `mimalloc` bridge + `SDL3_bridge`, passed Factorio 2.1.23 demo `--version` & 2.1.25 headless `space-age` 1000-tick `--benchmark` on OnePlus 12, audited BCn options (`bcn_layer`/`Pipetto-crypto` ruled out), codified UX gating + CI gates, verified green NDK CI (`50244254668`), and advanced to Phase 2.
