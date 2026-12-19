# KNOWLEDGE.md — Verified Engineering Reference ("ROM")
# WARNING TO AGENTS: Never trust this file blindly. Treat it as a dated index of verified
# findings to avoid redundant research, and ALWAYS re-verify live files, symbols, and
# upstream commits on disk/network before editing or patching code.
# Excluded from pack-factorio-android.txt; read on demand only. Updated at phase boundaries.

Last Updated: 2026-12-19 (Phase 2 Complete — 4-GPU Live Verification & CI Green)

## 1. Maintainer & Target Baseline (Verified 2026-12-18)
- Device: OnePlus 12 (`CPH2573`), Android 17 (`SDK 37`), kernel `6.1.177`, unrooted (`u:r:untrusted_app_27`), `/dev/kgsl-3d0` `crw-rw-rw-`, `/system/bin/linker64` present.
- Termux tools verified installed: `gh` (authenticated), `git`, `curl`, `python3`, `readelf`, `patchelf`, `objdump`, `nm`, `tar`, `xz`, `unzip`, `clang`, `cmake`, `ninja` (`file` missing).
- Free storage: ~292 GB available on `/data/user/0` & `/storage/emulated`.
- Public target: Unrooted Android `arm64-v8a` (`minSdk 29`), Adreno + Mali + PowerVR + Xclipse; zero `proot`/VM/X11/`libhybris` overhead; zero telemetry.

## 2. Factorio Linux arm64 Binary Ground Truth (Verified 2026-12-18)
- Official demo URL: `https://factorio.com/get-download/stable/demo/linux-arm64` -> `factorio-demo_linux-arm64_2.1.23.tar.xz` (`1,407,563,136` bytes).
- Binary path inside archive: entry #1 `factorio/bin/arm64/factorio` (`259,834,460` bytes; SHA256 `d97008145b951300fab38bc1ce6a89c601507208e38bd6a9c1cef775da0d13ea`).
- ELF header: ELF64 AArch64 `ET_DYN` (PIE), interpreter `/lib/ld-linux-aarch64.so.1`, `GNU_STACK` RW, `GNU_RELRO` present, `.symtab` retained (includes `main @ 0x351ab10`, `SDL_InitDynamicAPI @ 0x35db8c8`, `SDL_*_REAL`).
- `DT_NEEDED` (only 3): `libresolv.so.2`, `libm.so.6`, `libc.so.6` (`GLIBC_2.17` through `GLIBC_2.38`).
- Runtime `dlopen` strings observed: `libGL.so.1`, `libEGL.so.1`, `libGLESv2.so.2`, `libvulkan.so.1`, `libX11.so.6`, `libwayland-client.so.0`, `libasound.so.2`, `libpulse.so.0`, `libpipewire-0.3.so.0`.
- Official SDL3 hook: embeds SDL3 with `SDL3_DYNAMIC_API` (`SDL_InitDynamicAPI` -> `SDL_DYNAPI_entry`). Setting `SDL3_DYNAMIC_API=/path/to/libSDL3_bridge.so` hands over 100% of windowing, GL context, audio, and input without modifying Factorio binaries or hooking internal C++ class offsets.

## 3. Linux glibc -> Android Bionic ABI Gap (Verified 2026-12-18)
- Undefined dynamic symbols in Factorio 2.1.23: `437` total; Android 17 Bionic (`/system/lib64/libc.so` + `libm.so` + `libdl.so`) exports `1777` symbols -> exact missing count = `49`:
  `__ctype_b_loc`, `__ctype_tolower_loc`, `__duplocale`, `__errno_location`, `__freelocale`, `__getauxval`, `__h_errno_location`, `__isoc23_fscanf`, `__isoc23_sscanf`, `__isoc23_strtol`, `__isoc23_strtoll`, `__isoc23_strtoul`, `__isoc23_strtoull`, `__isoc23_vsscanf`, `__isoc23_wcstol`, `__isoc99_sscanf`, `__iswctype_l`, `__libc_single_threaded`, `__libc_start_main`, `__newlocale`, `__nl_langinfo_l`, `__sigsetjmp`, `__strcoll_l`, `__strftime_l`, `__strtod_l`, `__strtof_l`, `__strxfrm_l`, `__towlower_l`, `__towupper_l`, `__uselocale`, `__wcscoll_l`, `__wcsftime_l`, `__wcsxfrm_l`, `__wctype_l`, `__xpg_basename`, `__xpg_strerror_r`, `_dl_find_object`, `bcmp`, `bind_textdomain_codeset`, `bindtextdomain`, `dgettext`, `getcontext`, `gettext`, `makecontext`, `malloc_trim`, `pthread_setcanceltype`, `res_nquery`, `secure_getenv`, `setcontext`.
- Verified Android 17 Bionic AArch64 struct sizes/offsets:
  `pthread_t=8`, `pthread_mutex_t=40`, `pthread_cond_t=48`, `pthread_rwlock_t=56`, `pthread_attr_t=56`, `sem_t=16`, `sigset_t=8`, `jmp_buf=256`, `sigjmp_buf=264`, `struct stat=128 (st_size@48, st_mtim@88)`, `struct statvfs=112`, `struct dirent=280 (d_name@19)`, `struct addrinfo=48 (ai_addr@32, ai_next@40)`, `struct rlimit=16`, `struct tm=56`.
- Why `Yarpopcat08/BionicExtras` + `patch-factorio.py` alone is insufficient (6 ABI divergences verified across `BionicExtras` & FNative `loader/shim.c`/`tls.c`):
  1. **Local-exec TLS (`mrs Xn, tpidr_el0`):** glibc fixed offsets (`tp + 16 + off`) collide with Bionic/ART/GL TLS slots. In-process ELF loader redirects `mrs Xn, tpidr_el0` to a per-thread fake TLS block stored in a free Bionic TLS slot (measured ~53 accesses/tick -> negligible microseconds).
  2. **`struct addrinfo` & `EAI_*`/`AI_*`:** glibc puts `ai_addr` before `ai_canonname`; Bionic swaps them and uses different flag/error integers. Must translate `getaddrinfo`/`freeaddrinfo`/`gai_strerror`/`getnameinfo`.
  3. **`struct sigaction`:** glibc `sigset_t` is 128 bytes vs Bionic 8 bytes; strip glibc `SA_RESTORER` (`0x04000000`).
  4. **`sysconf(_SC_*)`:** glibc and Bionic `_SC_*` enum numbers differ (e.g., `_SC_PAGESIZE`, `_SC_NPROCESSORS_ONLN`, `_SC_PHYS_PAGES`).
  5. **`libstdc++` GNU locale model:** dereferences glibc `struct __locale_struct` (`ctype_b`, `ctype_tolower`, `ctype_toupper`, `names[13]`) directly; Bionic `locale_t` is incompatible.
  6. **`__cxa_thread_atexit_impl`:** Bionic aborts (`Couldn't find soinfo by dso_handle`) if passed an unknown handle -> pass loader's `&__dso_handle`.
  - Also required: `/proc/self/exe` redirection (`readlink`/`open`/`fopen`/`fopen64`/`realpath`) so Factorio finds its own binary/updater; `dlopen` stripping `RTLD_DEEPBIND` (`0x8`); `_dl_find_object` + `dl_iterate_phdr` + `dladdr` aware of the mapped Factorio image; `mimalloc` for allocations; `_exit(rc)` (not `exit()`) on game termination so game destructors do not unload Mali/EGL while hwui draws the overlay.
- Modular seam: keep `Yarpopcat08/BionicExtras` as a pinned submodule behind `compat_lookup`, with the 6 ABI overrides in an isolated layer so upstream improvements drop in cleanly.

## 4. Upstream Ecosystem & Graphics Research (Verified 2026-12-18)
- **`MojoLauncher/mojoexec` (`master`, 20 KB `.so`):** GPU-agnostic custom Vulkan & EGL loader via Android linker namespace bypass (`nsbypass`), `liblinkerhook.so` -> `libmjlvlk.so`, `libfopenhook.so` (`ENABLE_QGL_REDIRECT` + `setQglConfigPath` for Qualcomm proprietary `qgl_config.txt`), `MojoExec.prepareEgl`, and CPU big-core affinity. Proven on Android 17 OnePlus 12.
- **Unified AdrenoTools `.zip` importer (NOT Adreno-only; gate on `SDK_INT >= 28`):** Supports all AdrenoTools-packaged Vulkan drivers through the same `mojoexec` path:
  - **Turnip (Adreno 6xx–8xx):** `Turnip-v27.0.0-20261215-r2-Banners-AIO.zip` (`3ce7068f30`) verified primary (`2.28x` faster `vkCmdBindPipeline` than Mojo built-in Mesa 26.3.1 Turnip; chip-ID gated across A6xx/A7xx/A710-722/A8xx; `tp_ubwc_flag_hint` is A740/OneUI-only, OFF on A750).
  - **Qualcomm proprietary blobs (e.g., `886.6`, `891.11`):** Supported via `mojoexec` + optional `qgl_config.txt` redirect (`libfopenhook.so`).
  - **Mali PanVK (`JimVulkan/mali-panvk`):** AdrenoTools `.zip` (`libvulkan_panfrost.so`) on stock `/dev/mali0` kbase (Bifrost G31–G76, Valhall G57–G78, CSF G610–G925/G1-Ultra; Vulkan 1.4/1.3, `VK_EXT_robustness2` null descriptors for Zink, built-in BCn emulation, runtime `dlopen("libui.so")` fallback for isolated namespaces).
  - **Samsung Exynos RADV (`JimVulkan/radv-xclipse`):** AdrenoTools `.zip` (`libvulkan_radeon.so`) for Xclipse 920/940/960/530/540 with native BC textures.
- **Khronos Timeline Semaphore Layer & No Legacy Zink:** Ship `libVkLayer_khronos_timeline_semaphore.so` (~244 KB) so Vulkan 1.1 stock Mali/PowerVR drivers get `VK_KHR_timeline_semaphore` for modern Zink. Do NOT maintain a frozen Mesa 23.0.4 (`Legacy Zink`) fork in core: `mali-panvk` handles modern Zink on Mali, and patched `LTW` + standalone ASTC/ETC2/EAC shim covers older stock Mali GPUs.
- **`MojoLauncher/MojoSDL` (`main`, SDL `3.5.0`):** Integrates `mojoexec`, desktop cursor warp, offscreen multi-windowing, built-in `AAudio` + `OpenSL ES`. Android builds force `SDL_DYNAMIC_API 0` (`has_SDL_DYNAPI_entry=False`, `1316` exports in `justicia-h2` `libSDL3.so`) -> our `libSDL3_bridge.so` provides `SDL_DYNAPI_entry` delegating to `MojoSDL` exports (`SDL_dynapi_procs.h` order).
- **Audio:** Use `MojoSDL` built-in `AAudio` (`OpenSL ES` fallback) with `SDL_ANDROID_LOW_LATENCY_AUDIO=0` (PocketFoundry verified normal mode uses 29 ms/s CPU vs 119 ms/s for low-latency audio).
- **Mesa landscape:**
  - `MojoLauncher/mesa-unified2` is private (HTTP 404).
  - `MojoLauncher` `nightly` (`2026-12-17`, commit `39baabb80d`) bundles `Mesa 26.3.2` (`git-d8a3bb2233`): `libgallium_dri.so` (20.2 MB) has `freedreno` KGSL + `zink` (`libmjlvlk.so` hook), `libEGL_mesa.so` (272 KB) has `ANativeWindow` + `glXGetProcAddress` alias; no `llvmpipe`.
  - Public Android-native Mesa patches exist in `whitebelyash/mesa-unified` (`freedreno/kgsl` `f31e2b0882` + `zink/ahb` + `mojo/26.1` `8627943275`/`1ede33872c`): ~250 LOC covering `platform_android.c` KGSL/ANW/Kopper + `zink` `mojoexec` handle hook.
  - `lfdevs/mesa-for-android-container` (`dev/adreno-main` `c49a0725df`, `dev/mali-main` `6b21d7dc74`) has newest KGSL sync/highest-bank-bit/EGLDevice fixes and PanVK-kbase, targeting X11/Wayland (no Android `ANativeWindow` Kopper).
  - Strategy (Locked in Step 2B): CI-build official `Mesa 26.3.2` (`zink,freedreno` KGSL, static `libdrm`, no `llvmpipe`) with rebased `whitebelyash` Android ANW/Kopper/`mojoexec`/KGSL patches + 5 Factorio Zink fixes (`pocket-foundry`), avoiding Mojo `justicia-h2`'s `libEGL_mesa.so` anti-reuse trap.
- **`MojoLauncher/LTW` (`0d2adfb90f`, LGPL-3.0, 1.5 MB `.so`) + ANGLE:** Actively maintained GL-to-GLES wrapper integrated with `MojoExec`. Supports `LIBGL_EGL=libEGL_angle.so` -> provide a "Use ANGLE" toggle probing Android's built-in `/system/lib64/libEGL_angle.so` first (zero APK bloat) plus optional external ANGLE plugin on older phones (e.g., PowerVR GE8320); skip redundant ANGLE when stock GLES is already ANGLE (Xclipse/Pixel 10). Needs 7 minimal Factorio patches audited from `JulioFerrero/pocket-foundry-drivers` (all Bionic-compatible):
  1. `ltw-shader-source-pieces.patch` (advance `offset` in multi-string `glShaderSource`).
  2. `ltw-bool-vector-from-one-bool.patch` (fix `bvec4(b)` printing in `sprite_light.frag`).
  3. `ltw-index-trees-only-for-outputs.patch` (don't lower uniform array indexing to if-trees; cuts `turret-ranges.frag` 418 KB -> 1 KB and Adreno compile 24.5 s -> 5.6 s).
  4. `ltw-discard-new-storage.patch` (turn first `GL_MAP_UNSYNCHRONIZED_BIT` after `glBufferData(NULL)` into `GL_MAP_INVALIDATE_BUFFER_BIT`; fixes Adreno sprite/UI flicker).
  5. `ltw-vector-comparisons.patch` (fix 6-entry vs 4-entry `operator_vec_glsl_strs` bug where `equal()` printed as `lessThanEqual()`, breaking Factorio's DXT compressor).
  6. `ltw-sampler-lod-bias.patch` (route `GL_TEXTURE_LOD_BIAS` `-0.484375` to `GL_QCOM_texture_lod_bias` `0x8C96` on Adreno, drop silently elsewhere).
  7. `ltw-bc-read-back.patch` (shadow BC uploads in unlinked file for `glGetCompressedTexImage`/`glGetTexImage` self-test + rewrite empty `glTexImage2D(BC)` to `glCompressedTexImage2D`).
- **Why `MobileGlues` is excluded from core APK (verified via `MojoLauncher` `#602` & `#174`):** Heavy `glslang`+`SPIRV-Cross` size bloat, external-storage config hacks, 14 Factorio patches vs LTW's 7, and no real GLES feature gain over LTW. Instead, build a standalone GL texture/low-sprite shim (BC->ASTC/ETC2/EAC + on-disk cache for Mali/PowerVR + half-size Low sprites) sitting cleanly behind a pluggable `RenderBackend` interface.

- **Reusable `MojoLauncher/MojoLauncher` (`v3_openjdk`) Java/UI modules for Phases 2–4 (cherry-pick, NOT monolithic submodule):** Scan the `MojoLauncher` directory tree/filenames first and inspect only relevant files (the classes below are starting leads, NOT an exclusive whitelist). Inspect `MojoLauncher` `LICENSE` first, preserve headers, decouple cleanly from `Tools`/`LauncherPreferences` (no duct-taping), and adapt any borrowed dialogs/widgets to our single cohesive UI/UX design language: `vulkan/{DriverManager,DriverInstaller}.java`, `vulkan/driver/AdrenoDriver.java`, `vulkan/ui/DriverConfigDialog.java` (drop Adreno-only gate so Turnip/QCOM/PanVK/RADV share one importer), `game/renderer/extra/GLESProvider.java` (system vs plugin ANGLE), `utils/plugins/LibraryPlugin.java`, `game/renderer/impl/{MesaRenderSpec,GLESRenderSpec}.java` (env/setup pattern), `res/values/styles.xml` (flat `Theme.AppCompat.NoActionBar`, `dialogCornerRadius=0dp`), plus any other clean utilities found via tree scan. Do NOT take JVM/Minecraft plumbing (`JREUtils`, `caciocavallo`, `glfw`, `alsoft-android-aar`) or Minecraft touch controls (`CustomControls`, `ControlLayout`).

## 5. Critical Engine, GPU, Memory, Input & Storage Pitfalls (Audited from All 110 PocketFoundry Releases + FNative Logs)
- **No `android:isGame` / `appCategory="game"`:** OEM game modes (Qualcomm/vivo/MIUI) throttle CPU clocks to 1.4–2.2 GHz, halving Factorio's single-threaded simulation (`16.8` vs `29.7 UPS`).
- **Storage (Zero Root, Zero FUSE Penalty):** Unpack and run Factorio + atlas caches in `getFilesDir()` (`/data/data/<pkg>/files`, raw ext4/F2FS). Expose `saves/`, `mods/`, `config/`, `blueprints/`, `scenarios/` via a `DocumentsProvider` (same Files-app sidebar UX as MojoLauncher/PocketFoundry/Termux; copy/move in & out rootlessly). Optional `MANAGE_EXTERNAL_STORAGE` only for direct `/sdcard` browsing/import. Strip archive symlink escapes; refuse headless server archive; deduplicate `mod (1).zip` and strip `.tmp.zip` save suffixes; unpack `.tar.xz` with multithreaded native `liblzma` (`lzma_stream_decoder_mt`, ~4x faster than Java xz).
- **GPU/Texture/Memory traps:**
  - Non-BCn GPUs (Mali/PowerVR): transcode BC1-BC3 -> ASTC 4x4 (or ETC2) and BC4/BC5 -> EAC with on-disk block cache; never unpack to raw RGBA (4–5x RAM -> OOM on 4–6 GB phones).
  - Adreno BC readback bug: `glCopyImageSubData` on full 8192px BC level corrupts blocks -> chunk 64x64 blocks; on Adreno GLES, non-multiple-of-4/8 edge blocks require edge-to-corner upload or hit `GL_INVALID_OPERATION (0x502)`.
  - Factorio demo requests OpenGL 4.1 but uses <= 3.3 -> request 3.3 and report 4.1 when driver caps at 3.3.
  - Default `low-vram-mode=true`; support High/Medium/Low (half-size atlas) sprite tiers; step down sprite tier on OOM before disqualifying a GPU driver.
  - Optional cold-memory eviction (decoded sounds/fallback fonts to unlinked storage file) for <= 4 GB phones: use dynamic `sysconf(_SC_PAGESIZE)` (16 KB page support) and lock block lookup during drop.
  - ADPF performance hints: activate ONLY while factory ticks (off during map load, else 2x slower load); back off and stop after 8 Android refusals.
  - Automated driver self-check before first launch (verify compressed textures, mipmap partial upload, blending, readback; disable faulty extensions or fall back cleanly).
- **Input & Lifecycle:**
  - Filter fake gamepads (e.g., fingerprint sensors advertising `SOURCE_GAMEPAD`): require real stick or hat axes (`AXIS_X/Y` or `AXIS_HAT_X/Y`).
  - Coalesce cursor redraws to game frame / 16 ms (raw touch moves at 100+ Hz starve GPU).
  - Large blueprint clipboard paste must inject directly via SDL clipboard API, not per-character IME events (prevents Gboard ANR > 20k chars).
  - Keyboard auto-show only when user tap/key focused a text box recently; on Back with IME open, hide IME without breaking text-input state.
  - Call `finishAndRemoveTask()` before process restart so Android doesn't replay stale task Intent extras.
  - Keep background download/import and paused game alive via proper Foreground Service (`specialUse` / `dataSync`) with notification cancel support.
- **Controls, UI & Languages:**
  - Dual modes: (1) Gamepad (Factorio native controller UI + right trackpad box + tap/long-press/double-tap-drag/pinch/two-finger-back) and (2) Mouse & Keys (WASD stick, sticky Shift/Ctrl, thumb `E/F/Q/R`, trackpad box, context-aware World/Inventory/Map sets, layout editor); hardware controller/KB+M auto-hides touch overlay.
  - UI: Flat dark sharp-cornered classic Android Views (no Compose, no Material 3 animation bloat).
  - Languages: **C17** native core (minimal C++17 only for upstream `astcenc`) + **Java 17** (`VERSION_17` syntax, `coreLibraryDesugaring` OFF, `minSdk 29` native APIs, R8 minification).

## 6. Phase 1 Build, Loader & CI Ground Truth (Verified 2026-12-18)
- **Pinned submodules (kept strictly untouched):**
  - `third_party/BionicExtras` = `2e8a3741f528097de9713d7f2d98cf20e40846d4`
  - `third_party/mimalloc` = `d152301e379fd5040408a9a1f60b4b0db9811ab4` (`v3.7.2`, static build, `MI_OVERRIDE=OFF`, uses `mi_any_heap_contains` to safely route Bionic-allocated pointers like `realpath`/`strdup` back to Bionic `free`/`realloc`)
  - `third_party/mojoexec` = `52e770a6699b44ed708f74316e01fc43a98666da`
  - `third_party/MojoSDL` = `b997051f89c348168788730e732979e1af2aa995` (`1315` entries in `src/dynapi/SDL_dynapi_procs.h`; links `PRIVATE mojoexec`)
- **Build & Bionic ABI lessons verified locally & in NDK 27 CI:**
  - Termux CMake sets `ANDROID=1` without `ANDROID_ABI`; pass `-DANDROID_ABI=arm64-v8a` for Termux builds so `BionicExtras/CMakeLists.txt:50` accepts it.
  - `BionicExtras/ucontext/arch/aarch64/defs.h:23` uses GNU `asm(...)`; keep `CMAKE_C_EXTENSIONS ON` at top-level.
  - `mojoexec/driver_helper/fake_dlfcn.c:46` uses `bool`/`true`/`false` under C17 without `<stdbool.h>`; inject `target_compile_options(mojoexec PRIVATE -include stdbool.h)` from top-level `CMakeLists.txt` instead of editing the submodule.
  - ARM64 Android Bionic enforces `PT_TLS` alignment `>= 64` (`0x40`) on **executables** (`_Alignas(64)` on `_Thread_local g_cur_locale` in `native/core/abi_overrides.c:69`), NOT on `dlopen`/`DT_NEEDED` `.so` libraries (`libmojoexec.so` has `PT_TLS` align `0x1`, which is valid).
  - `native/core/tls_slow.S` must include `.section .note.GNU-stack,"",%progbits` so the linker emits non-executable `GNU_STACK` (`RW`).
  - Pass `-Wl,-z,max-page-size=16384` globally on Android builds so all `.so` outputs (including submodules) pass 16 KB page alignment (`align 2**14`).
  - Avoid piping `llvm-readelf` directly into `grep -q` under `set -o pipefail` (causes `EPIPE` exit `74`).
- **On-device smoke & benchmark results (OnePlus 12, Android 17, unrooted Termux):**
  - Factorio `2.1.23` demo `arm64`: `370248` rela, `422` jmprel, `298` TLS sites patched, `0` unresolved; `--version` and `--create` pass (demo binary blocks loading non-demo saves in `--benchmark`).
  - Factorio `2.1.25` headless `space-age` `arm64` (`factorio-headless_linux-arm64.tar.xz`, 54 MB): `372915` rela, `422` jmprel, `299` TLS sites patched, `0` unresolved; `--version`, `--create` (`647K` save), and 2x 1000-tick `--benchmark` pass cleanly (`0.306 ms` / `0.323 ms` avg, deterministic checksum `2957781511`).
- **BCn Transcoding & GLES Audit (Verified 2026-12-18):**
  - `leegao/bcn_layer` (Vulkan compute layer, BCn->ASTC/ETC2): **NO for core APK** — Vulkan-only (useless for `LTW`/ANGLE), no cross-launch disk cache for Factorio's static atlases, and does not solve stock Mali Vulkan Zink gaps (`VK_EXT_robustness2` null descriptors, timeline semaphores).
  - `Pipetto-crypto` Vulkan wrapper / Mesa fork: **NO** — container-oriented with Android onscreen quirks (`termux-desktop #268`) and redundant with `mali-panvk` + GL shim.
  - **Chosen Mali/PowerVR stack:** `JimVulkan/mali-panvk` for Vulkan/Zink on Mali + standalone GL-side BCn->ASTC/ETC2/EAC shim with on-disk block cache on patched `LTW` (+ optional system/plugin ANGLE toggle). `LTW` natively supports `MESA_GL_VERSION_OVERRIDE=4.1` while Factorio uses `<= 3.3` features, so `MobileGlues` stays out of core.
- **UX Gating & Device-Safety Requirements (Phases 2–4):**
  - Audit `MojoLauncher` (GPU/Freedreno detection, driver validation) and `PocketFoundry` patterns and gate all breaking hardware/toggle/lifecycle edge cases systematically:
    1. **GPU-vendor backend & `.zip` gating:** Probe GPU vendor + `/dev/kgsl-3d0` vs `/dev/mali0`; expose only compatible backends/drivers per GPU vendor; inspect imported AdrenoTools `.zip` metadata/library sonames (`libvulkan_freedreno.so`, `libvulkan_panfrost.so`, `libvulkan_radeon.so`, `vulkan.adreno.so`) to prevent wrong-vendor crash loops.
    2. **First-launch auto-presets:** Detect total RAM, GPU vendor/renderer, native BCn capability, and Vulkan version to pick safe initial sprite tier (`<= 4 GB` Low + `low-vram-mode=true` + cold-memory eviction ON; `6 GB` Medium; `>= 8 GB` High), BCn shim state, and default backend.
    3. **Toggle-incompatibility matrix (UI + runtime):** Disable conflicting toggles with 1-line inline explanations (ANGLE vs Zink/KGSL/stock-ANGLE; custom Vulkan `.zip` vs non-Zink; `qgl_config.txt` vs non-QCOM; GL BCn transcoder vs native HW BCn; etc.).
    4. **Boot-sentinel crash-loop recovery:** Write sentinel before Factorio launch, clear once menu/main loop is live; 2 consecutive early crashes trigger one-tap Safe Mode / Reset Graphics.
- **CI & Verification Suite (`.github/workflows/native-ci.yml`, verified green run `50244254668`):**
  - Active: `bash -n`, `shellcheck -S error`, YAML syntax, secret/binary guard, strict `-Wall -Wextra -Werror` (+ `-Wshadow -Wundef -Wnull-dereference -Wstrict-prototypes -Wmissing-prototypes -Werror=format-security`) on `native/`, NDK `clang-tidy` (`clang-analyzer-*` + high-signal `bugprone-*`, `--warnings-as-errors=*`), host ASan+UBSan `test_sdl3_bridge`, and NDK ELF security/16 KB/NX/TLS/ABI audits.
  - Planned & Caching: `paths-ignore: ['**/*.md']` and `concurrency` (`cancel-in-progress: true`) enabled so docs-only commits skip native rebuilds. Phase 2 adds `ccache` + SHA-keyed Mesa/LTW artifact cache (upstream commit + patch SHA256 + NDK version) + ASan+UBSan tests for BCn->ASTC/ETC2 transcoder, disk-cache headers, and GL shim state machine. Phase 3 adds `gradle/actions/setup-gradle` (wrapper checksum + Gradle cache), `./gradlew lint`, JUnit tests (GPU-vendor gating, toggle matrix, auto-presets, `.tar.xz` path-traversal sanitizer), and `zipalign -c -P 16 -v 4` on R8 release APK. Never cache raw CMake `build/` directories.
## 7. Phase 2 Steps 2A–2B Ground Truth (Verified 2026-12-18 to 2026-12-19)
- **Step 2A (`c2e7619`, Native CI `50344116545`):**
  - `CMakeLists.txt`: set `MI_OPT_ARCH=OFF` for `mimalloc` so builds stay baseline `arm64-v8a` compatible while NDK 27's default `-moutline-atomics` provides runtime LSE atomics on ARMv9.2+ CPUs (e.g. Snapdragon 8 Gen 3).
  - `native/core/abi_overrides.c`: added API-29 fallbacks (`pthread_cond_clockwait` -> `CLOCK_REALTIME` / `pthread_cond_timedwait_monotonic_np`; `posix_spawn_file_actions_addchdir_np` -> `ENOSYS`) and 11 offline Steamworks stubs so Steam `linux-arm64` builds fall back cleanly to non-Steam mode.
- **MojoLauncher `justicia-h2` `.so` Audit (`.cache/mojo-ref/arm64/`):**
  - `libEGL_mesa.so` (`Mesa 26.3.1`, `425db52bb4`) imports `arc4random_buf@LIBC`, `nanosleep@LIBC`, and `environ@LIBC` — the exact 3-symbol fingerprint of `whitebelyash/mesa-unified@26.2-ci` commits `5e1745222f`/`f66376686b` (frame throttling + `_EGLSurface` corruption). Do NOT ship Mojo's `libEGL_mesa.so`.
  - Other 9 audited `.so` files (`libgallium_dri`, `libdrm`, `libltw`, `libVkLayer_khronos_timeline_semaphore`, `libSDL3`, `libmojoexec`, `liblinkerhook`, `libfopenhook`, `libvulkan_freedreno`) showed no anti-reuse symbols, 16 KB `PT_LOAD`, and NX `GNU_STACK`, but `libgallium_dri.so` and `libltw.so` lack all 5 Factorio Zink and 7 Factorio LTW patches.
- **Step 2B (`7885c33`, Graphics CI `50346738289`) & Upstream-Adapted Build Scripts (`scripts/graphics/`):**
  - All 19 patches pass strict `patch --fuzz=0`: 9 Mesa `26.3.2` (`01`–`04` rebased from `whitebelyash/mesa-unified` onto `26.3.2` `dri_loader_funcs` + 4-arg `kopperSwapBuffers`; `10-0002`..`10-0006` from `pocket-foundry`), 7 `LTW` `0d2adfb` (verbatim from `pocket-foundry-drivers`), 3 `Vulkan-ExtensionLayer` `vulkan-sdk-1.4.370.0` (verbatim from `pocket-foundry`).
  - Upstream-adapted scripts (`diff -u` verified against `.cache/upstream-ref/`): `mesa-android.crossfile` + `build-mesa.sh` (`whitebelyash/mesa-unified@1f46bee912` + `pocket-foundry` trim flags, `meson>=1.5` + `mako` + `pyyaml` + `packaging` in CI venv, `-Dlibdrm:default_library=static`, 16 KB align), `build-ltw.sh` (`pocket-foundry-drivers` invoking unmodified `MojoLauncher/LTW` `CMakeLists.txt` + `-DHAVE_TIMESPEC_GET` for API 29 `<time.h>` clash), `build-timeline.sh` (`pocket-foundry/runtime/hybris/build-hybris.sh:62-77` + `-static-libstdc++ -llog`).
  - Audited ARM64 artifacts (downloaded to `.cache/p2-built/`, 16 KB aligned, NX stack, zero `TEXTREL`/`libc++_shared.so`): `libEGL_mesa.so` (`380K`, `4f848ffd02`, zero `arc4random_buf`), `libgallium_dri.so` (`21M`, `36be3d3e6f`, `libmjlvlk.so` + `ZINK_HIDE_EXTENSIONS` + `Mesa 26.3.2`), `libVkLayer_khronos_timeline_semaphore.so` (`323K`, `3f6650603a`), `libltw.so` (`1.6M`, `878b332d65`).
  - Audit note: `patches/mesa/04` keeps a harmless dead `bool ret = true;` in `src/loader/loader.c:308` from `whitebelyash/08-653d2838cc.patch` (`dri2_setup_device` is already skipped for `kgsl`); drop only if `04` is modified later.
  - `.github/workflows/graphics-backends.yml` is active with `ccache`, SHA-keyed `actions/cache@v5`, and ELF/symbol audits; `native-ci.yml` also lints `scripts/graphics/*.sh`.

## 8. Phase 2 Step 2C & UX/Surface Decisions (Verified 2026-12-19)
- **Step 2C (`9d0bfcd`, Native CI `50445134389`):**
  - Pinned `third_party/astc-encoder` at tag `5.7.1` (`0affb51aaf0e0de3a8b038fa32487d59754a1eed`, Apache-2.0, baseline ARMv8-A `ASTCENC_NEON=1`, zero SVE/dotprod requirement).
  - Adapted `JulioFerrero/pocket-foundry@7bb35b37` (`runtime/programs/pocketfoundry-low.c` + verbatim `gpu-memory.h`, `low-codec.h`, `low-shader.h`, `low-astc.h`, `low-astc-encode.cpp`, `gl_layer.map`) into `native/gl_layer/` (`libfactorio_gl_layer.so`, GPL-3.0).
  - Minimal `diff -u` changes in `gl_layer.c`: `<SDL3/SDL_opengl.h>` instead of `<GL/gl.h>`, Android `libEGL.so` defaults + `FA_GL_LAYER_*` env vars (with `POCKETFOUNDRY_*` fallback), `FactorioAndA4` fast-start marker, `x86_64` host-test trampoline, `eglGetProcAddress` `dlsym` fallback, and `if (count > 1) qsort(...)` guard in `astc_tidy` (fixed real upstream `qsort(NULL, 0)` UBSan failure).
  - `CMakeLists.txt` builds `astcenc_core` (`-O3`, hidden visibility) + `factorio_gl_layer` (`-Wl,--exclude-libs,ALL`, `-Wl,--version-script=gl_layer.map`, `-static-libstdc++` on NDK only so Termux builds also work).
  - `native/tests/{mock_gl,test_gl_layer}.c` verified under host ASan+UBSan and Termux UBSan (BC1/BC3/BC4/BC5 codec + halve/double, GLSL `textureSize`/`texelFetch` rewriter, `gpu-memory.h`, `astcenc` roundtrip, OpenGL 4.1->3.3 clamp, ASTC 4x4 disk cache + `FactorioAndA4` marker + FBO revert, Low-sprite halving + uniform shift).
  - `native-ci.yml` now enforces a strict `DT_NEEDED` allowlist across all 8 ARM64 native binaries plus `libfactorio_gl_layer.so` export and zero-C++-leak checks.
- **Locked Surface, UI & Settings Decisions:**
  - **No `TextureView` / Alternate Surface Rendering:** Stay on `MojoSDL`'s native `SurfaceView`; confirmed on-device (Minecraft 26.4 Vulkan in MojoLauncher) that `TextureView` causes 90° pre-rotation flip and double-compositing.
  - **UI Style (Phase 3):** Flat, sharp, utilitarian Android Views like PocketFoundry or MojoLauncher (zero Material 3 bloat, zero neon/glowing colors, zero flashy animations; exact look chosen when Phase 3 starts).
  - **Settings & Gating:** Hybrid of PocketFoundry gameplay/memory options (Sprite Quality High/Medium/Low, ASTC 4x4 cache, Light Graphics, Light Loading, Fast Start, FPS cap, Keep Fast Cores Awake) + MojoLauncher native driver/resolution plumbing (Resolution Scale, unified AdrenoTools `.zip` importer, `qgl_config.txt`, ANGLE toggle, Big-Core Affinity). Mali is NOT blocked from Zink or ANGLE; gate only vendor-locked drivers + `.zip` soname validation + conflicting toggles.
## 9. Phase 2 Step 2D: Mesa 26.3 Zink Baseline Gating & Hardware Matrix (Verified 2026-12-19)
- **Root Cause Confirmed (Mesa `26.2.0+` Zink `gl21_baseline`):**
  - Upstream Mesa `26.2.0` (`cac48876`, `41a3213d`, `8dd2f46b` / MR `!41729`) made `VK_KHR_maintenance5` unconditionally mandatory (`required=True` in `src/gallium/drivers/zink/zink_device_info.py`) alongside `VK_KHR_maintenance1`, `VK_KHR_create_renderpass2`, `VK_KHR_dynamic_rendering`, `VK_KHR_descriptor_update_template`, `timelineSemaphore` (native or via `VK_LAYER_KHRONOS_timeline_semaphore`), and `robustness2.nullDescriptor`.
  - Release Mesa builds (`-Db_ndebug=true`) compile out `debug_printf("ZINK: VK_KHR_maintenance5 required!")`, causing `eglInitialize` to fail silently with `0x3001` on stock Vulkan 1.1–1.3 vendor blobs that lack `maintenance5`.
  - **Empirical proof on OnePlus 12 (`CPH2573`, stock Qualcomm `0762.43`, Vulkan 1.3.128, `maintenance1`–`4` only):**
    - Untouched Mesa `26.3.2` Zink failed `eglInitialize` (`0x3001`) cleanly after enumerating 135 extensions.
    - MojoLauncher's private `Mesa 26.3.1` (which bypassed the check) still broke rendering on stock `0762.43` across all 3 tests: `fa-drivercheck` drew blank `64,64,64` squares after cell `(0,0)`, MC `1.12.2` rendered only a tiny corner panorama box, and MC `1.21.4` rendered only the solid red clear screen.
    - Every `VK_KHR_maintenance5`-capable driver tested (**Qualcomm `v886.6`**, **Banner Turnip `v27.0.0`**, **Mojo built-in Turnip**) rendered MC `1.12.2` and `1.21.4` normally; **JimVulkan PanVK `v27.0.0-devel-r8`** and **RADV** also expose `VK_KHR_maintenance5` (upstream PanVK supports `maint5` on `v10+` since Mesa 25.2 and `v6-7` since Mesa 26.3.0).
- **Architectural Decision (Zero-Compromise Clean Mesa + Split Zink Gate):**
  - Keep Mesa `26.3.2` 100% upstream-clean on Zink (no `maint5` revert patches, no `libhybris` compat shim overhead on Turnip / PanVK / RADV / QCOM `v886.6+`).
  - **App-Phase UI Gating Contract (Phases 3–4):**
    - `FA_BACKEND_ZINK_SYSTEM` ("System Vulkan / Zink"): Run `fa_zink_check_vk_caps()` against the system Vulkan physical device at probe time. If rejected (e.g., stock Qualcomm `0762.43` lacking `VK_KHR_maintenance5`), hide/disable the System Zink toggle with the exact missing-extension reason and recommend **Freedreno KGSL** (Adreno), **LTW (Native / ANGLE)**, or **Zink (Custom Driver)**.
    - `FA_BACKEND_ZINK_CUSTOM` ("Custom Vulkan Driver / AdrenoTools"): Keep available on ALL Vulkan 1.1+ API 28+ devices (Adreno, Mali, Xclipse, PowerVR) even when `FA_BACKEND_ZINK_SYSTEM` is gated off — never lock users out of Turnip, PanVK, RADV, or Qualcomm `v886.6+`. Run `fa_zink_check_vk_caps()` against the loaded custom driver via `fa-drivercheck zink-probe` / pre-flight check before `eglInitialize`.
    - `FA_BACKEND_FREEDRENO_KGSL`: Hardware-gated to Adreno + accessible `/dev/kgsl-3d0` (hidden on Mali/Xclipse/PowerVR).
    - `FA_BACKEND_LTW_NATIVE` / `FA_BACKEND_LTW_ANGLE`: Available on any GLES 3.0+ device (ANGLE requires detected system/external ANGLE).
- **OnePlus 12 Baseline `fa-speedtest 1280x720` (DXT5, 2026-12-19):**
  - Mesa `26.3.2` Freedreno KGSL (`FD750`): `12835 frames in 2735 ms` (`~0.213 ms/frame`).
  - Patched LTW (Native GLES 3, Adreno 750): `8448 frames in 1531 ms` (`~0.181 ms/frame`).
- **Hardware Verification Matrix & Mali Reminder (Phase 2E / Phase 3+):**
  - **OnePlus 12 (`waffle`, primary Termux dev device)** — Snapdragon 8 Gen 3, Adreno 750, 16 GB RAM.
  - **Dark's POCO X6 Pro (light-to-heavy CLI helper when online; keep test bundles small, no multi-GB downloads)** — MediaTek Dimensity 8300 Ultra, **Mali-G615 MC6** (Valhall CSF `v10`, 12 GB RAM): **REMINDER** — live-verify stock Mali Vulkan `zink-probe`, JimVulkan PanVK `v27.0.0` `zink-probe` + `fa-drivercheck` + `fa-speedtest`, and Patched LTW to confirm the Mesa `26.3` gate never falsely blocks PanVK or compatible Mali drivers.
  - **Family Snapdragon 8 Gen 2 device (Adreno 740, occasional Termux access)** — borrow only when strictly needed to verify KGSL, Turnip, QCOM blobs, and LTW on a second Adreno generation.
  - **Family Lava Blaze 2 5G (MediaTek Dimensity 6020, Mali-G57 MC2, Valhall JM `v9`, 4–6 GB RAM, occasional Termux access)** — borrow only when strictly needed for stock Mali `v9` `zink-probe`, JimVulkan PanVK `v9`, Patched LTW, and low-RAM ASTC 4x4 / Low-sprite stress checks.
  - **Factorio-player friend (SoC TBD, light Termux + Phase 3+ APK tester)** — may run a few CLI commands and test real Factorio gameplay in the app phase.
  - **Friend's Dimensity 8450 device (Mali-G720 MC7, Arm 5th-gen GPU, Vulkan 1.3)** — not a Termux tester; only ask for APK testing in Phase 3+ if specifically needed.

## 10. Phase 2 Step 2E: 4-GPU Live Benchmark Matrix & Proven Fixes (Verified 2026-12-19)
- **Commits & Green CI:** `a0c70a9` (`native-android-arm64` CI artifact upload), `36d594a` (`fa_mojoexec_preload_vulkan_if_requested()` before `zink-probe` + `fa_exit_clean()` `_exit()` for custom Vulkan blobs), `906212a` (`vulkan.adr*`/`vulkan.ad[0-9]*` soname & `meta.vendor` detection + 4-GPU regression tests) -> Native CI `50527419979` green.
- **Proven Hardware Bugs Fixed in Step 2E:**
  - `drivercheck.c` ran `run_zink_preflight()` before `fa_egl_open()` preloaded `mojoexec`, causing `zink-probe` to probe stock Vulkan instead of custom drivers -> split Vulkan preload out of `fa_egl_open()`.
  - QCOM `v886.6` (`vulkan.adr886.so`) completed rendering cleanly then `SIGSEGV`'d inside `vkbhidlbase.so+0x7b8d4` (`BufferedTextOutput::~BufferedTextOutput`, `FINI_ARRAY`) during `exit()` -> `fa_exit_clean()` uses `fflush(NULL); _exit(rc);` when a custom Vulkan blob is loaded (same pattern as Factorio runtime).
  - `gpu_gating.c` missed abbreviated Adreno sonames (`vulkan.adr886.so`, `vulkan.ad891.so`) -> added `is_abbreviated_adreno_soname()` + `meta.vendor` fallback.
- **Live 4-Device Offscreen Verification (`fa-drivercheck` / `fa-speedtest`, provisional baseline only — lock final defaults on live Factorio in Phase 3/5):**
  - **OnePlus 12 (`CPH2573`, Adreno 750, Android 17 / SDK 37):**
    - Stock QCOM `0762.43`: gated off cleanly (`exit=2`, missing `VK_KHR_maintenance5`).
    - `Freedreno KGSL` (`MESA_LOADER_DRIVER_OVERRIDE=kgsl`, `FD750`, `15204 MB`): `drivercheck` + `textures` (`copies=1`) + `gl_layer` (HALF & ASTC `uploads`) PASS; `speedtest` `1920x1080` `9520f/4463ms`, `1280x720` `11524f/2330ms` (`DXT5`).
    - `Patched LTW Native GLES 3.2`: `drivercheck` + `textures` (`S3TC/RGTC/BPTC yes`) + `gl_layer` (HALF & ASTC) PASS; `speedtest` `1920x1080` `4422f/1567ms`, `1280x720` `8898f/1532ms` (`DXT5`).
    - `Patched LTW + System ANGLE` (`/system/lib64/libEGL_angle.so`, QCOM `512.762.43`): `drivercheck` PASS, drops `S3TC` (uncompressed); `speedtest` `1920x1080` `7710f/3080ms`, `1280x720` `8659f/1874ms`.
    - `Zink + Turnip v27.0.0-20261216-Banners-AIO`: `zink-probe` (`Vulkan 1.4`) + `drivercheck` (`11403 MB`) + `textures` (`draws=1 comesBack=1 copies=1 takes=64/64`) + `gl_layer HALF` PASS; `speedtest` `1920x1080` `3157f/1604ms`, `1280x720` `5182f/1564ms` (`DXT5`).
    - `Zink + QCOM v886.6` (`vulkan.adr886.so`): `zink-probe` (`Vulkan 1.3`) + `drivercheck` (`19300 MB`) + `textures` (`draws=1 comesBack=1 copies=1`) PASS; `speedtest` `1920x1080` `2857f/1549ms`, `1280x720` `5127f/1534ms` (`DXT5`, `exit=0`).
  - **Lava Blaze 2 5G (`LAVA LXX507`, Dimensity 6020 `mt6833`, Mali-G57 MC2 `Valhall JM v9`, Android 14 / SDK 34):**
    - Stock Vulkan 1.1: gated off (`VK_KHR_maintenance5`, `dynamic_rendering`, `nullDescriptor`; `BC no`).
    - `Patched LTW Native GLES 3.2`: uncompressed `1920x1080` `2557f/5786ms`, `1280x720` `4894f/3987ms`; `gl_layer` ASTC 4x4 `uploads` PASS (`4096x4096` kept as ASTC 4x4, `4096 pieces read right`).
    - `Zink + PanVK v1.7.0 r11` (`libvulkan_panfrost.so`, `Mesa 27.0.0-devel`): `zink-probe` (`Vulkan 1.4`) + `drivercheck` (`4254 MB`) + `textures` (`BC yes`, `draws=1 comesBack=1 copies=1 takes=64/64`) + `speedtest 1280x720` (`DXT5`, `148f/1689ms`) PASS, zero panic.
  - **POCO X6 Pro (`2311DRK48G`, Dimensity 8300-Ultra `mt6897`, Mali-G615 MC6 `Valhall CSF v10`, Android 16 / SDK 36):**
    - Stock Vulkan 1.3: gated off (`VK_KHR_maintenance5`, `nullDescriptor`; `BC no`).
    - `Patched LTW Native GLES 3.2`: uncompressed `1920x1080` `3907f/2155ms`, `1280x720` `5834f/3019ms`; `gl_layer` ASTC 4x4 `uploads` PASS; System ANGLE (`Vulkan 1.3.247`) works without S3TC/RGTC.
    - `Zink + PanVK v1.7.0 r11`: `zink-probe` (`Vulkan 1.4`) + `drivercheck` (`8492 MB`) + `textures` (`BC yes`, `draws=1 comesBack=1 copies=1 takes=128/64`) + `speedtest 1280x720` (`DXT5`, `737f/2463ms`) PASS, zero panic.
  - **Samsung Galaxy S22 Ultra (`SM-S908B`, Exynos 2200 `s5e9925`, Samsung Xclipse 920, Android 16 / SDK 36):**
    - Stock Vulkan 1.3: gated off (`VK_KHR_maintenance5`; `BC some`).
    - `Patched LTW`: stock GLES is already `ANGLE ((Samsung Xclipse 920) on Vulkan 1.3.279)` (hide redundant ANGLE toggle); uncompressed `1920x1080` `6735f/6149ms`, `1280x720` `6488f/7016ms`; `gl_layer` ASTC 4x4 `uploads` PASS.
    - `Zink + RADV Xclipse v1.9.5` (`vulkan.radeon.so`, `Mesa 27.0.0-devel-1fb017b`): `zink-probe` (`Vulkan 1.4`, `RADV VANGOGHLITE`) + `drivercheck` (`8256 MB`) + `textures` (`BC yes`, `draws=1 comesBack=1 copies=1 takes=64/64`) + `gl_layer HALF` + `speedtest` (`DXT5`, `1920x1080` `1182f/1556ms`, `1280x720` `2591f/1529ms`) PASS.
