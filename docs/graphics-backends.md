# Subsystem: Graphics Backends (Mesa, LTW, GL Layer, Probes & Gating)
Last Verified: 2026-12-30 | Repo Pin: `9e04e65`

## Scope & Entry Points
- **Owns:** `native/gl_layer/{gl_layer.c,gl_layer.map,gpu-memory.h,low-astc-encode.cpp,low-astc.h,low-codec.h,low-shader.h}`, `native/graphics/{drivercheck.c,speedtest.c,gpu_gating.c,gpu_gating.h,fa_crash.h,fa_egl_host.h}`, `native/tests/{mock_gl,test_gl_layer,test_gpu_gating}.c`, `patches/mesa/*` (6), `patches/ltw/*` (8), `scripts/graphics/{build-mesa.sh,build-ltw.sh,mesa-android.crossfile}`, `third_party/astc-encoder` (`5.7.1`).
- **Does NOT own:** Kotlin driver catalog/dialog UI (`docs/android-app.md`) or ELF loader/SDL3 bridge (`docs/native-runtime.md`).
- **Entry points:** `libfactorio_gl_layer.so` (EGL/GL shim interposed before `libltw.so` or `libEGL_mesa.so`, exporting `gl*; egl*;` via `gl_layer.map`), `fa-drivercheck` (`native/graphics/drivercheck.c`, staged as `libfa_drivercheck.so`), `fa-speedtest` (`native/graphics/speedtest.c`, staged as `libfa_speedtest.so`), `fa_zink_check_vk_caps()` / `fa_driver_validate_meta()` (`native/graphics/gpu_gating.c`), `scripts/graphics/build-{mesa,ltw}.sh`.

## Execution & Data Flow
1. `BackendPlanner.kt` picks among 5 `BackendChoice` backends (`Settings.kt:111-117`): `FREEDRENO_KGSL` (Adreno + `/dev/kgsl-3d0`), `LTW_NATIVE` (any GLES 3.0+ GPU), `ZINK_SYSTEM` (requires `fa_zink_check_vk_caps()` pass), `ZINK_CUSTOM` (AdrenoTools Vulkan `.zip` via `mojoexec` `nsbypass` + `liblinkerhook.so` -> `libmjlvlk.so`), or `GL_CUSTOM` (external Bionic OpenGL/EGL `.zip` in an isolated `mojoexec` linker namespace with `LIBGL_DRIVERS_PATH` / `mojoExecNativeDir` prepended).
2. `DriverProbe.kt` invokes `libfa_drivercheck.so` (`zink-probe`, default draw check, `textures`, `uploads`) and `libfa_speedtest.so` via `fa_egl_host.h`. `drivercheck.c:914-946` preloads `mojoexec` Vulkan before `zink-probe` and exits via `fa_exit_clean()` (`fa_egl_host.h:190-198`, `_exit()` when custom Vulkan was loaded, avoiding QCOM `v886.6` `vkbhidlbase.so` `SIGSEGV`). `speedtest.c:239-241,303-363` uses triple-buffered FBOs and adaptive chunked double-buffered fences (`FENCE_CHUNK_MIN_FRAMES=3`, `MAX=64`, `TARGET_MS=50.0`). Both tools use async-signal-safe `fa_crash.h` (`fa_crash.h:36-107,268-301`, no `vsnprintf`/`dladdr`).
3. When `useGlLayer` is true (`BackendPlanner.kt:196`), `libfactorio_gl_layer.so` (`gl_layer.c:113-142`) reads `FA_GL_LAYER_{EGL,GL,HALF,ASTC,ASTC_PINS}`; ASTC and Low-sprite halving are mutually exclusive (`gl_layer.c:136-139`).

## Invariants & Non-Obvious Traps (`VERIFIED`)
- **Mesa `26.3.2` Zink `gl21_baseline` gate (`gpu_gating.c:135-178`, `pin: f69dcfe`):** Upstream MR `!41729` makes `VK_KHR_maintenance5` mandatory alongside `maintenance1`, `create_renderpass2`, `dynamic_rendering`, `descriptor_update_template`, native `timelineSemaphore`, and `robustness2.nullDescriptor`. Release builds (`-Db_ndebug=true` in `build-mesa.sh:48`) fail `eglInitialize` silently with `0x3001` if missing. Do NOT bypass `maint5`, do NOT ship Legacy Mesa `23.0.4` Zink, and do NOT ship Mojo `justicia-h2` `libEGL_mesa.so` (`graphics-backends.yml:139-143` blocks `arc4random_buf`).
- **Mesa `26.3.2` (`a517285df2`, `gallium-drivers=zink,freedreno`, `freedreno-kmds=kgsl`, static `libdrm`, `build-mesa.sh:42-78`) — 6 active patches (`pin: f69dcfe`):**
  1. `01-android-kopper-desktop-gl-prerotation.patch` (Android Kopper/ANW/desktop GL/pre-rotation)
  2. `02-zink-mojoexec-and-xclipse.patch` (`zink_screen.c` `libmjlvlk.so` hook + Xclipse)
  3. `03-freedreno-kgsl-kmd.patch` (Freedreno KGSL KMD backend; null-checks `bo` before `to_kgsl_bo(bo)` and frees `req.id` on failure in `kgsl_bo.c`)
  4. `04-freedreno-kgsl-android-egl.patch` (KGSL Android EGL/airgap/gralloc; dead `loader.c` hunk dropped in `f69dcfe`)
  5. `05-freedreno-kgsl-wait-timeout-ms.patch` (`kgsl_pipe.c` ns->ms timeout fix + direct `ioctl` EINTR/EAGAIN loop)
  6. `10-0002-zink-stay-on-fifo-when-the-surface-offers-only-it.patch` (`zink_kopper.c` FIFO fallback when MAILBOX/IMMEDIATE absent)
- **`MojoLauncher/LTW` (`ec0e899247`, LGPL-3.0, native GLES only, NDK `28.2.13676358`, `-DHAVE_TIMESPEC_GET`, `build-ltw.sh:15,25-34,43-52`) — 8 active patches (`pin: 9e04e65`):**
  1. `ltw-shader-source-pieces.patch` (`shader_wrapper.c`): join multi-string `glShaderSource` sequentially.
  2. `ltw-bool-vector-from-one-bool.patch` (`ir_print_glsl_visitor.cpp`): print `bvec4(b)` constructor (`sprite_light.frag`).
  3. `ltw-bc-read-back.patch` (`bc_copies.{c,h}`, `es3_overrides.h`, `main.c`, `of_buffer_copier.c`): shadow BC uploads in unlinked `TMPDIR` file for `glGetCompressedTexImage`/`glGetTexImage` + rewrite empty `glTexImage2D(BC)` to `glCompressedTexImage2D` on native-BC GPUs (cached `null_compressed_ok` avoids draining unrelated GL errors); on non-BC GPUs (`!native(format)`), transcode unsigned `BC4`/`BC5` directly to ES 3.0 core `GL_COMPRESSED_R11_EAC` (`0x9270`) / `GL_COMPRESSED_RG11_EAC` (`0x9272`) using JimVulkan's MIT-licensed `eac_lut.h` + `bc_eac_encode` (`bc_copies.c:373-407`), and CPU-decode `BC1`–`BC3` into `GL_RGBA8`/`GL_SRGB8_ALPHA8` (signed RGTC/BPTC rejected; saves/restores `GL_UNPACK_*` and unpack PBO directly via `es3_functions`).
  4. `ltw-index-trees-only-for-outputs.patch` (`GlslConvert.cpp`): keep uniform/temp/input variable indexing (`turret-ranges.frag` 418 KB -> 1 KB).
  5. `ltw-discard-new-storage.patch` (`es3_overrides.h`, `main.c`): first `GL_MAP_UNSYNCHRONIZED_BIT` after `glBufferData(NULL)` becomes `GL_MAP_INVALIDATE_BUFFER_BIT`; tracked in bounded open-addressing hash set keyed by `(context, buffer)` and cleared on `glDeleteBuffers`.
  6. `ltw-vector-comparisons.patch` (`ir_print_glsl_visitor.cpp`): fix `equal()` printing as `lessThanEqual()`.
  7. `ltw-sampler-lod-bias.patch` (`es3_overrides.h`, `main.c`): route `GL_TEXTURE_LOD_BIAS` to `GL_QCOM_texture_lod_bias` (`0x8C96`) on Adreno via token-bounded extension check (`ltw_ext_listed`), drop silently elsewhere; null-checks `params` in `glSamplerParameter{f,i}v`.
  8. `ltw-mali-no-timer-query.patch` (`egl.c`): disable `GL_EXT_disjoint_timer_query` on proprietary ARM Mali DDK (`GL_VENDOR` ARM/Arm + `GL_RENDERER` Mali, overridable via `LTW_ENABLE_TIMER_QUERY=1`) to prevent Pool 2 transfer-slot leak -> `eglDestroyContext` `sem_wait` deadlock; drop if upstream `LTW` gates Mali timer queries.
- **Texture, BCn & `gl_layer` traps (`pin: f69dcfe`):**
  - Factorio `2.1.25` arm64 binary audit (`_ZNK12SpriteOption15toBitmapOptionsEv` + `VideoBitmapOpenGL`): uses ONLY `BC1` (`0x83f0`), `BC3` (`0x83f3`), `BC4` (`0x8dbb`), `BC5` (`0x8dbd`) — zero BC7/BPTC, zero BC2, zero sRGB S3TC. Even with `s3tc:NO` + `texture-compression-level=none`, `terrain-effect-map` (`4096x896`) allocates BC1, `4096x928 [mipmap]` allocates BC3, and all 3 `[alpha-mask]`/`[shadow]` atlases allocate BC4 (verified to `1094.14 MiB` exact match on Mali-G57 `LTW`).
  - `libfactorio_gl_layer.so` (GPL-3.0, `ASTCENC_NEON=1`, no SVE/dotprod, `-static-libstdc++`, `FA_STRICT_C_FLAGS` + CI `clang-tidy`, `CMakeLists.txt:109-164`) intercepts `>= 4096px` (`ASTC_FROM`/`ASTC_SPRITE`, `gl_layer.c:1082-1083`) uncompressed `GL_RGBA`/`GL_UNSIGNED_BYTE` atlases/sprites into ASTC 4x4 with disk cache (`cache/astc`, `FactorioAndA4` fast-start marker), halves BC1/BC3/BC4/BC5 (`gl_layer.c:56-64`, `fa_half_` uniform prefix in `low-shader.h:5`) in Low mode, uses bounded `id_map` hash tables (`gl_layer.c:226-299`), gates `before_draw()` behind `if (halving)` (`gl_layer.c:2894-2901`), and appends `MINOR=3` in `at_most_33()` when `MAJOR>=4` omits minor (`gl_layer.c:2985-3010`). Does NOT transcode BC4/BC5 to EAC.
  - Adreno `LTW` stubs `glCopyImageSubData` (`copies=0` -> keep `Compression.GPU` off, `BackendPlanner.kt:309-322`); Adreno GLES partial-block compressed edge uploads require reaching both right & bottom edges (`gl_layer.c:391-395`).
  - `drivercheck.c:570-582` gates BC4/BC5 square tests on `GL_EXT_texture_compression_rgtc`/`GL_ARB_texture_compression_rgtc` when running under `OpenLTW` or `gles_mode`.
  - `gpu_gating.c:200-239,278-284` classifies Adreno/Mali/Xclipse/PowerVR sonames including abbreviated `vulkan.adr*` / `vulkan.ad[0-9]*` and falls back to `meta.name` / `meta.vendor`.
  - Rejected: `leegao/bcn_layer` (Vulkan-only, no disk cache), `Pipetto-crypto` wrapper, `MobileGlues` built-in or catalog entry (OP12 `f69dcfe` verified official `V2.0.1.1` is `5.9 MB`, `1.97 ms/f` ~2.8x slower than `LTW`, fails BC4/BC5 without PF's 14 patches; `GL_CUSTOM` stays agnostic), `MobileGL`, `SimpleFPEWrapper`, `MojoLauncher/{FFmpeg,Zink,Mesa}Plugin`.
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
| `native/gl_layer/*` or `gl_layer.map` | `native/tests/{mock_gl,test_gl_layer}.c`, `BackendPlanner.kt:196-203,265-275`, `CMakeLists.txt:109-164` | Host ASan+UBSan `test_gl_layer` (default + `--half`) + `clang-tidy` + Mali-G57 ASTC launch |
| `native/graphics/{gpu_gating,drivercheck,speedtest,fa_egl_host,fa_crash}.*` | `native/tests/test_gpu_gating.c`, `DriverProbe.kt`, `native/app_jni/factorio_jni.c` | Host ASan+UBSan `test_gpu_gating` + `native-ci.yml` `clang-tidy` + on-device probe |

## Upstream Mirrors
| Upstream (`repo@sha:file:line`) | Local Path | Divergence / Patch |
| --- | --- | --- |
| `mesa/mesa@a517285df2` (`26.3.2`) | Built in CI via `scripts/graphics/build-mesa.sh` | 6 patches in `patches/mesa/` (4 rebased from `whitebelyash/mesa-unified` + null-safe KGSL BOs, 1 KGSL timeout fix, 1 FIFO fallback) |
| `MojoLauncher/LTW@ec0e899247` | Built in CI via `scripts/graphics/build-ltw.sh` | 8 patches in `patches/ltw/` (7 hardened from `JulioFerrero/pocket-foundry-drivers`, 1 Mali timer-query fix) |
| `JimVulkan/mesa-unified-drivers@a5010bb447ae` (`src/amd/vulkan/meta/eac_lut.h`, MIT) | Fetched & SHA256-verified in `scripts/graphics/build-ltw.sh:25-34` | Verbatim LUT + adapted `bc_eac_encode` in `patches/ltw/ltw-bc-read-back.patch` (`bc_copies.c:373-407`) |
| `ARM-software/astc-encoder@0affb51a` (`5.7.1`) | `third_party/astc-encoder` | Verbatim submodule (`ASTCENC_NEON=1`, no SVE/dotprod, `CMakeLists.txt:109-138`) |
| `JulioFerrero/pocket-foundry@7bb35b37` (`pocketfoundry-low.c`, `drivercheck`, `speedtest`, `crash.h`) | `native/gl_layer/`, `native/graphics/` | Hardened & stripped dead VRAM counter; Android EGL + `mojoexec`, `gl_layer.map`, `FactorioAndA4`, `id_map`, async-signal-safe `fa_crash.h`, chunked `speedtest.c` fences, host ASan/UBSan + `clang-tidy` |

## 2026-12-30 Audit Remediation Status (`VERIFIED`, `pin: 9e04e65`)
- **Primary-Source Proofs Kept:** `ltw-vector-comparisons.patch` (`ir_expression_operation.h:152-155`), `ltw-index-trees-only-for-outputs.patch` (`ir_optimization.h:62-64`), `low-astc-encode.cpp:52` (`astcenc_entry.cpp:768-824` double dB->error underflow to `0.0f`), and `GL_TEXTURE_LOD_BIAS_QCOM = 0x8C96`.
- **Landed on `audit/phase2b-hardening` (`f69dcfe`, all 3 CI green):**
  - [x] Mesa `03` (`kgsl_bo.c` null-check + `req.id` free) & `04` (dead `loader.c` hunk dropped).
  - [x] LTW `discard-new-storage` (bounded per-context hash set + `glDeleteBuffers`), `sampler-lod-bias` (`params` null-check + `ltw_ext_listed`), `bc-read-back` (signed RGTC rejected + cached `null_compressed_ok`).
  - [x] `gl_layer.c` / `gpu-memory.h` / `low-shader.h`: dead VRAM counter stripped (~500L), `before_draw()` gated on `halving`, bounded `id_map` hash tables, `at_most_33()` minor fix, `fa_half_` rename, `FA_STRICT_C_FLAGS` + CI `clang-tidy` enabled.
  - [x] `fa_crash.h` async-signal-safe rewrite; 5 unused `gpu_gating` exports pruned & `fa-speedtest` unlinked from `factorio_gpu_gating` (`CMakeLists.txt:189-191`); `.cache/p2b-panvk-26.3.1/` deleted.
- **Verified on `f69dcfe` (2026-12-29):** OP12 A/B (`kgsl`, `ltw`, `zink-turnip`, `kgsl-half`, `ltw-astc`) + `GL_CUSTOM` `MobileGlues V2.0.1.1` smoke; Mali-G615 (`LTW`/`LTW+ASTC`, `PanVK r11` + 8 builds, `0` faults; `Panfrost v1.0.0` `0x3001` on CSF); Xclipse 920 (`LTW`/`LTW+ASTC`, `RADV v1.9.5..t32`, `GL_CUSTOM RadeonSI v2.3.0` explicit & auto).
- **Landed & Verified (`9e04e65`, 2026-12-29/30):**
  - [x] `patches/ltw/ltw-bc-read-back.patch` + `scripts/graphics/build-ltw.sh`: Non-native `BC4`/`BC5` -> ES 3.0 `EAC_R11`/`EAC_RG11` via pinned MIT `eac_lut.h` (`a5010bb447ae`); all 3 CI green; `libfa_ltw_bcn_test.so` `6/6` PASS (`glErr=0x0`, `maxR/G<=5`) on OP12, Xclipse 920 (`SM-S908B`), and Mali-G57 (`LAVA LXX507`); `Zink + PanVK g720perf1` passed on `LXX507` (`0` Mali faults). Upstream note: JimVulkan confirmed `Panfrost`/`RadeonSI` do not yet expose BC4/BC5 (upstream fix incoming).
- **Phase 2B Closed (PR #1 merged to `main`):** Full 132-entry repo audit confirmed `NO VERIFIED DEFECTS`. Live in-game Factorio check on Mali-G57 (`LXX507`) and OP12 (`optimize-for-low-vram` + `SPEED_GAME_SHARE` calibration) folded into Phase 3B on-device APK verification.
- **Phase 3B-1 Landed (`feat/phase3b-mojo-ui@f095927`, Option B locked):** GPU-detected catalog (`Turnip Banners-AIO` on Adreno, `PanVK` on Mali, `RADV` + `RadeonSI` on Xclipse; `Panfrost v1.0.0` & `MobileGlues` omitted) + Vulkan-1.1+-gated `SystemAngleProvider` (`/system/lib64`) & `AngleStore` (`MojoLauncher/AnglePlugin@rel` arm64 `.so` extract) under `LTW`. Pending in Subphase 3B-2: `ExternalAngleProvider` `DT_NEEDED` check + live OP12 & Mali-G57 ANGLE/Factorio/`SPEED_GAME_SHARE` verification.
