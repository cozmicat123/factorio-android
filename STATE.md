# STATE.md — factorio-android
Active Phase: Phase 2B — Graphics Backend Hardening & Phase 0–2 Verification (code head `48015f9`; HARD STOP before Phase 3B)
Next: (1) Audit actual BC formats requested by Factorio 2.1.25 arm64 (`BC1`/`BC3`/`BC4`/`BC5`/`BC7`) — including Mali `LTW` `RGTC NO` BC4/BC5 readback corruption & `s3tc:NO` with `astc=true` seen in Mali-G615 logs — before any Vulkan BC1–3 / BC4->`EAC_R11` wrapper work; (2) fix OP12 minor findings: `DriverProbe.kt:381-383` (`"zink" !in it` drops Zink's own renderer line -> `"renderer":""`) and review `FactorioConfig.kt:70,79,141` unconditionally forcing `optimize-for-low-vram=true` on 16 GB RAM; (3) design/wire generic external Bionic OpenGL/EGL `.zip` loader (Gallium Mesa `Panfrost`/`RadeonSI`/newer `Freedreno` or standalone Bionic `MobileGlues`); (4) in-map sanity check on Mali-G57 (`PanVK g57fix4` + `LTW` on `48015f9`) for water/biome blending.
Stop When: Every Phase 0–2 graphics/runtime defect is root-caused and verified fail-to-pass, CI (`native-ci.yml`, `graphics-backends.yml`, `android-apk-ci.yml`) is green on `main`, and hardware checks pass across OnePlus 12, OnePlus 12R, and Mali-G57 (plus Mali-G615 / Xclipse where available) — then advance to Phase 3B (App Shell).

## Workspace, Target & Pins
- **Workspace:** `~/factorio-android` (`https://github.com/cozmicat123/factorio-android`, `main` trunk-based; code head `48015f9`)
- **Target:** Unrooted Android `arm64-v8a` (`minSdk 29`, `targetSdk 34`, `compileSdk 36`). Test fleet: OnePlus 12 (`CPH2573`, Adreno 750, YAAP A17 `SDK 37`, `/dev/kgsl-3d0`, 27W TEC), OnePlus 12R (Adreno 740), Lava Blaze 2 5G (`LXX507`, Mali-G57 MC2 `Valhall JM v9`, 6 GB RAM, `1208x540@90Hz`, A13 `SW_T_V10` `4.19.191`, Magisk `31.1`, `mali_valhall/r32p1-00bet0`, remote `adb shell su` verified). Testers: POCO X6 Pro (Dark & Ahmedoope, Mali-G615), Galaxy S22 Ultra (JimVulkan, Xclipse 920).
- **External Pins / Backups:** Submodules `BionicExtras@2e8a3741`, `mimalloc@d152301e` (v3.7.2, `MI_OPT_ARCH=OFF`), `mojoexec@52e770a6`, `MojoSDL@4c885be2`, `astc-encoder@0affb51a` (v5.7.1); `FetchContent` `xz@5.8.5` (`sha256:7393bd41ebac79c9...`); CI builds Mesa `26.3.2@a517285df2` (6 patches) and `MojoLauncher/LTW@ec0e899247` (8 patches, NDK `28.2.13676358`); custom Vulkan refs: Turnip `Banners-AIO v27.0.0`, QCOM `v886.6`, `JimVulkan/mali-panvk g57fix4` (`sha256:144d20273910fbd5`), `zenithblue/panvk-kbase-android v26.3.1` (staged `.cache/p2b-panvk-26.3.1/`), `JimVulkan/radv-xclipse v1.9.5`.
- **Cold Docs Index (read on demand; excluded from pack):** `KNOWLEDGE.md` (global ground truth, subsystem map, cross-subsystem boundaries, benchmarks); `docs/native-runtime.md` (ELF loader, glibc->Bionic ABI, SDL3 bridge, JNI); `docs/graphics-backends.md` (Mesa/Zink/Freedreno, LTW, `gl_layer`, gating/probes, Mali debugging); `docs/android-app.md` (app shell, storage, drivers UI, Phase 3B queue).

## Locked Plan & Invariants
- **Runtime:** C17 ELF loader (`native/core/`, untouched Factorio PIE, `FA_TLS_SLOT=2`) + 2-layer Bionic shim + static `mimalloc` + `_exit()` (`nativeExit`) — `VERIFIED (pin: 48015f9)`.
- **Window / Input / Audio:** `MojoSDL` (`4c885be2`, `SurfaceView`, no `TextureView`/ASR) + `libSDL3_bridge.so` (`SDL_DYNAPI_entry`, `apiver=2`) + `AAudio` (`SDL_ANDROID_LOW_LATENCY_AUDIO=0`, `SDL_AUDIO_DEVICE_SAMPLE_FRAMES=2048`) — `VERIFIED (pin: 48015f9)`.
- **Graphics Stack:** Built-in `LTW` (native GLES) + Mesa `26.3.2` (`Zink` + `Freedreno KGSL`) + `libfactorio_gl_layer.so` (ASTC 4x4 cache + Low-sprite BC halving; bypassed when `!low && !astc`) + `mojoexec` AdrenoTools `.zip` importer + `libfa_drivercheck.so`/`libfa_speedtest.so` (chunked double-buffered fences) — `VERIFIED (pin: 48015f9)`.
- **CI Workflows (all 3 green):** `native-ci.yml` (`51754261482`), `graphics-backends.yml` (`51754261470`), `android-apk-ci.yml` (`51754261462`) — `VERIFIED (pin: 48015f9)`.
- **OP12 / Adreno 750 live gate:** Factorio `2.1.25` arm64 passed clean exit 0 on `freedreno-kgsl` (`0.8 ms/f` @ `2376x1080`), `ltw-native` (`0.7 ms/f`), and `zink-custom` (`Banners-AIO 1223-r2`, `0.9 ms/f`); `05-freedreno-kgsl-wait-timeout-ms.patch` fixed ns->ms timeout (`46.5ms` -> `9.3ms`) — `VERIFIED (pin: 51e202d)`.
- **Mali-G57 `LTW` & `PanVK` live gates:** `patches/ltw/ltw-mali-no-timer-query.patch` fixed Mali `r32p1` `eglDestroyContext` `sem_wait` hang (`Factorio 2.1.25`, `ltw-native`, `glLayer=true`, `astc=true` -> exit 0; `drivercheck` `3.9 ms/f` @ `1208x540`) — `VERIFIED (pin: 48015f9)`. `PanVK g57fix4` (`144d20273910fbd5`) cleared flashing stripes with `TOTAL_MALI_FAULTS=0` (`22–38.5 FPS`, clean defaults) — `VERIFIED (pin: 144d20273910fbd5)`.

## Active Working Set
- `native/gl_layer/` & `native/graphics/`: Factorio BC format audit, ASTC/RGTC interception, `drivercheck.c` renderer reporting.
- `app/src/main/java/io/github/cozmicat123/factorio/core/{drivers,runtime,game}/`: `DriverProbe.kt`, `DriverStore.kt`, `BackendPlanner.kt`, `FactorioConfig.kt` (OP12 minor fixes + external GL/EGL `.zip` loader).
- `patches/ltw/` & `patches/mesa/`: Declarative upstream graphics patches (6 Mesa, 8 LTW).

## Decisions & Dead Ends (do not retry failed paths)
| Decision | Evidence (`VERIFIED (pin: ...)`) | Dead Ends Ruled Out |
| --- | --- | --- |
| `SurfaceView` only (no `TextureView`/ASR) | On-device test + `SurfaceViewSurfaceProvider.java:21-47` (`pin: 48015f9`) | `TextureView` causes 90-deg pre-rotation flip & double-compositing |
| Split Mesa `26.3.2` Zink gate on `VK_KHR_maintenance5` | OP12 stock `0762.43` fails `0x3001`; Mojo bypass corrupts (`pin: 48015f9`) | Legacy Mesa `23.0.4` Zink; Khronos timeline layer (pruned `48015f9`); Mojo `justicia-h2` `libEGL_mesa.so` (anti-reuse throttling) |
| Built-in `LTW` (native GLES) + planned external GL `.zip` | `LTW` `1.6 MB` vs `MobileGlues` bloat (`pin: 48015f9`) | `LTW · ANGLE` (dropped `0079cd8`); built-in `MobileGlues`; `leegao/bcn_layer` & `Pipetto-crypto` wrappers |
| Gate `GL_EXT_disjoint_timer_query` on ARM Mali DDK | `LXX507` 1s repro + live `2.1.25` exit 0 (`pin: 48015f9`) | `glQueryCounterEXT` on untouched/surfaceless FBO leaks Pool 2 slot -> `sem_wait` deadlock |
| Upstream `PanVK g57fix4` for Mali-G57 stripes | `LXX507` `dmesg` `TOTAL_MALI_FAULTS=0` (`pin: 144d20273910fbd5`) | Runtime `PANVK_DEBUG` flags (`noafbc`, `no_crc`, `wsi_no_afbc`, `implicit_others_inv`, `sync`, `cached_before_coherent`, `no_wb_mmap`, `no_user_mmap_sync`, `PANVK_BARRIER_IMAGES=1`) on `9b130ff80516e171` |
| Keep `Compression.GPU` off on Adreno `LTW`; bypass no-op `gl_layer` | Adreno `LTW` stubs `glCopyImageSubData` (`copies=0`, `BackendPlanner.kt:161,248-260`, `pin: 48015f9`) | Unconditional `gl_layer` wrapping on Adreno `LTW` when `!low && !astc` |
| No `android:isGame`; `getFilesDir()` + `GameFilesProvider` | `AndroidManifest.xml:22-31,73-82` (`pin: 48015f9`) | `appCategory="game"` (OEM throttling halves UPS); `MANAGE_EXTERNAL_STORAGE` / FUSE runtime paths |

## Open Items (`HYPOTHESIS` / Unverified)
- **BC4/BC5 (`RGTC`) & `s3tc:NO` on Mali `LTW` (`HYPOTHESIS`):** Old Mali-G615 `ltw-angle` (`0d2adfb`) logs showed `RGTC NO` BC4/BC5 readback corruption (`252,253,255` / `77,195,116`), `[alpha-mask]`/`[shadow]` atlases omitting `[not-compressed]`, and `s3tc:NO` (`2921 MB` VRAM) despite `astc=true`, alongside flickery black squares, broken water, and missing biome blending — audit live on `48015f9` in Phase 2B Item (1).
- **OP12 minor findings (audited `48015f9`):** `DriverProbe.kt:381-383` (`"zink" !in it`) filters out `drivercheck.c:950`'s `drivercheck: zink Vulkan 1.4(...)` renderer string; `FactorioConfig.kt:70,79,141` unconditionally sets `optimize-for-low-vram=true` on first run regardless of RAM (confirm whether intended on 16 GB).
- **External Bionic OpenGL/EGL `.zip` loader:** Design & wire runtime-swapped loader (Gallium Mesa `Panfrost`/`RadeonSI`/newer `Freedreno` or standalone Bionic `MobileGlues`).
- **Queued for Phase 3B (do NOT work on in Phase 2B):** 6 app-shell fixes itemized with audited `file:line` in `docs/android-app.md` (`POST_NOTIFICATIONS`, Wayland/X11 guard, `540p`–`720p` UI scale, `astcCache` clobber at `DriverProbe.kt:248`, `GameService` Quit fallback, `setDriverOptions` `commit=true`).

## Milestones & Log
- [x] Phase 0 · [x] Phase 1 (`50246881709`) · [x] Phase 2 (`50346738289` + `50527419979`) · [x] Phase 3A (`0079cd8`)
- [ ] Phase 2B: Graphics Backend Hardening & Phase 0–2 Verification (active — OP12 verified `51e202d`, Mali-G57 `LTW` fixed `48015f9`, Mali-G57 `PanVK g57fix4` verified; BC audit, OP12 minor fixes, external-GL `.zip` loader pending)
- [ ] Phase 3B: Android App Shell Final Fixes & Multi-Device Verification · [ ] Phase 4: Controls & Lifecycle · [ ] Phase 5: Final Audit & Release
- 2026-12-23 (`51e202d`): Closed Phase 0–1 live gate; fixed KGSL wait timeout units, chunked `speedtest.c`, and Adreno `LTW` `gl_layer` bypass; verified live on OnePlus 12 (`2.1.25`).
- 2026-12-25 (`48015f9`): Fixed Mali-G57 `r32p1` `LTW` exit hang (`ltw-mali-no-timer-query.patch`, verified live exit 0); pruned Khronos timeline layer, redundant Mesa patches, and GLX shims.
- 2026-12-28 (`144d20273910fbd5`): Verified JimVulkan `PanVK g57fix4` live on Mali-G57 (`LXX507`) — stripes gone, `TOTAL_MALI_FAULTS=0`; audited live codebase and migrated repo 1:1 to latest `agent-kit`.
