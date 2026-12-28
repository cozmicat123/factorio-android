# KNOWLEDGE.md — Verified Ground Truth & System Index
# Cold reference excluded from pack-factorio-android.txt; load only when needed.
# Reuse VERIFIED (pin: <id>) entries unless the pin changed or live output conflicts.
# Organize by current state/subsystem (never append chronological phase logs); replace superseded facts in place when pinned facts, boundaries, build steps, or paths change.

Last Verified: 2026-12-28 | Head/Pin: `48015f9`

## 1. Global Ground Truth (`VERIFIED`)
- **Target / Environment (`pin: 48015f9`):** Public target is unrooted Android `arm64-v8a` (`minSdk 29`; Adreno, Mali, PowerVR, Xclipse) with zero `proot`/VM/X11/`libhybris` and zero telemetry. Dev machine: OnePlus 12 (`CPH2573`), Android 17 (`SDK 37`), kernel `6.1.177`, unrooted (`u:r:untrusted_app_27`), `/dev/kgsl-3d0` `crw-rw-rw-`, `/system/bin/linker64`, Termux tools (`gh`, `git`, `curl`, `python3`, `readelf`, `patchelf`, `objdump`, `nm`, `tar`, `xz`, `unzip`, `clang`, `cmake`, `ninja`; `file`/`shellcheck` absent locally, run in CI), zero-daemon `wadb` v2 (`MANAGE_DEBUGGING` is `signature|privileged` on SDK 37).
- **Factorio Linux `arm64` Binary (`pin: 2.1.23/2.1.25`):** Official demo `factorio-demo_linux-arm64_2.1.23.tar.xz` (`1,407,563,136` bytes), entry #1 `factorio/bin/arm64/factorio` (`259,834,460` bytes, SHA256 `d97008145b951300fab38bc1ce6a89c601507208e38bd6a9c1cef775da0d13ea`). ELF64 AArch64 `ET_DYN` (PIE), interpreter `/lib/ld-linux-aarch64.so.1`, `GNU_STACK` RW, `GNU_RELRO`, `.symtab` retained (`main`, `SDL_InitDynamicAPI`, `SDL_*_REAL`). Only 3 `DT_NEEDED`: `libresolv.so.2`, `libm.so.6`, `libc.so.6` (`GLIBC_2.17`–`2.38`). Runtime `dlopen` targets: `libGL.so.1`, `libEGL.so.1`, `libGLESv2.so.2`, `libvulkan.so.1`, `libX11.so.6`, `libwayland-client.so.0`, `libasound.so.2`, `libpulse.so.0`, `libpipewire-0.3.so.0`.
- **Build & Verification Pipeline (`pin: 48015f9`):**
  - `.github/workflows/native-ci.yml` (`51754261482`): `bash -n`, `shellcheck -S error`, YAML check, secret/binary guard; host ASan+UBSan (`-fno-sanitize-recover=all`) for `test_sdl3_bridge`, `test_gl_layer`, `test_gpu_gating`; NDK `-Werror` CMake build (`arm64-v8a`, API 29) + `clang-tidy`; ELF audits (16 KB page align `-Wl,-z,max-page-size=16384`, NX stack, zero `TEXTREL`/`libc++_shared.so`, TLS align, clean symbols).
  - `.github/workflows/graphics-backends.yml` (`51754261470`): `ccache` + SHA-keyed `actions/cache@v5` builds for Mesa `26.3.2` (`zink,freedreno` KGSL) and patched `MojoLauncher/LTW` (`libltw.so`, NDK `28.2.13676358`) with `patch --fuzz=0` and ELF audits.
  - `.github/workflows/android-apk-ci.yml` (`51754261462`): Restores graphics cache (builds on miss), compiles native CMake targets, stages `.so` into `app/build/staged-jniLibs/arm64-v8a`, runs JUnit (`BackendPlannerTest`, `StorageAndSentinelTest`), `:app:lintDebug`, Debug & R8 Release APKs (SDK 36 / build-tools 36.0.0), verifies `zipalign -c -P 16 -v 4` and absence of `android:isGame`.
  - Local Termux CMake note: pass `-DANDROID_ABI=arm64-v8a` explicitly (Termux sets `ANDROID=1` without `ANDROID_ABI`).

## 2. Subsystem Map & Cold Docs Index
| Subsystem | Paths | Responsibility | Deep Doc |
| --- | --- | --- | --- |
| `native-runtime` | `CMakeLists.txt`, `native/core/`, `native/sdl_bridge/`, `native/app_jni/`, `native/tests/{mock_sdl3,test_sdl3_bridge}.c`, `third_party/{BionicExtras,mimalloc,MojoSDL,mojoexec}` | ELF PIE loader, glibc->Bionic ABI shim, `TLS_SLOT_APP=2`, `SDL3_DYNAMIC_API` bridge, JNI & multithreaded `liblzma` unpacker | `docs/native-runtime.md` |
| `graphics-backends` | `native/gl_layer/`, `native/graphics/`, `native/tests/{mock_gl,test_gl_layer,test_gpu_gating}.c`, `patches/{mesa,ltw}/`, `scripts/graphics/`, `third_party/astc-encoder` | Mesa `26.3.2` (`Zink` + `Freedreno KGSL`), patched `LTW`, `libfactorio_gl_layer.so` (ASTC 4x4 + Low-sprite), `fa-drivercheck`/`fa-speedtest`, GPU gating | `docs/graphics-backends.md` |
| `android-app` | `app/` (`LauncherActivity.kt`, `GameActivity.kt`, `core/`, `ui/`, `res/`, `src/test/`) | Isolated `:game` process, `BackendPlanner`, AdrenoTools `.zip` store/catalog, `GameFilesProvider` SAF, `FactorioConfig`, flat classic-Views UI | `docs/android-app.md` |

## 3. Cross-Subsystem Boundaries & Blast Radius
| Boundary / Shared Contract | Producer | Consumers / Coupled Build Files | Breakage Symptom |
| --- | --- | --- | --- |
| `SDL3_DYNAMIC_API` (`1315` slots) | `native/sdl_bridge/sdl3_bridge.c` + `third_party/MojoSDL` | Factorio `SDL_InitDynamicAPI`; `CMakeLists.txt`, `native/tests/test_sdl3_bridge.c` | Silent startup crash or ABI slot mismatch on `MojoSDL` bumps |
| JNI native entrypoints & linker maps | `native/app_jni/{factorio_jni,xz_jni}.c`, `factorio_app.map`, `native/gl_layer/gl_layer.map` | `app/.../core/runtime/FactorioNative.java`, `Archives.kt`; `CMakeLists.txt`, `native-ci.yml` | `UnsatisfiedLinkError`, CheckJNI aborts, or symbol leaks/collisions |
| Backend env vars & `BackendPlanner` contract | `app/.../core/runtime/BackendPlanner.kt`, `DriverProbe.kt` | `GameActivity.kt` (`nativeSetEnv`), `native/graphics/{gpu_gating,drivercheck,speedtest}.c`, `native/gl_layer/gl_layer.c`, `BackendPlannerTest.kt` | Wrong EGL/Vulkan backend loaded, silent `0x3001`, or bypassed `gl_layer` |
| Graphics build cache & staged `jniLibs` | `scripts/graphics/{build-mesa,build-ltw}.sh`, `patches/{mesa,ltw}/` | `.github/workflows/{graphics-backends,android-apk-ci}.yml` | Stale cached `.so` staged into APK or `patch --fuzz=0` CI failure |
| Cross-process `SharedPreferences` (`factorio_android.xml`) | `app/.../core/system/Settings.kt`, `DriverDialog.kt` | `:game` `GameActivity.kt` + `GameService.kt` | Options or `astcCache` changes lost across `:game` process boundary |

## 4. Upstream & Primary-Source Benchmarks (`VERIFIED`)
- **Headless Factorio `arm64` loader on OP12 (`pin: 2.1.23/2.1.25`, 2026-12-18):** Demo `2.1.23` (`370248` rela, `422` jmprel, `298` TLS sites, `0` unresolved) passes `--version` & `--create`; `2.1.25` headless `space-age` (`372915` rela, `299` TLS sites) passes 2x 1000-tick `--benchmark` (`0.306 ms` / `0.323 ms` avg, checksum `2957781511`).
- **4-GPU Offscreen Baseline (`fa-drivercheck` / `fa-speedtest`, `pin: 906212a`, 2026-12-19):**
  - **OnePlus 12 (Adreno 750, A17):** Stock QCOM `0762.43` gated (no `maint5`). `Freedreno KGSL` (`15204 MB`) `1080p 9520f/4463ms`, `720p 11524f/2330ms`; `LTW Native` (`BC yes`) `1080p 4422f/1567ms`, `720p 8898f/1532ms`; `Zink + Turnip v27.0.0-Banners-AIO` (`11403 MB`) `1080p 3157f/1604ms`, `720p 5182f/1564ms`; `Zink + QCOM v886.6` (`19300 MB`) `1080p 2857f/1549ms`, `720p 5127f/1534ms`.
  - **Lava Blaze 2 5G (Mali-G57 MC2 `Valhall JM v9`):** Stock Vk 1.1 gated (`maint5`, `dynamic_rendering`, `nullDescriptor`, `BC no`). `LTW Native` (`48015f9`, A13 `r32p1`) `3.9 ms/f` @ `1208x540`, `1.6 ms/f` @ `640x360` + ASTC 4x4 PASS.
  - **POCO X6 Pro (Mali-G615 MC6 `Valhall CSF v10`, A16):** Stock Vk 1.3 gated (`maint5`, `nullDescriptor`, `BC no`). `LTW Native` `1080p 3907f/2155ms`, `720p 5834f/3019ms` + ASTC PASS; `Zink + PanVK v1.7.0 r11` `720p 737f/2463ms`.
  - **Galaxy S22 Ultra (Xclipse 920, A16):** Stock Vk 1.3 gated (`maint5`, `BC some`). `LTW` `1080p 6735f/6149ms`, `720p 6488f/7016ms` + ASTC PASS; `Zink + RADV Xclipse v1.9.5` `1080p 1182f/1556ms`, `720p 2591f/1529ms`.
- **Live Factorio `2.1.25` Steam `arm64` Verification:**
  - **OP12 (`pin: 51e202d`, 2026-12-23):** Clean exit 0 on `freedreno-kgsl` (`0.8 ms/f` @ `2376x1080`), `ltw-native` (`0.7 ms/f`), `zink-custom` (`Banners-AIO 1223-r2`, `0.9 ms/f`). Chunked offscreen KGSL `fa-speedtest` improved `1.78` -> `0.48 ms/f`.
  - **Mali-G57 `LXX507` (`pin: 48015f9` / `144d20273910fbd5`, 2026-12-25 to 2026-12-28):** `ltw-native` (`glLayer=true`, `astc=true`) clean exit 0; `zink-custom` + `JimVulkan PanVK g57fix4` (`144d20273910fbd5`) renders `22–38.5 FPS` with zero stripes and `TOTAL_MALI_FAULTS=0` in `dmesg`.
- **Upstream Microbenchmarks (`VERIFIED`):** Turnip `Banners-AIO v27.0.0` (`3ce7068f30`) is `2.28x` faster in `vkCmdBindPipeline` than Mojo built-in Mesa `26.3.1` Turnip (`tp_ubwc_flag_hint` is A740/OneUI-only, OFF on A750). `AAudio` normal mode (`SDL_ANDROID_LOW_LATENCY_AUDIO=0`, `2048` frames) uses `29 ms/s` vs `119 ms/s` CPU in low-latency mode. `android:isGame` throttles Factorio sim `29.7` -> `16.8 UPS`.
