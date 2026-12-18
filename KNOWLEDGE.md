# KNOWLEDGE.md — Verified Engineering Reference ("ROM")
# WARNING TO AGENTS: Never trust this file blindly. Treat it as a dated index of verified
# findings to avoid redundant research, and ALWAYS re-verify live files, symbols, and
# upstream commits on disk/network before editing or patching code.
# Excluded from pack-factorio-android.txt; read on demand only. Updated at phase boundaries.

Last Updated: 2026-12-18 (End of Phase 0 — Deep Research Gate)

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
  - Strategy: CI-build upstream Mesa 27.x with `whitebelyash`'s Android ANW/Kopper/`mojoexec` patches + `lfdevs`'s KGSL fixes (`zink,freedreno,llvmpipe`); optionally test Mojo `nightly` `.so` as pinned bringup baseline.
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
