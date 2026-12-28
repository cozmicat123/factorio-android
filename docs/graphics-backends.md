# Subsystem: Graphics Backends (Mesa, LTW, GL Layer, Probes & Gating)
Last Verified: 2026-12-28 | Repo Pin: `48015f9`

## Scope & Entry Points
- **Owns:** `native/gl_layer/{gl_layer.c,gl_layer.map,gpu-memory.h,low-astc-encode.cpp,low-astc.h,low-codec.h,low-shader.h}`, `native/graphics/{drivercheck.c,speedtest.c,gpu_gating.c,gpu_gating.h,fa_crash.h,fa_egl_host.h}`, `native/tests/{mock_gl,test_gl_layer,test_gpu_gating}.c`, `patches/mesa/*` (6), `patches/ltw/*` (8), `scripts/graphics/{build-mesa.sh,build-ltw.sh,mesa-android.crossfile}`, `third_party/astc-encoder` (`5.7.1`).
- **Does NOT own:** Kotlin driver catalog/dialog UI (`docs/android-app.md`) or ELF loader/SDL3 bridge (`docs/native-runtime.md`).
- **Entry points:** `libfactorio_gl_layer.so` (EGL/GL shim interposed before `libltw.so` or `libEGL_mesa.so`), `fa-drivercheck` (`native/graphics/drivercheck.c`), `fa-speedtest` (`native/graphics/speedtest.c`), `fa_zink_check_vk_caps()` (`native/graphics/gpu_gating.c`), `scripts/graphics/build-{mesa,ltw}.sh` (invoked by `graphics-backends.yml` & `android-apk-ci.yml`).

## Execution & Data Flow
1. `BackendPlanner.kt` selects one of 4 backends: `FA_BACKEND_FREEDRENO_KGSL` (Adreno + `/dev/kgsl-3d0`), `FA_BACKEND_LTW_NATIVE` (any GLES 3.0+ GPU), `FA_BACKEND_ZINK_SYSTEM` (only if `fa_zink_check_vk_caps()` passes), or `FA_BACKEND_ZINK_CUSTOM` (AdrenoTools `.zip` preloaded via `mojoexec` `nsbypass` + `liblinkerhook.so` -> `libmjlvlk.so`).
2. `DriverProbe.kt` runs `fa-drivercheck` (calling `fa_mojoexec_preload_vulkan_if_requested()` before `zink-probe`, and exiting via `fa_exit_clean()` `_exit()` to avoid QCOM `v886.6` `vkbhidlbase.so` `SIGSEGV` on `exit()`) and `fa-speedtest` (adaptive chunked double-buffered fences).
3. On non-BCn GPUs or Low-sprite mode, `libfactorio_gl_layer.so` intercepts `glTexImage2D`/BC uploads for ASTC 4x4 encoding (`astcenc` NEON, on-disk `cache/astc`, `FactorioAndA4` fast-start marker) and half-size Low-sprite BC atlases; bypassed on Adreno `LTW` when `!low && !astc`.

## Invariants & Non-Obvious Traps (`VERIFIED`)
- **Mesa `26.3.2` Zink `gl21_baseline` gate (`pin: 48015f9`):** Upstream MR `!41729` makes `VK_KHR_maintenance5` mandatory alongside `maintenance1`, `create_renderpass2`, `dynamic_rendering`, `descriptor_update_template`, `timelineSemaphore`, and `robustness2.nullDescriptor`. Release builds (`-Db_ndebug=true`) fail `eglInitialize` silently with `0x3001` if missing. Do NOT bypass `maint5` (corrupts output), do NOT ship Legacy Mesa `23.0.4` Zink, and do NOT ship Mojo `justicia-h2`'s `libEGL_mesa.so` (contains anti-reuse throttling via `arc4random_buf`/`nanosleep`/`environ`).
- **Mesa `26.3.2` (`a517285df2`, `zink,freedreno` KGSL, static `libdrm`, no `llvmpipe`) — 6 active patches (`pin: 48015f9`):**
  1. `01-android-kopper-desktop-gl-prerotation.patch`
  2. `02-zink-mojoexec-and-xclipse.patch`
  3. `03-freedreno-kgsl-kmd.patch`
  4. `04-freedreno-kgsl-android-egl.patch` (contains harmless dead `bool ret = true;` in `src/loader/loader.c:308`)
  5. `05-freedreno-kgsl-wait-timeout-ms.patch` (fixes `kgsl_pipe_wait` ns->ms timeout unit bug)
  6. `10-0002-zink-stay-on-fifo-when-the-surface-offers-only-it.patch`
  (Khronos timeline layer and PocketFoundry `10-0003`..`10-0006` pruned in `48015f9`.)
- **`MojoLauncher/LTW` (`ec0e899247`, LGPL-3.0, native GLES only, NDK `28.2.13676358`) — 8 active patches (`pin: 48015f9`):**
  1. `ltw-shader-source-pieces.patch`: advance `offset` in multi-string `glShaderSource`.
  2. `ltw-bool-vector-from-one-bool.patch`: fix `bvec4(b)` printing in `sprite_light.frag`.
  3. `ltw-index-trees-only-for-outputs.patch`: stop lowering uniform array indexing to if-trees (`turret-ranges.frag` 418 KB -> 1 KB).
  4. `ltw-discard-new-storage.patch`: turn first `GL_MAP_UNSYNCHRONIZED_BIT` after `glBufferData(NULL)` into `GL_MAP_INVALIDATE_BUFFER_BIT`.
  5. `ltw-vector-comparisons.patch`: fix `operator_vec_glsl_strs` indexing (`equal()` vs `lessThanEqual()`).
  6. `ltw-sampler-lod-bias.patch`: route `GL_TEXTURE_LOD_BIAS` to `GL_QCOM_texture_lod_bias` on Adreno, drop silently elsewhere.
  7. `ltw-bc-read-back.patch`: shadow BC uploads in unlinked file for `glGetCompressedTexImage`/`glGetTexImage` + rewrite empty `glTexImage2D(BC)` to `glCompressedTexImage2D`.
  8. `ltw-mali-no-timer-query.patch`: disable `GL_EXT_disjoint_timer_query` on proprietary ARM Mali DDK where `glQueryCounterEXT(GL_TIMESTAMP_EXT)` leaks Pool 2 transfer slots on untouched FBOs (`[draw_fbo+0x1c] != 0`) or surfaceless contexts and deadlocks `eglDestroyContext` in `sem_wait` (drop if upstream `LTW` disables/gates Mali timer queries).
- **Texture, BCn & `gl_layer` traps (`pin: 48015f9`):**
  - `libfactorio_gl_layer.so` (GPL-3.0, `-Wl,--exclude-libs,ALL`, `-Wl,--version-script=gl_layer.map`, `ASTCENC_NEON=1`, no SVE/dotprod) reports GL 4.1 when Factorio asks while requesting 3.3, intercepts `>= 4096px` uncompressed `GL_RGBA`/`GL_UNSIGNED_BYTE` atlases into ASTC 4x4, and does NOT currently transcode BC4/BC5 to EAC.
  - Adreno `LTW` stubs `glCopyImageSubData` (`copies=0` -> keep `Compression.GPU` off); full-8192px Adreno BC copies corrupt blocks (chunk 64x64) and non-multiple-of-4/8 edge blocks can hit `GL_INVALID_OPERATION (0x502)`.
  - `gpu_gating.c` must match abbreviated Adreno sonames (`vulkan.adr*`, `vulkan.ad[0-9]*`) and `meta.vendor`.
  - Rejected: `leegao/bcn_layer` (Vulkan-only, no disk cache), `Pipetto-crypto` wrapper, built-in `MobileGlues` (`glslang`+`SPIRV-Cross` bloat + 14-patch surface; optional external `.zip` only if needed).
- **Proprietary Driver Debugging Playbook (Mali / Adreno / Xclipse):**
  1. Trap stalled allocators/semaphores with a minimal ARM64 `ptrace` breakpoint (`BRK` + single-step) to capture the offending GL/GLES/Vulkan entry point and caller stack.
  2. Pull the vendor `.so` into `.cache/` and disassemble the trapped PC with `llvm-objdump` to isolate the driver state guard.
  3. Build a 1-second standalone raw GLES/Vulkan C repro pushed to `/data/local/tmp/` and verify deterministic fail-to-pass before patching repo code.
  4. Patch the narrowest translation layer with an explicit upstream drop condition.

## Blast-Radius Table (Read Before Editing)
| If You Change | Must Also Inspect / Update | Verification Command |
| --- | --- | --- |
| `patches/mesa/*` or `scripts/graphics/build-mesa.sh` | `.github/workflows/{graphics-backends,android-apk-ci}.yml` cache key | `graphics-backends.yml` (`patch --fuzz=0` + ELF audit) + OP12 live test |
| `patches/ltw/*` or `scripts/graphics/build-ltw.sh` | `.github/workflows/{graphics-backends,android-apk-ci}.yml` cache key | `graphics-backends.yml` + Mali-G57 & OP12 `fa-drivercheck` + live exit 0 |
| `native/gl_layer/*` or `gl_layer.map` | `native/tests/{mock_gl,test_gl_layer}.c`, `BackendPlanner.kt`, `CMakeLists.txt` | Host ASan+UBSan `test_gl_layer` + Mali-G57 ASTC live launch |
| `native/graphics/{gpu_gating,drivercheck,speedtest}.c` | `native/tests/test_gpu_gating.c`, `DriverProbe.kt`, `BackendPlanner.kt` | Host ASan+UBSan `test_gpu_gating` + `fa-drivercheck` / `fa-speedtest` on device |

## Upstream Mirrors
| Upstream (`repo@sha:file:line`) | Local Path | Divergence / Patch |
| --- | --- | --- |
| `mesa/mesa@a517285df2` (`26.3.2`) | Built in CI via `scripts/graphics/build-mesa.sh` | 6 patches in `patches/mesa/` (4 rebased from `whitebelyash/mesa-unified`, 1 KGSL timeout fix, 1 FIFO fallback) |
| `MojoLauncher/LTW@ec0e899247` | Built in CI via `scripts/graphics/build-ltw.sh` | 8 patches in `patches/ltw/` (7 from `JulioFerrero/pocket-foundry-drivers`, 1 Mali timer-query fix) |
| `ARM-software/astc-encoder@0affb51a` (`5.7.1`) | `third_party/astc-encoder` | Verbatim submodule (`ASTCENC_NEON=1`, no SVE/dotprod) |
| `JulioFerrero/pocket-foundry@7bb35b37` (`pocketfoundry-low.c`) | `native/gl_layer/` | Adapted with `gl_layer.map`, `FactorioAndA4` marker, `if (count > 1) qsort(...)` UBSan fix, ASan/UBSan tests |
