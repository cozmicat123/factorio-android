# KNOWLEDGE.md — Verified Engineering Reference ("ROM")
# Treat as a dated index of verified findings; always re-verify live files, symbols, and
# upstream commits before editing or patching code. Excluded from pack-factorio-android.txt.

Last Updated: 2026-12-23 (Kit Audit & Supersession Cleanup — synced through code head 0079cd8)

## 1. Maintainer & Target Baseline (Verified 2026-12-18)
- Device: OnePlus 12 (`CPH2573`), Android 17 (`SDK 37`), kernel `6.1.177`, unrooted (`u:r:untrusted_app_27`), `/dev/kgsl-3d0` `crw-rw-rw-`, `/system/bin/linker64` present.
- Termux tools verified installed: `gh` (authenticated), `git`, `curl`, `python3`, `readelf`, `patchelf`, `objdump`, `nm`, `tar`, `xz`, `unzip`, `clang`, `cmake`, `ninja` (`file` and `shellcheck` absent locally; CI runs `shellcheck`).
- Free storage: ~292 GB available on `/data/user/0` & `/storage/emulated`.
- Public target: Unrooted Android `arm64-v8a` (`minSdk 29`), Adreno + Mali + PowerVR + Xclipse; zero `proot`/VM/X11/`libhybris` overhead; zero telemetry.

## 2. Factorio Linux arm64 Binary Ground Truth (Verified 2026-12-18)
- Official demo URL: `https://factorio.com/get-download/stable/demo/linux-arm64` -> `factorio-demo_linux-arm64_2.1.23.tar.xz` (`1,407,563,136` bytes).
- Binary path inside archive: entry #1 `factorio/bin/arm64/factorio` (`259,834,460` bytes; SHA256 `d97008145b951300fab38bc1ce6a89c601507208e38bd6a9c1cef775da0d13ea`).
- ELF header: ELF64 AArch64 `ET_DYN` (PIE), interpreter `/lib/ld-linux-aarch64.so.1`, `GNU_STACK` RW, `GNU_RELRO` present, `.symtab` retained (includes `main @ 0x351ab10`, `SDL_InitDynamicAPI @ 0x35db8c8`, `SDL_*_REAL`).
- `DT_NEEDED` (only 3): `libresolv.so.2`, `libm.so.6`, `libc.so.6` (`GLIBC_2.17` through `GLIBC_2.38`).
- Runtime `dlopen` strings observed: `libGL.so.1`, `libEGL.so.1`, `libGLESv2.so.2`, `libvulkan.so.1`, `libX11.so.6`, `libwayland-client.so.0`, `libasound.so.2`, `libpulse.so.0`, `libpipewire-0.3.so.0`.
- Official SDL3 hook: embeds SDL3 with `SDL3_DYNAMIC_API` (`SDL_InitDynamicAPI` -> `SDL_DYNAPI_entry`). Setting `SDL3_DYNAMIC_API=/path/to/libSDL3_bridge.so` hands over windowing, GL context, audio, and input without modifying Factorio binaries or hooking internal C++ offsets.

## 3. Linux glibc -> Android Bionic ABI Gap (Verified 2026-12-18)
- Undefined dynamic symbols in Factorio 2.1.23: `437` total; Android 17 Bionic (`/system/lib64/libc.so` + `libm.so` + `libdl.so`) exports `1777` symbols -> exact missing count = `49`:
  `__ctype_b_loc`, `__ctype_tolower_loc`, `__duplocale`, `__errno_location`, `__freelocale`, `__getauxval`, `__h_errno_location`, `__isoc23_fscanf`, `__isoc23_sscanf`, `__isoc23_strtol`, `__isoc23_strtoll`, `__isoc23_strtoul`, `__isoc23_strtoull`, `__isoc23_vsscanf`, `__isoc23_wcstol`, `__isoc99_sscanf`, `__iswctype_l`, `__libc_single_threaded`, `__libc_start_main`, `__newlocale`, `__nl_langinfo_l`, `__sigsetjmp`, `__strcoll_l`, `__strftime_l`, `__strtod_l`, `__strtof_l`, `__strxfrm_l`, `__towlower_l`, `__towupper_l`, `__uselocale`, `__wcscoll_l`, `__wcsftime_l`, `__wcsxfrm_l`, `__wctype_l`, `__xpg_basename`, `__xpg_strerror_r`, `_dl_find_object`, `bcmp`, `bind_textdomain_codeset`, `bindtextdomain`, `dgettext`, `getcontext`, `gettext`, `makecontext`, `malloc_trim`, `pthread_setcanceltype`, `res_nquery`, `secure_getenv`, `setcontext`.
- Verified Android 17 Bionic AArch64 struct sizes/offsets:
  `pthread_t=8`, `pthread_mutex_t=40`, `pthread_cond_t=48`, `pthread_rwlock_t=56`, `pthread_attr_t=56`, `sem_t=16`, `sigset_t=8`, `jmp_buf=256`, `sigjmp_buf=264`, `struct stat=128 (st_size@48, st_mtim@88)`, `struct statvfs=112`, `struct dirent=280 (d_name@19)`, `struct addrinfo=48 (ai_addr@32, ai_next@40)`, `struct rlimit=16`, `struct tm=56`.
- Six verified ABI divergences handled in `native/core/` on top of pinned `Yarpopcat08/BionicExtras`:
  1. **Local-exec TLS (`mrs Xn, tpidr_el0`):** Redirected to a per-thread fake TLS block stored in a free Bionic TLS slot (`TLS_SLOT_APP=2`, ~53 accesses/tick).
  2. **`struct addrinfo` & `EAI_*`/`AI_*`:** Translates field order (`ai_addr` vs `ai_canonname`) and flag/error enums across `getaddrinfo`/`freeaddrinfo`/`gai_strerror`/`getnameinfo`.
  3. **`struct sigaction`:** Translates 128-byte glibc `sigset_t` to 8-byte Bionic `sigset_t` and strips glibc `SA_RESTORER` (`0x04000000`).
  4. **`sysconf(_SC_*)`:** Translates glibc `_SC_*` enum values to Bionic constants.
  5. **`libstdc++` GNU locale model:** Emulates glibc `struct __locale_struct` (`ctype_b`, `ctype_tolower`, `ctype_toupper`, `names[13]`).
  6. **`__cxa_thread_atexit_impl`:** Passes loader's `&__dso_handle` so Bionic does not abort on unknown `soinfo`.
  - Additional shims: `/proc/self/exe` redirection, `dlopen` stripping `RTLD_DEEPBIND` (`0x8`), loader-aware `_dl_find_object`/`dl_iterate_phdr`/`dladdr`, static `mimalloc`, and `_exit(rc)` on game termination so destructors do not unload EGL while hwui draws.

## 4. Upstream Ecosystem & Graphics Research (Verified 2026-12-18; Updated 2026-12-23)
- **`MojoLauncher/mojoexec` (`52e770a6`, 20 KB `.so`):** GPU-agnostic custom Vulkan & EGL loader via Android linker namespace bypass (`nsbypass`), `liblinkerhook.so` -> `libmjlvlk.so`, `libfopenhook.so` (`ENABLE_QGL_REDIRECT` + `setQglConfigPath` for Qualcomm `qgl_config.txt`), `MojoExec.prepareEgl`, and CPU big-core affinity.
- **Unified AdrenoTools `.zip` importer (`SDK_INT >= 28`):**
  - **Turnip (Adreno 6xx–8xx):** `Turnip-v27.0.0-20261215-r2-Banners-AIO.zip` (`3ce7068f30`, `2.28x` faster `vkCmdBindPipeline` than Mojo built-in Mesa 26.3.1 Turnip; `tp_ubwc_flag_hint` is A740/OneUI-only, OFF on A750).
  - **Qualcomm proprietary blobs (e.g. `v886.6`, `vulkan.adr886.so`):** Supported via `mojoexec` + optional `qgl_config.txt` redirect.
  - **Mali PanVK:** Both `zenithblue-oss/panvk-kbase-android` (`v26.3.1`, `Mesa-PanVK-Android-v26.3.1-795ca7ff-adrenotools.zip`, carries Valhall `jm-v9 024` cache-clean fix; used by PocketFoundry with `DRIRC_CONFIGURATION=pan_enable_vertex_pipeline_stores_atomics=false`, `PANVK_KBASE_TILER_IR=0`, `PANVK_KBASE_HEAP_CHUNKS=10,400`) and `JimVulkan/mali-panvk` (`Mesa 27.0.0-devel-f434375`) load via `mojoexec` (`libvulkan_panfrost.so`).
  - **Samsung Exynos RADV (`JimVulkan/radv-xclipse v1.9.5`):** AdrenoTools `.zip` (`vulkan.radeon.so`) with native BC textures.
- **Khronos Timeline Semaphore Layer & No Legacy Zink:** Ship `libVkLayer_khronos_timeline_semaphore.so` so Vulkan 1.1 drivers gain `VK_KHR_timeline_semaphore`; do not maintain a frozen Mesa 23.0.4 (`Legacy Zink`) fork.
- **`MojoLauncher/MojoSDL` (`b997051f`, SDL `3.5.0`):** Integrates `mojoexec`, desktop cursor warp, offscreen multi-windowing, built-in `AAudio` + `OpenSL ES`. Android builds disable `SDL_DYNAMIC_API` -> `libSDL3_bridge.so` provides `SDL_DYNAPI_entry` (`1315` slots). Use `SDL_ANDROID_LOW_LATENCY_AUDIO=0` (normal mode: 29 ms/s vs 119 ms/s CPU) + `SDL_AUDIO_DEVICE_SAMPLE_FRAMES=2048`.
- **Mesa `26.3.2` CI build (`zink,freedreno` KGSL, static `libdrm`, no `llvmpipe`):** Built from official Mesa `26.3.2` (`a517285df2`) with rebased `whitebelyash/mesa-unified` Android ANW/Kopper/`mojoexec`/KGSL patches (`01`–`04`), our KGSL `kgsl_pipe_wait` ms-timeout fix (`05`), and the 6-line FIFO present-mode fallback (`10-0002`). Khronos timeline layer and PocketFoundry `10-0003`..`10-0006` patches removed (redundant behind `VK_KHR_maintenance5` gate). Do NOT ship Mojo `justicia-h2`'s `libEGL_mesa.so` (contains anti-reuse frame throttling / surface corruption).
- **`MojoLauncher/LTW` (`ec0e899247`, LGPL-3.0, 1.6 MB `.so`):** Native GLES only (`LTW · ANGLE` dropped in `0079cd8`). Carries 7 Factorio patches from `JulioFerrero/pocket-foundry-drivers` + 1 Mali DDK fix:
  1. `ltw-shader-source-pieces.patch` (advance `offset` in multi-string `glShaderSource`).
  2. `ltw-bool-vector-from-one-bool.patch` (fix `bvec4(b)` printing in `sprite_light.frag`).
  3. `ltw-index-trees-only-for-outputs.patch` (avoid lowering uniform array indexing to if-trees; cuts `turret-ranges.frag` 418 KB -> 1 KB).
  4. `ltw-discard-new-storage.patch` (convert first `GL_MAP_UNSYNCHRONIZED_BIT` after `glBufferData(NULL)` to `GL_MAP_INVALIDATE_BUFFER_BIT`).
  5. `ltw-vector-comparisons.patch` (fix `operator_vec_glsl_strs` indexing so `equal()` does not print `lessThanEqual()`).
  6. `ltw-sampler-lod-bias.patch` (route `GL_TEXTURE_LOD_BIAS` to `GL_QCOM_texture_lod_bias` on Adreno, drop silently elsewhere).
  7. `ltw-bc-read-back.patch` (shadow BC uploads in unlinked file for `glGetCompressedTexImage`/`glGetTexImage` self-test + rewrite empty `glTexImage2D(BC)` to `glCompressedTexImage2D`).
  8. `ltw-mali-no-timer-query.patch` (disable `GL_EXT_disjoint_timer_query` on proprietary ARM Mali DDK where `glQueryCounterEXT` leaks Pool 2 transfer slots on untouched/surfaceless FBOs and deadlocks `eglDestroyContext`; drop if upstream `MojoLauncher/LTW` disables or gates Mali timer queries).
- **`MobileGlues` policy (Updated 2026-12-23):** Excluded from core APK to avoid `glslang`+`SPIRV-Cross` binary bloat and a 14-patch maintenance surface (`pocket-foundry-drivers` uses MobileGlues + `bc4-bc5-as-eac` on Mali and restricts `LTW` to `*Adreno*`). Phase 2B decides whether Mali LTW is cleanly fixable or whether to offer a Bionic MobileGlues `.zip` as an optional external download/import.

## 5. Critical Engine, GPU, Memory, Input & Storage Pitfalls (Audited from PocketFoundry + FNative; Updated 2026-12-23)
- **No `android:isGame` / `appCategory="game"`:** OEM game modes throttle CPU clocks, halving Factorio's single-threaded simulation (`16.8` vs `29.7 UPS`). Verified by `android-apk-ci.yml`.
- **Storage (Zero Root, Zero FUSE Penalty):** Unpack and run Factorio + atlas caches in `getFilesDir()`. Expose `saves/`, `mods/`, `config/`, `blueprints/`, `scenarios/` via `GameFilesProvider` (`DocumentsProvider`; no `MANAGE_EXTERNAL_STORAGE` declared). Strip archive symlink escapes, refuse headless server archives, deduplicate `mod (1).zip`, strip `.tmp.zip`, and unpack `.tar.xz` with multithreaded native `liblzma` (`lzma_stream_decoder_mt`).
- **GPU/Texture/Memory traps:**
  - Non-BCn GPUs (Mali/PowerVR): `libfactorio_gl_layer.so` intercepts uncompressed `GL_RGBA`/`GL_UNSIGNED_BYTE` atlases (`>= 4096px`) and sprites into ASTC 4x4 with an on-disk block cache (`cache/astc`), avoiding 4x raw RGBA8 VRAM bloat (`gl_layer.c` does not transcode BC4/BC5 to EAC).
  - Adreno BC readback: `glCopyImageSubData` on full 8192px BC level corrupts blocks -> chunk 64x64 blocks; non-multiple-of-4/8 edge blocks on Adreno GLES can hit `GL_INVALID_OPERATION (0x502)`.
  - OpenGL version: Factorio requests OpenGL 4.1 while using <= 3.3 features -> `gl_layer.c` requests 3.3 and reports 4.1 when needed.
  - Memory & ADPF: Default `low-vram-mode=true`; support High/Medium/Low (half-size BC atlas) sprite tiers; activate ADPF hints only during factory ticks (off during map load, else 2x slower load; back off after 8 refusals); run `fa-drivercheck` before first launch.
- **Input, Lifecycle, UI & Languages (Phase 3–4):**
  - Filter fake gamepads (require real `AXIS_X/Y` or `AXIS_HAT_X/Y`); coalesce cursor redraws to ~16 ms; inject large blueprints via SDL clipboard (avoids Gboard ANR > 20k chars); auto-show IME only on recent tap/key focus; call `finishAndRemoveTask()` before restarts; keep paused sessions alive via Foreground Service (`specialUse`).
  - Dual controls (Phase 4): Gamepad + Mouse & Keys (WASD stick, sticky Shift/Ctrl, trackpad box, context sets, layout editor) with hardware controller/KB+M auto-hide.
  - Stack: **C17** native core (minimal C++17 for upstream `astcenc`) + **Kotlin** app shell + 4 Java runtime/JNI bridges (JVM 17 target, `minSdk 29`, R8 minification, flat sharp-cornered classic Android Views, zero Compose/Material 3).

## 6. Phase 1 Build, Loader & CI Ground Truth (Verified 2026-12-18; Updated 2026-12-23)
- **Pinned submodules (kept untouched):** `third_party/BionicExtras` (`2e8a3741`), `third_party/mimalloc` v3.7.2 (`d152301e`, static, `MI_OVERRIDE=OFF`, `MI_OPT_ARCH=OFF`), `third_party/mojoexec` (`52e770a6`), `third_party/MojoSDL` (`b997051f`, `1315` dynapi entries), `third_party/astc-encoder` v5.7.1 (`0affb51a`).
- **Build & Bionic ABI lessons:**
  - Termux CMake sets `ANDROID=1` without `ANDROID_ABI`; pass `-DANDROID_ABI=arm64-v8a` locally for `BionicExtras`.
  - Keep `CMAKE_C_EXTENSIONS ON` (`BionicExtras/ucontext` GNU `asm`), inject `-include stdbool.h` onto `mojoexec` from top-level `CMakeLists.txt`, `_Alignas(64)` on `_Thread_local g_cur_locale` (executable `PT_TLS >= 64`), `.section .note.GNU-stack,"",%progbits` in `tls_slow.S`, and `-Wl,-z,max-page-size=16384` globally (16 KB page alignment).
  - Avoid piping `llvm-readelf` directly into `grep -q` under `set -o pipefail` (`EPIPE` exit `74`).
- **On-device smoke & headless benchmarks (OnePlus 12, Android 17, unrooted Termux):**
  - Factorio `2.1.23` demo `arm64`: `370248` rela, `422` jmprel, `298` TLS sites patched, `0` unresolved; `--version` & `--create` pass.
  - Factorio `2.1.25` headless `space-age` `arm64`: `372915` rela, `422` jmprel, `299` TLS sites patched, `0` unresolved; 2x 1000-tick `--benchmark` pass (`0.306 ms` / `0.323 ms` avg, checksum `2957781511`).
- **Rejected BCn/wrapper alternatives:** `leegao/bcn_layer` (Vulkan-only, no cross-launch disk cache, doesn't fix stock Mali Zink gaps) and `Pipetto-crypto` wrapper (container/X11 quirks, redundant with PanVK + `gl_layer`).
- **Active CI Workflows (`.github/workflows/`):**
  - `native-ci.yml`: `bash -n`, `shellcheck -S error`, YAML check, secret/binary guard, host ASan+UBSan (`-fno-sanitize-recover=all`) for `test_sdl3_bridge`, `test_gl_layer`, and `test_gpu_gating`, NDK 27 `-Werror` + `clang-tidy`, strict `DT_NEEDED`/16 KB/NX/TLS ELF audits.
  - `graphics-backends.yml`: `ccache` + SHA-keyed `actions/cache@v5` builds for Mesa `26.3.2` and patched `LTW` with ELF/symbol audits.
  - `android-apk-ci.yml`: Gradle cache, JUnit tests (`BackendPlannerTest`, `StorageAndSentinelTest`), `:app:lintDebug`, Debug & R8 Release APKs, and `zipalign -c -P 16 -v 4`.

## 7. Phase 2 Steps 2A–2B Ground Truth (Verified 2026-12-18 to 2026-12-19)
- **Step 2A (`c2e7619`, Native CI `50344116545`):** `MI_OPT_ARCH=OFF` in `CMakeLists.txt` (baseline `arm64-v8a` + NDK `-moutline-atomics`); `abi_overrides.c` API-29 fallbacks (`pthread_cond_clockwait`, `posix_spawn_file_actions_addchdir_np`) and 11 offline Steamworks stubs.
- **MojoLauncher `justicia-h2` `.so` audit:** `libEGL_mesa.so` (`425db52bb4`) imports `arc4random_buf`/`nanosleep`/`environ` (anti-reuse fingerprint of `whitebelyash/mesa-unified@26.2-ci` `5e1745222f`/`f66376686b`) -> never ship it.
- **Step 2B (`7885c33`, Graphics CI `50346738289`):** All 19 patches pass `patch --fuzz=0` (9 Mesa `26.3.2`, 7 `LTW` `0d2adfb`, 3 `Vulkan-ExtensionLayer` `1.4.370.0`). Build scripts in `scripts/graphics/` (`mesa-android.crossfile`, `build-mesa.sh`, `build-ltw.sh`, `build-timeline.sh`) verified via `diff -u` against `.cache/upstream-ref/`.
- **Audited ARM64 artifacts (16 KB aligned, NX stack, zero `TEXTREL`/`libc++_shared.so`):** `libEGL_mesa.so` (`380K`, `4f848ffd02`), `libgallium_dri.so` (`21M`, `36be3d3e6f`), `libVkLayer_khronos_timeline_semaphore.so` (`323K`, `3f6650603a`), `libltw.so` (`1.6M`, `878b332d65`). Harmless dead `bool ret = true;` in `patches/mesa/04` (`src/loader/loader.c:308`).

## 8. Phase 2 Step 2C & UX/Surface Decisions (Verified 2026-12-19; Updated 2026-12-23)
- **Step 2C (`9d0bfcd`, Native CI `50445134389`):** Pinned `third_party/astc-encoder` `5.7.1` (`ASTCENC_NEON=1`, no SVE/dotprod); adapted `pocket-foundry@7bb35b37` (`pocketfoundry-low.c` + headers) into `native/gl_layer/` (`libfactorio_gl_layer.so`, GPL-3.0, `-Wl,--exclude-libs,ALL`, `-Wl,--version-script=gl_layer.map`, `FactorioAndA4` fast-start marker, `if (count > 1) qsort(...)` UBSan fix). Host ASan+UBSan tests (`mock_gl.c`, `test_gl_layer.c`) pass.
- **Locked Surface & Settings Decisions:**
  - **No `TextureView` / ASR:** Stay on `MojoSDL` `SurfaceView` (confirmed on-device that `TextureView` causes 90-deg pre-rotation flip & double-compositing).
  - **Settings & Gating:** Hybrid of PocketFoundry gameplay/memory presets (Sprite Quality, ASTC 4x4 cache, Light Graphics, Light Loading, Fast Start, FPS cap) + MojoLauncher driver/resolution plumbing (Resolution Scale, unified AdrenoTools `.zip` importer, `qgl_config.txt`, Big-Core Affinity; `LTW · ANGLE` dropped in `0079cd8`).

## 9. Phase 2 Step 2D: Mesa 26.3 Zink Baseline Gating & Hardware Matrix (Verified 2026-12-19; Updated 2026-12-23)
- **Root Cause (Mesa `26.2.0+` Zink `gl21_baseline`):** Upstream MR `!41729` made `VK_KHR_maintenance5` unconditionally mandatory alongside `maintenance1`, `create_renderpass2`, `dynamic_rendering`, `descriptor_update_template`, `timelineSemaphore`, and `robustness2.nullDescriptor`. Release builds (`-Db_ndebug=true`) strip `debug_printf`, failing `eglInitialize` silently with `0x3001` on vendor blobs lacking `maint5`.
- **Empirical proof (OnePlus 12 stock Qualcomm `0762.43`, Vulkan 1.3.128, `maint1`–`4` only):** Untouched Mesa `26.3.2` Zink fails `0x3001`; Mojo's bypassed `26.3.1` rendered broken output across `fa-drivercheck` and MC `1.12.2`/`1.21.4`; all `maint5`-capable drivers (QCOM `v886.6`, Turnip `v27.0.0`, PanVK, RADV) rendered normally.
- **Split Zink Gate Contract:**
  - `FA_BACKEND_ZINK_SYSTEM`: Probed via `fa_zink_check_vk_caps()`; gated off with exact missing-extension reason when stock Vulkan lacks required extensions.
  - `FA_BACKEND_ZINK_CUSTOM`: Available on all Vulkan 1.1+ API 28+ devices regardless of system Vulkan gate; pre-flight checked via `fa-drivercheck zink-probe`.
  - `FA_BACKEND_FREEDRENO_KGSL`: Hardware-gated to Adreno + accessible `/dev/kgsl-3d0`.
  - `FA_BACKEND_LTW_NATIVE`: Available on any GLES 3.0+ device (`FA_BACKEND_LTW_ANGLE` removed in `0079cd8`).
- **OnePlus 12 Baseline `fa-speedtest 1280x720` (DXT5, 2026-12-19):** Freedreno KGSL `12835f/2735ms` (`~0.213 ms/f`), Patched LTW `8448f/1531ms` (`~0.181 ms/f`).

## 10. Phase 2 Step 2E: 4-GPU Live Benchmark Matrix & Proven Fixes (Verified 2026-12-19)
- **Commits & Green CI:** `a0c70a9`, `36d594a` (`fa_mojoexec_preload_vulkan_if_requested()` before `zink-probe` + `fa_exit_clean()` `_exit()` for custom Vulkan blobs), `906212a` (`vulkan.adr*`/`vulkan.ad[0-9]*` soname & `meta.vendor` detection + 4-GPU regression tests) -> Native CI `50527419979` green.
- **Proven Hardware Bugs Fixed:** (1) `drivercheck.c` ran `zink-probe` before preloading `mojoexec`; (2) QCOM `v886.6` `SIGSEGV`'d inside `vkbhidlbase.so+0x7b8d4` on `exit()` -> `fa_exit_clean()` uses `_exit(rc)`; (3) `gpu_gating.c` missed abbreviated Adreno sonames (`vulkan.adr886.so`, `vulkan.ad891.so`).
- **Live 4-Device Offscreen Verification (`fa-drivercheck` / `fa-speedtest`, provisional baseline — lock final defaults on live Factorio):**
  - **OnePlus 12 (`CPH2573`, Adreno 750, Android 17 / SDK 37):** Stock QCOM `0762.43` gated (`exit=2`, missing `maint5`). `Freedreno KGSL` (`FD750`, `15204 MB`) PASS `1080p 9520f/4463ms`, `720p 11524f/2330ms`. `LTW Native GLES 3.2` (`S3TC/RGTC/BPTC yes`) PASS `1080p 4422f/1567ms`, `720p 8898f/1532ms`. `Zink + Turnip v27.0.0-Banners-AIO` (`11403 MB`, `BC yes`) PASS `1080p 3157f/1604ms`, `720p 5182f/1564ms`. `Zink + QCOM v886.6` (`19300 MB`, `BC yes`) PASS `1080p 2857f/1549ms`, `720p 5127f/1534ms`.
  - **Lava Blaze 2 5G (`LXX507`, Dimensity 6020, Mali-G57 MC2 `Valhall JM v9`, Android 14 / SDK 34):** Stock Vulkan 1.1 gated (`maint5`, `dynamic_rendering`, `nullDescriptor`, `BC no`). `LTW Native GLES 3.2` PASS `1080p 2557f/5786ms`, `720p 4894f/3987ms` + ASTC 4x4 `uploads` PASS (`4096 pieces read right`). `Zink + PanVK v1.7.0 r11` (`4254 MB`, `BC yes`) PASS `720p 148f/1689ms`.
  - **POCO X6 Pro (`2311DRK48G`, Dimensity 8300-Ultra, Mali-G615 MC6 `Valhall CSF v10`, Android 16 / SDK 36):** Stock Vulkan 1.3 gated (`maint5`, `nullDescriptor`, `BC no`). `LTW Native GLES 3.2` PASS `1080p 3907f/2155ms`, `720p 5834f/3019ms` + ASTC 4x4 PASS. `Zink + PanVK v1.7.0 r11` (`8492 MB`, `BC yes`) PASS `720p 737f/2463ms`.
  - **Samsung Galaxy S22 Ultra (`SM-S908B`, Exynos 2200, Xclipse 920, Android 16 / SDK 36):** Stock Vulkan 1.3 gated (`maint5`, `BC some`). `LTW` (stock GLES is already ANGLE) PASS `1080p 6735f/6149ms`, `720p 6488f/7016ms` + ASTC 4x4 PASS. `Zink + RADV Xclipse v1.9.5` (`8256 MB`, `BC yes`) PASS `1080p 1182f/1556ms`, `720p 2591f/1529ms`.
### Proprietary Driver Debugging Playbook (Mali / Adreno / Xclipse)
1. **Trap, don't guess:** On hangs/leaks in closed vendor blobs (`libGLES_mali.so`, `vulkan.adreno.so`), attach a minimal ARM64 `ptrace` breakpoint watcher (`BRK` + single-step) on the stalled allocator/semaphore to capture the exact offending GL/GLES/Vulkan entry point and caller stack.
2. **Disassemble the failing guard:** Pull the vendor `.so` once into `.cache/` and inspect the trapped PC with `llvm-objdump` to isolate the exact driver state condition (e.g., `[draw_fbo + 0x1c] != 0` skipping transfer-slot flush).
3. **Build a 1-second standalone repro first:** Compile a raw GLES/Vulkan C binary with Termux `clang`, push to `/data/local/tmp/`, and confirm deterministic fail-to-pass behavior before touching repo code.
4. **Patch the narrowest layer & record a drop condition:** Prefer gating broken vendor extensions where the translation layer already has a fallback (e.g., `LTW` `egl.c` -> `query.c`) and document the exact upstream condition for deleting the patch later.

## 11. Phase 3A: Android App Shell, Storage, Audio & Native JNI Bridge (Verified 2026-12-23, head 0079cd8)
- **Shipped commits (`906212a..0079cd8`):**
  - `1c9a276`: Preserve `q8..q15` upper 64 bits in `fa_tls_slow` per AAPCS64.
  - `8b7b5d7`: Added `native/app_jni/` (`factorio_jni.c`, `xz_jni.c` multithreaded `liblzma`, `factorio_app.map`) + speedtest FBO fix.
  - `d072c1f`, `54aa282`, `1dde517`: Scaffolded Android app shell, storage, drivers, audio, APK CI, `minSdk 29` lint guards, `Activity.onKeyDown/onKeyUp`.
  - `154ab7f`: Fixed `MojoSDL` crash, `xz` JNI buffers, `.tar.xz` auto-strip, Banners Wayland filter, Stage & 3-tab `DriverDialog` with native probes.
  - `c3301ed`: `AAudio` buffer/patches, cross-process prefs, ASTC+Low, speedtest, driver merge, test-backed Recommended.
  - `0079cd8`: `back -> Escape`, GLES RGTC check, pipelined speedtest, Turnip class, canonical recommend, Vulkan 1.4 gate, dropped `LTW · ANGLE`, Adreno GPU compression.
- **App layout (`app/src/main/java/io/github/cozmicat123/factorio/`):**
  - Entrypoints: `LauncherActivity.kt`, isolated `:game` `GameActivity.kt`, `core/game/GameService.kt`.
  - Core: `core/drivers/{DriverCatalog,DriverProbe,DriverStore,Gpu}.kt`, `core/game/{FactorioConfig,FactorioLogWatch,GameImport,GameService}.kt`, `core/runtime/{BackendPlanner,BootSentinel}.kt` + `{FactorioNative,GLESConstants,GLESProvider,SurfaceViewSurfaceProvider}.java`, `core/saves/{GameFilesProvider,Saves}.kt`, `core/system/{Archives,DisplaySize,Http,LauncherLog,Paths,Phone,Settings,Util}.kt`.
  - UI & Tests: `ui/kit/` (8 flat-View widgets), `ui/screens/drivers/DriverDialog.kt`, `ui/screens/launcher/{HomeScreen,SettingsScreen,WelcomeScreen,LogActivity}.kt`, `ui/stage/{Blueprint,Factory,Stage}.kt`; JUnit (`app/src/test/`): `BackendPlannerTest.kt` (8), `StorageAndSentinelTest.kt` (7), `FakePrefs.kt`.
