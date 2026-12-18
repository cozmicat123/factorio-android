# STATE.md — factorio-android
Active Phase: Phase 1 — Core Native Loader, Bionic Shim & Headless Smoke (HARD STOP: do NOT start Phase 2 in this chat)
Next: Set up repo layout, pinned submodules (`Yarpopcat08/BionicExtras`, `microsoft/mimalloc`, `MojoLauncher/mojoexec`, `MojoLauncher/MojoSDL`), GitHub Actions NDK build workflow, C17 in-process ELF loader + 2-layer Bionic ABI shim + `SDL3_DYNAMIC_API` bridge, and verify Factorio 2.1.23 demo headless `--version`/`--benchmark` execution on OnePlus 12.
Stop When: Unmodified Factorio 2.1.23 `arm64` binary loads cleanly via our C17 in-process ELF loader + 2-layer Bionic shim on unrooted Android 17 (OnePlus 12) and passes `--version` and a headless `--benchmark` run with zero unresolved symbols or crashes, committed/pushed on `main` with green CI.

## Setup, Targets & Pins
- **Repo:** `~/factorio-android` (Trunk-Based `main`; short-lived branches only when needed; Git tags for releases) = `https://github.com/cozmicat123/factorio-android`
- **Pack output:** `/sdcard/Download/pack-factorio-android.txt` (via `./pack.sh`; excludes `KNOWLEDGE.md`)
- **Deep ROM:** `KNOWLEDGE.md` (committed in repo; read on demand only; never trust blindly)
- **Dev machine:** OnePlus 12 (`CPH2573`), YAAP Vanilla Android 17 (`SDK 37`), unrooted Termux-only, `/dev/kgsl-3d0` accessible, 27W TEC cooler.
- **Project target:** Public — unrooted Android `arm64-v8a` (`minSdk 29`), Adreno + Mali + PowerVR + Xclipse, zero `proot`/X11/`libhybris` overhead, zero telemetry.
- **Upstream Pins:** To be pinned as submodules/manifests in Phase 1 & 2 (`Turnip-v27.0.0-20261215-r2-Banners-AIO.zip` `3ce7068f30` verified reference on A750).

## Locked Architecture & Invariants (Signed Off 2026-12-18)
- **Runtime (Option A — True Android-Native):** C17 in-process ELF loader (maps untouched Factorio PIE + local-exec TLS trampoline) + 2-layer Bionic shim (`Yarpopcat08/BionicExtras` submodule + isolated 6-item ABI override layer + `mimalloc`) + `_exit()` on game end. Zero Factorio C++ binary-offset hooks.
- **Window / Input / Audio:** `MojoLauncher/MojoSDL` (`SDL 3.5.0`) + minimal `SDL_DYNAPI_entry` bridge hooked via official `SDL3_DYNAMIC_API` env var; built-in `AAudio` (`SDL_ANDROID_LOW_LATENCY_AUDIO=0`).
- **Graphics & AdrenoTools (Pluggable `RenderBackend`):** `MojoLauncher/mojoexec` unified AdrenoTools `.zip` importer (`SDK >= 28`, NOT Adreno-only: Turnip, Qualcomm proprietary + `qgl_config.txt`, `JimVulkan/mali-panvk`, `JimVulkan/radv-xclipse`); Khronos timeline-semaphore layer for Vulkan 1.1; CI-built Mesa 27.x (`Zink` + `Freedreno KGSL` + `llvmpipe`); patched `MojoLauncher/LTW` (7 Factorio patches + system/external ANGLE toggle); standalone GL texture/ASTC/ETC2/EAC + Low-sprite shim; automated driver self-check. No `MobileGlues` or Legacy Zink (Mesa 23.0.4) in core.
- **Storage & Lifecycle:** Default unpack/run in `getFilesDir()` (raw ext4/F2FS, zero FUSE, zero root) with `DocumentsProvider` exposing `saves/`/`mods/`/`config/`/`blueprints/`/`scenarios/` to Files app + optional `MANAGE_EXTERNAL_STORAGE` for direct `/sdcard` import; native multithreaded `liblzma`; proper Foreground Service; NO `android:isGame` / `appCategory="game"`.
- **Controls, UI & Languages:** Dual Gamepad + Mouse & Keys overlay (trackpad box, sticky Shift/Ctrl, context sets, layout editor, hardware auto-handoff, instant blueprint paste); one cohesive flat dark classic Android Views design language across every screen, dialog, and overlay (zero Compose/Material bloat, zero Frankenstein widget mixing); clean modular architecture with zero duct-taping or throwaway scaffolding; **C17** native core + **Java 17** (`VERSION_17`, `coreLibraryDesugaring` OFF, `minSdk 29` native APIs, R8).
- **Reusable MojoLauncher Java Code (Phases 2–4):** Scan `MojoLauncher` directory/filenames first and read only matching files (starting leads, NOT an exclusive whitelist): `DriverManager`/`DriverInstaller`/`AdrenoDriver` (drop Adreno-only gate), `GLESProvider` (ANGLE), `LibraryPlugin`, `MesaRenderSpec`/`GLESRenderSpec` patterns, flat `AppCompat` `styles.xml`, plus any fitting helpers. Verify `LICENSE`, decouple cleanly, and restyle any borrowed UI/dialogs into our single cohesive design language; skip JVM/Minecraft plumbing & Minecraft touch controls.

## File Map (compact)
- `AGENTS.md`: Project rules, hard gates, 2-tier memory protocol, and Phase 0–5 roadmap.
- `STATE.md`: Rolling working memory ("RAM", target <= 80–100 lines, packed).
- `KNOWLEDGE.md`: Verified Phase 0 deep reference ("ROM", NOT packed, read on demand).
- `pack.sh`: Generates `/sdcard/Download/pack-factorio-android.txt`.
- `run.sh`: Auto-cleaning, auto-chunking runner with SHA256 truncation detection.

## Decision Log & Dead Ends (do not retry failed paths)
| Decision | Why (with evidence) | Dead Ends Ruled Out |
| --- | --- | --- |
| Option A Android-native Bionic + `SDL3_DYNAMIC_API` | Zero X11/glibc/`libhybris` overhead; enables AdrenoTools `.zip`; keeps Factorio binary untouched | `proot`/VM/X11/`libhybris`; on-disk ELF binary patching; Factorio C++ offset hooks |
| `MojoSDL` + `mojoexec` + `AAudio` (`LOW_LATENCY=0`) | Unified AdrenoTools (Turnip/QCOM/PanVK/RADV) + `qgl_config.txt` + built-in audio (29 vs 119 ms/s CPU) | Custom audio socket bridge; `android:isGame` (halves UPS) |
| CI Mesa 27.x + timeline layer + patched `LTW` (+ ANGLE) + ASTC shim | `mesa-unified2` private; `MobileGlues` bloated (`MojoLauncher` #602/#174); PanVK/LTW beat frozen Mesa 23.0.4 | Bundling `MobileGlues` or Legacy Zink (23.0.4) in core; stale APK `.so` dumps |
| `getFilesDir()` + `DocumentsProvider` + C17/Java 17 | Raw F2FS speed, rootless Files-app copy/move, zero desugaring/Compose bloat | Running from FUSE `/sdcard` by default; `coreLibraryDesugaring` / Compose |
| Trunk-Based Git (`main` + short branches + tags) | Solo repo; eliminates pointless permanent `dev` branch ceremony | Long-lived `dev` branch |

## Verified Facts (checked on source/device — do not re-research)
- Factorio `2.1.23` `arm64` PIE: 248 MB, 3 `DT_NEEDED`, 437 UND dynsyms (49 missing in Android 17 Bionic), `SDL3_DYNAMIC_API` enabled, `.symtab` present (`KNOWLEDGE.md` §2–3).
- `BionicExtras` misses 6 Linux-vs-Bionic ABI divergences (TLS, `addrinfo`, `sigaction`, `sysconf`, GNU locale, `__cxa_thread_atexit_impl`); all mapped in `KNOWLEDGE.md` §3.
- `mojoexec` supports Turnip, Qualcomm proprietary (`qgl_config.txt`), `JimVulkan/mali-panvk`, and `JimVulkan/radv-xclipse` AdrenoTools `.zip` drivers; `LTW` supports system/external ANGLE (`KNOWLEDGE.md` §4).

## Milestones & Open Items
- [x] Phase 0: Deep Research Gate & Go/No-Go Verdict (GO — signed off 2026-12-18)
- [ ] Phase 1: Core Native Loader, Bionic Shim & Headless Smoke
- [ ] Phase 2: Graphics Backends, AdrenoTools & On-Device Benchmark
- [ ] Phase 3: Android App Shell, Storage & Audio
- [ ] Phase 4: Playable Controls, Input & Lifecycle Polish
- [ ] Phase 5: Final Audit, Thermal Endurance & Release

## Log
- 2026-12-18: Repo initialized; upgraded `run.sh` (auto-clear + 180 KB auto-chunk + SHA256 truncation checks).
- 2026-12-18: Completed Phase 0 (110 PocketFoundry releases, Factorio 2.1.23 ELF, Bionic ABI, `BionicExtras`, FNative ref, `mojoexec`/`MojoSDL`/`LTW`/`MobileGlues`/ANGLE/PanVK/RADV/Mesa); owner signed off Option A; switched to Trunk-Based `main`; wrote `KNOWLEDGE.md` and advanced to Phase 1.
