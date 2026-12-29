# Subsystem: Graphics Backends (Mesa, LTW, GL Layer, Probes & Gating)
Last Verified: 2026-12-29 | Repo Pin: `0fe4a1c`

## Scope & Entry Points
- **Owns:** `native/gl_layer/{gl_layer.c,gl_layer.map,gpu-memory.h,low-astc-encode.cpp,low-astc.h,low-codec.h,low-shader.h}`, `native/graphics/{drivercheck.c,speedtest.c,gpu_gating.c,gpu_gating.h,fa_crash.h,fa_egl_host.h}`, `native/tests/{mock_gl,test_gl_layer,test_gpu_gating}.c`, `patches/mesa/*` (6), `patches/ltw/*` (8), `scripts/graphics/{build-mesa.sh,build-ltw.sh,mesa-android.crossfile}`, `third_party/astc-encoder` (`5.7.1`).
- **Does NOT own:** Kotlin driver catalog/dialog UI (`docs/android-app.md`) or ELF loader/SDL3 bridge (`docs/native-runtime.md`).
- **Entry points:** `libfactorio_gl_layer.so` (EGL/GL shim interposed before `libltw.so` or `libEGL_mesa.so`, exporting `gl*; egl*;` via `gl_layer.map`), `fa-drivercheck` (`native/graphics/drivercheck.c`, staged as `libfa_drivercheck.so`), `fa-speedtest` (`native/graphics/speedtest.c`, staged as `libfa_speedtest.so`), `fa_zink_check_vk_caps()` / `fa_driver_validate_meta()` (`native/graphics/gpu_gating.c`), `scripts/graphics/build-{mesa,ltw}.sh`.

## Execution & Data Flow
1. `BackendPlanner.kt` picks among 5 backends (`gpu_gating.h:20-26`): `FA_BACKEND_FREEDRENO_KGSL` (Adreno + `/dev/kgsl-3d0`), `FA_BACKEND_LTW_NATIVE` (any GLES 3.0+ GPU), `FA_BACKEND_ZINK_SYSTEM` (requires `fa_zink_check_vk_caps()` pass), `FA_BACKEND_ZINK_CUSTOM` (AdrenoTools Vulkan `.zip` via `mojoexec` `nsbypass` + `liblinkerhook.so` -> `libmjlvlk.so`), or `FA_BACKEND_GL_CUSTOM` (external Bionic OpenGL/EGL `.zip` in an isolated `mojoexec` linker namespace with `LIBGL_DRIVERS_PATH` / `mojoExecNativeDir` prepended).
2. `DriverProbe.kt` invokes `libfa_drivercheck.so` (`zink-probe`, default draw check, `textures`, `uploads`) and `libfa_speedtest.so` via `fa_egl_host.h`. `drivercheck.c:914-946` preloads `mojoexec` Vulkan before `zink-probe` and exits via `fa_exit_clean()` (`fa_egl_host.h:190-198`, `_exit()` when custom Vulkan was loaded, avoiding QCOM `v886.6` `vkbhidlbase.so` `SIGSEGV`). `speedtest.c:239-241,303-363` uses triple-buffered FBOs and adaptive chunked double-buffered fences (`FENCE_CHUNK_MIN_FRAMES=3`, `MAX=64`, `TARGET_MS=50.0`).
3. When `useGlLayer` is true (`BackendPlanner.kt:196`), `libfactorio_gl_layer.so` (`gl_layer.c:114-148`) reads `FA_GL_LAYER_{EGL,GL,HALF,ASTC,ASTC_PINS,GPU_MEMORY}`; ASTC and Low-sprite halving are mutually exclusive (`gl_layer.c:138-141`).

## Invariants & Non-Obvious Traps (`VERIFIED`)
- **Mesa `26.3.2` Zink `gl21_baseline` gate (`gpu_gating.c:146-189`, `pin: 48015f9`):** Upstream MR `!41729` makes `VK_KHR_maintenance5` mandatory alongside `maintenance1`, `create_renderpass2`, `dynamic_rendering`, `descriptor_update_template`, native `timelineSemaphore`, and `robustness2.nullDescriptor`. Release builds (`-Db_ndebug=true` in `build-mesa.sh:48`) fail `eglInitialize` silently with `0x3001` if missing. Do NOT bypass `maint5`, do NOT ship Legacy Mesa `23.0.4` Zink, and do NOT ship Mojo `justicia-h2` `libEGL_mesa.so` (`graphics-backends.yml:139-143` blocks `arc4random_buf`).
- **Mesa `26.3.2` (`a517285df2`, `gallium-drivers=zink,freedreno`, `freedreno-kmds=kgsl`, static `libdrm`, `build-mesa.sh:42-78`) — 6 active patches (`pin: 48015f9`):**
  1. `01-android-kopper-desktop-gl-prerotation.patch` (Android Kopper/ANW/desktop GL/pre-rotation)
  2. `02-zink-mojoexec-and-xclipse.patch` (`zink_screen.c` `libmjlvlk.so` hook + Xclipse)
  3. `03-freedreno-kgsl-kmd.patch` (Freedreno KGSL KMD backend)
  4. `04-freedreno-kgsl-android-egl.patch` (KGSL Android EGL/airgap/gralloc; harmless dead `bool ret = true;` in `src/loader/loader.c:308`)
  5. `05-freedreno-kgsl-wait-timeout-ms.patch` (`kgsl_pipe.c` ns->ms timeout fix + direct `ioctl` EINTR/EAGAIN loop)
  6. `10-0002-zink-stay-on-fifo-when-the-surface-offers-only-it.patch` (`zink_kopper.c` FIFO fallback when MAILBOX/IMMEDIATE absent)
  (Khronos timeline layer and PocketFoundry `10-0003`..`10-0006` pruned in `48015f9`.)
- **`MojoLauncher/LTW` (`ec0e899247`, LGPL-3.0, native GLES only, NDK `28.2.13676358`, `-DHAVE_TIMESPEC_GET`, `build-ltw.sh:15,32-40`) — 8 active patches (`pin: 0fe4a1c`):**
  1. `ltw-shader-source-pieces.patch` (`shader_wrapper.c`): join multi-string `glShaderSource` sequentially.
  2. `ltw-bool-vector-from-one-bool.patch` (`ir_print_glsl_visitor.cpp`): print `bvec4(b)` constructor (`sprite_light.frag`).
  3. `ltw-bc-read-back.patch` (`bc_copies.{c,h}`, `es3_overrides.h`, `main.c`, `of_buffer_copier.c`): shadow BC uploads in unlinked `TMPDIR` file for `glGetCompressedTexImage`/`glGetTexImage` + rewrite empty `glTexImage2D(BC)` to `glCompressedTexImage2D` on native-BC GPUs; on non-BC GPUs (`!native(format)`), allocate uncompressed `GL_RGBA8`/`GL_SRGB8_ALPHA8`/`GL_R8`/`GL_RG8` and CPU-decode BC1–BC5 `glCompressedTexImage2D`/`glCompressedTexSubImage2D` uploads (saving/restoring `GL_UNPACK_*` and unpack PBO directly via `es3_functions` to avoid upstream `LTW` `unpack.c:289` `GL_PACK_ALIGNMENT` typo).
  4. `ltw-index-trees-only-for-outputs.patch` (`GlslConvert.cpp`): keep uniform/temp/input variable indexing (`turret-ranges.frag` 418 KB -> 1 KB).
  5. `ltw-discard-new-storage.patch` (`es3_overrides.h`, `main.c`): first `GL_MAP_UNSYNCHRONIZED_BIT` after `glBufferData(NULL)` becomes `GL_MAP_INVALIDATE_BUFFER_BIT`.
  6. `ltw-vector-comparisons.patch` (`ir_print_glsl_visitor.cpp`): fix `equal()` printing as `lessThanEqual()`.
  7. `ltw-sampler-lod-bias.patch` (`es3_overrides.h`, `main.c`): route `GL_TEXTURE_LOD_BIAS` to `GL_QCOM_texture_lod_bias` (`0x8C96`) on Adreno, drop silently elsewhere.
  8. `ltw-mali-no-timer-query.patch` (`egl.c`): disable `GL_EXT_disjoint_timer_query` on proprietary ARM Mali DDK (`GL_VENDOR` ARM/Arm + `GL_RENDERER` Mali, overridable via `LTW_ENABLE_TIMER_QUERY=1`) to prevent Pool 2 transfer-slot leak -> `eglDestroyContext` `sem_wait` deadlock; drop if upstream `LTW` gates Mali timer queries.
- **Texture, BCn & `gl_layer` traps (`pin: 0fe4a1c`):**
  - Factorio `2.1.25` arm64 binary audit (`_ZNK12SpriteOption15toBitmapOptionsEv` + `VideoBitmapOpenGL`): uses ONLY `BC1` (`0x83f0`), `BC3` (`0x83f3`), `BC4` (`0x8dbb`), `BC5` (`0x8dbd`) — zero BC7/BPTC, zero BC2, zero sRGB S3TC. Even with `s3tc:NO` + `texture-compression-level=none`, `terrain-effect-map` (`4096x896`) allocates BC1, `4096x928 [mipmap]` allocates BC3, and all 3 `[alpha-mask]`/`[shadow]` atlases allocate BC4 (verified to `1094.14 MiB` exact match on Mali-G57 `LTW`).
  - `libfactorio_gl_layer.so` (GPL-3.0, `ASTCENC_NEON=1`, no SVE/dotprod, `-static-libstdc++`, `CMakeLists.txt:110-162`) intercepts `>= 4096px` (`ASTC_FROM`/`ASTC_SPRITE`, `gl_layer.c:1499-1500`) uncompressed `GL_RGBA`/`GL_UNSIGNED_BYTE` atlases/sprites into ASTC 4x4 with disk cache (`cache/astc`, `FactorioAndA4` fast-start marker), halves BC1/BC3/BC4/BC5 (`gl_layer.c:56-62`) in Low mode, and probes `mg_texture_bytes` (`gl_layer.c:127`) if MobileGlues is present. Does NOT transcode BC4/BC5 to EAC.
  - Adreno `LTW` stubs `glCopyImageSubData` (`copies=0` -> keep `Compression.GPU` off, `BackendPlanner.kt:309-322`); Adreno GLES partial-block compressed edge uploads require reaching both right & bottom edges (`gl_layer.c:335-337`).
  - `drivercheck.c:570-582` gates BC4/BC5 square tests on `GL_EXT_texture_compression_rgtc`/`GL_ARB_texture_compression_rgtc` when running under `OpenLTW` or `gles_mode`.
  - `gpu_gating.c:261-300,339-345` classifies Adreno/Mali/Xclipse/PowerVR sonames including abbreviated `vulkan.adr*` / `vulkan.ad[0-9]*` and falls back to `meta.name` / `meta.vendor`.
  - Rejected: `leegao/bcn_layer` (Vulkan-only, no disk cache), `Pipetto-crypto` wrapper, built-in `MobileGlues` (`glslang`+`SPIRV-Cross` bloat + 14-patch surface; optional external `.zip` only if needed).
- **Proprietary Driver Debugging Playbook (Mali / Adreno / Xclipse):**
  1. Trap stalled allocators/semaphores with a minimal ARM64 `ptrace` breakpoint (`BRK` + single-step) to capture the offending GL/GLES/Vulkan entry point and caller stack.
  2. Pull the vendor `.so` into `.cache/` and disassemble the trapped PC with `llvm-objdump` to isolate the driver state guard.
  3. Build a 1-second standalone raw GLES/Vulkan C repro pushed to `/data/local/tmp/` and verify deterministic fail-to-pass before patching repo code.
  4. Patch the narrowest translation layer with an explicit upstream drop condition.

## Blast-Radius Table (Read Before Editing)
| If You Change | Must Also Inspect / Update | Verification Command |
| --- | --- | --- |
| `patches/mesa/*` or `scripts/graphics/build-mesa.sh` | `.github/workflows/{graphics-backends,android-apk-ci}.yml` cache keys (`graphics-backends.yml:49`, `android-apk-ci.yml:55`) | `graphics-backends.yml` (`patch --fuzz=0` + ELF audit) + OP12 live test |
| `patches/ltw/*` or `scripts/graphics/build-ltw.sh` | `build-ltw.sh:15` explicit patch list; `{graphics-backends,android-apk-ci}.yml` cache keys | `graphics-backends.yml` + Mali-G57 & OP12 `fa-drivercheck` + live exit 0 |
| `native/gl_layer/*` or `gl_layer.map` | `native/tests/{mock_gl,test_gl_layer}.c`, `BackendPlanner.kt:196-203,265-275`, `CMakeLists.txt:107-162` | Host ASan+UBSan `test_gl_layer` (default + `--half`) + Mali-G57 ASTC launch |
| `native/graphics/{gpu_gating,drivercheck,speedtest,fa_egl_host}.*` | `native/tests/test_gpu_gating.c`, `DriverProbe.kt`, `native/app_jni/factorio_jni.c` | Host ASan+UBSan `test_gpu_gating` + `native-ci.yml` `clang-tidy` + on-device probe |

## Upstream Mirrors
| Upstream (`repo@sha:file:line`) | Local Path | Divergence / Patch |
| --- | --- | --- |
| `mesa/mesa@a517285df2` (`26.3.2`) | Built in CI via `scripts/graphics/build-mesa.sh` | 6 patches in `patches/mesa/` (4 rebased from `whitebelyash/mesa-unified`, 1 KGSL timeout fix, 1 FIFO fallback) |
| `MojoLauncher/LTW@ec0e899247` | Built in CI via `scripts/graphics/build-ltw.sh` | 8 patches in `patches/ltw/` (7 from `JulioFerrero/pocket-foundry-drivers`, 1 Mali timer-query fix) |
| `ARM-software/astc-encoder@0affb51a` (`5.7.1`) | `third_party/astc-encoder` | Verbatim submodule (`ASTCENC_NEON=1`, no SVE/dotprod, `CMakeLists.txt:107-136`) |
| `JulioFerrero/pocket-foundry@7bb35b37` (`pocketfoundry-low.c`, `drivercheck`, `speedtest`, `crash.h`) | `native/gl_layer/`, `native/graphics/` | Adapted to Android EGL + `mojoexec`, `gl_layer.map`, `FactorioAndA4`, chunked `speedtest.c` fences, host ASan/UBSan tests |

## 2026-12-29 Full Audit Ledger — `audit/phase2b-hardening` Checklist (`VERIFIED`)
### Primary-Source Proofs (Keep Mechanisms)
- `patches/ltw/ltw-vector-comparisons.patch`: Verified against `LTW/.../compiler/ir_expression_operation.h:152-155` (`less, gequal, equal, nequal`) & `ir_print_glsl_visitor.cpp:1363-1364`.
- `patches/ltw/ltw-index-trees-only-for-outputs.patch`: Verified parameter order in `ir_optimization.h:62-64` (`lower_input, lower_output, lower_temp, lower_uniform`).
- `native/gl_layer/low-astc-encode.cpp:52`: Verified real `astcenc 5.7.1` bug in `third_party/astc-encoder/Source/astcenc_entry.cpp:768-777,821-824` (child context re-runs `pow(0.1f, tune_db_limit * 0.1f) * 65535^2` on parent's already-converted squared error `429483.62`, underflowing float32 to `0.0f`).
- `GL_TEXTURE_LOD_BIAS_QCOM = 0x8C96`: Verified Khronos `GLES2/gl2ext.h` enum; `freedreno_common.h:169-174` (`fd_ticks_to_ns` uses constant `19.2 MHz`, not `max_freq`) & `freedreno_device.c:210-211` (`submit_queue` properly destroyed).

### Verified Bugs & Hardening Items (Fix on `audit/phase2b-hardening`)
1. `patches/mesa/03-freedreno-kgsl-kmd.patch:385-389,486-494` (`kgsl_bo.c`): Check `if (!bo)` BEFORE `to_kgsl_bo(bo)->bo_type` (free `req.id` on failure in `kgsl_bo_new`; null-check `fd_bo_from_handle` in `kgsl_bo_from_dmabuf`).
2. `patches/mesa/04-freedreno-kgsl-android-egl.patch:248`: Drop dead `bool ret = true;` hunk in `src/loader/loader.c:308`.
3. `patches/ltw/ltw-discard-new-storage.patch:50-105`: Replace unbounded dense `orphaned[buffer]` array (`while (room <= buffer) room *= 2`) with hash table/set keyed safely per context, and hook `glDeleteBuffers` to clear freed IDs.
4. `patches/ltw/ltw-sampler-lod-bias.patch:33,72-78`: Null-check `params` in `glSamplerParameterfv`/`iv` before dereferencing `*params`; use token-bounded extension check instead of raw `strstr`.
5. `patches/ltw/ltw-bc-read-back.patch:395-404,544`: Separate/reject signed RGTC (`0x8DBC`/`0x8DBE`) from unsigned `bc4()`/`GL_R8`/`GL_RG8`; avoid draining unrelated GL errors in `bc_tex_image_2d`; evaluate avoiding UFS shadow writes on native-BC GPUs when fast-start cache is off.
6. `native/gl_layer/gl_layer.c`:
   - Remove dead GPU-memory counter (~450+ L: `FA_GL_LAYER_GPU_MEMORY`, `write_memory` 1 Hz detached thread, `mg_texture_bytes`, 35+ `count_*` hooks, and unused `gpu-memory.h` sizing tables — keep only `MAX_LEVELS`, `level_size()`, `texture_target()`).
   - Gate `before_draw()` in `DRAWS` macro (`gl_layer.c:3314-3320`) behind `if (halving)` (removes per-draw global mutex in ASTC-only mode).
   - Replace unbounded `grow()` direct-index arrays (`gl_layer.c:244-253`) with bounded hash tables.
   - Fix `at_most_33()` (`gl_layer.c:3408-3425`) when `MAJOR>=4` is passed without `MINOR` (currently requests `3.0` instead of `3.3`).
   - Rename `HALF_PREFIX "pocketfoundry_half_"` (`low-shader.h:5`, `mock_gl.c:250`, `test_gl_layer.c:96,322`).
   - Enable `FA_STRICT_C_FLAGS` (`CMakeLists.txt:145-147`) and CI `clang-tidy` (`.github/workflows/native-ci.yml:180`) on `native/gl_layer/*.c`.
7. `native/graphics/fa_crash.h:40,152,211-240`: Replace non-async-signal-safe `vsnprintf()` and `dladdr()` in fatal signal handler with async-signal-safe hex/string formatter + `/proc/self/maps` only.
8. `native/graphics/gpu_gating.{c,h}` & `CMakeLists.txt:186`: Prune 5 unused exports (`fa_backend_name`, `fa_backend_check`, `fa_graphics_sanitize_config`, `fa_graphics_needs_gl_layer`, `fa_drivercheck_parse_log`) and unused `factorio_gpu_gating` link on `fa-speedtest` (update `test_gpu_gating.c` to match).
9. Remove `.cache/p2b-panvk-26.3.1/` (`zenithblue` PanVK); smoke-test external Bionic `MobileGlues` via `GL_CUSTOM` on hardware.
