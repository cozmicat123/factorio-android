# Subsystem: Native Runtime (ELF Loader, Bionic ABI Shim, SDL3 Bridge & JNI)
Last Verified: 2026-12-29 | Repo Pin: `0fe4a1c`

## Scope & Entry Points
- **Owns:** `CMakeLists.txt`, `native/core/{elf_loader,abi_overrides,alloc_mimalloc,tls_aarch64,log,entry_cli}.c`, `native/core/{loader.h,tls_slow.S}`, `native/sdl_bridge/sdl3_bridge.c`, `native/app_jni/{factorio_jni,xz_jni}.c`, `native/app_jni/factorio_app.map`, `native/tests/{mock_sdl3,test_sdl3_bridge}.c`, and submodules `third_party/{BionicExtras,mimalloc,MojoSDL,mojoexec}` (+ `FetchContent` `xz 5.8.5`).
- **Does NOT own:** Graphics translation/Mesa/LTW patches (`docs/graphics-backends.md`) or Android Kotlin UI/storage orchestration (`docs/android-app.md`).
- **Entry points:** `native/app_jni/factorio_jni.c:106` (`FactorioNative.nativeRunFactorio` -> `fa_elf_run`), `native/app_jni/factorio_jni.c:164` (`nativeExit` -> `_exit`), `native/app_jni/xz_jni.c:57` (`NativeXz.{open,decode,close}` called by `Archives.kt:115-124`), `native/core/entry_cli.c` (`factorio-cli`), `native/sdl_bridge/sdl3_bridge.c:32` (`SDL_DYNAPI_entry`).

## Execution & Data Flow
1. `GameActivity.kt:116-145` sets `plan.env` via `FactorioNative.nativeSetEnv` (`setenv`, incl. `SDL3_DYNAMIC_API` + `FACTORIO_SDL_LIBRARY`), configures `MojoExec`, initializes `MojoSDL`, and starts `fa-main` (`GameActivity.kt:266-275`).
2. `factorio_jni.c:155` calls `fa_elf_run` (`elf_loader.c`): maps untouched `factorio/bin/arm64/factorio` `ET_DYN` PIE, resolves symbols via Layer 2 `abi_overrides.c` + `alloc_mimalloc.c` -> Layer 1 `BionicExtras` -> Bionic, patches AArch64 `mrs Xt, tpidr_el0` sites (`tls_aarch64.c:77-150`) to trampolines backed by `tls_slow.S`, runs init arrays, and invokes `main` (`elf_loader.c:407-415`).
3. Factorio invokes `SDL_InitDynamicAPI` -> `libSDL3_bridge.so:SDL_DYNAPI_entry(apiver=2)` (`sdl3_bridge.c:32-74`), which `dlopen`s `FACTORIO_SDL_LIBRARY` (`libSDL3.so`) and fills the jump table ordered from `third_party/MojoSDL/src/dynapi/SDL_dynapi_procs.h`.
4. On exit, `GameActivity.finishAndExit()` (`GameActivity.kt:315-321`) stops `FactorioLogWatch`/`GameService` and calls `FactorioNative.nativeExit()` (`factorio_jni.c:164-171`, `fflush(NULL)` + `_exit(code)`), avoiding `FINI_ARRAY` teardown crashes (e.g. QCOM `vkbhidlbase.so`) and EGL unload while `hwui` draws.

## Invariants & Non-Obvious Traps (`VERIFIED`)
- **49 missing glibc symbols vs. Android 17 Bionic (`1777` exports vs. `437` Factorio undefs, `pin: 2.1.23`):**
  `__ctype_b_loc`, `__ctype_tolower_loc`, `__duplocale`, `__errno_location`, `__freelocale`, `__getauxval`, `__h_errno_location`, `__isoc23_fscanf`, `__isoc23_sscanf`, `__isoc23_strtol`, `__isoc23_strtoll`, `__isoc23_strtoul`, `__isoc23_strtoull`, `__isoc23_vsscanf`, `__isoc23_wcstol`, `__isoc99_sscanf`, `__iswctype_l`, `__libc_single_threaded`, `__libc_start_main`, `__newlocale`, `__nl_langinfo_l`, `__sigsetjmp`, `__strcoll_l`, `__strftime_l`, `__strtod_l`, `__strtof_l`, `__strxfrm_l`, `__towlower_l`, `__towupper_l`, `__uselocale`, `__wcscoll_l`, `__wcsftime_l`, `__wcsxfrm_l`, `__wctype_l`, `__xpg_basename`, `__xpg_strerror_r`, `_dl_find_object`, `bcmp`, `bind_textdomain_codeset`, `bindtextdomain`, `dgettext`, `getcontext`, `gettext`, `makecontext`, `malloc_trim`, `pthread_setcanceltype`, `res_nquery`, `secure_getenv`, `setcontext`.
- **Verified Android Bionic AArch64 struct sizes/offsets (`pin: 2.1.23`):**
  `pthread_t=8`, `pthread_mutex_t=40`, `pthread_cond_t=48`, `pthread_rwlock_t=56`, `pthread_attr_t=56`, `sem_t=16`, `sigset_t=8`, `jmp_buf=256`, `sigjmp_buf=264`, `struct stat=128 (st_size@48, st_mtim@88)`, `struct statvfs=112`, `struct dirent=280 (d_name@19)`, `struct addrinfo=48 (ai_addr@32, ai_next@40)`, `struct rlimit=16`, `struct tm=56`.
- **Core ABI shims (`native/core/abi_overrides.c`, `tls_aarch64.c`, `tls_slow.S`, `alloc_mimalloc.c`, `pin: 48015f9`):**
  1. Local-exec TLS (`loader.h:14`, `FA_TLS_SLOT=2`): `tls_aarch64.c:32-48` allocates Variant I TLS blocks per thread via `mmap` + `pthread_key_create`; `tls_slow.S:13-86` preserves `x1..x18`, `x29..x30`, `NZCV`, and all 128-bit `q0..q31` (AAPCS64 only callee-saves `d8..d15`) and marks `.section .note.GNU-stack,"",%progbits`.
  2. `struct addrinfo` (`abi_overrides.c:253-352`): translates field order and `AI_*`/`EAI_*` enums.
  3. `struct sigaction` (`abi_overrides.c:220`): translates 128-byte glibc `sigset_t` to 8-byte Bionic `sigset_t` and strips `SA_RESTORER` (`0x04000000`).
  4. `sysconf(_SC_*)` (`abi_overrides.c:365`): maps glibc constants to Bionic.
  5. `libstdc++` GNU locale (`abi_overrides.c:62-208`): emulates `fa_glibc_locale` with `_Alignas(64) _Thread_local g_cur_locale` (`abi_overrides.c:79`) so executable `PT_TLS >= 64` (checked in `native-ci.yml:232-238`).
  6. `__cxa_thread_atexit_impl` (`abi_overrides.c:399`): passes loader `&__dso_handle` to prevent Bionic `soinfo` abort.
  7. Extra shims: `s_dlopen` strips `RTLD_DEEPBIND` (`0x8`, line 490); loader-aware `_dl_find_object`/`dl_iterate_phdr`/`dladdr` (lines 447–477); `/proc/self/exe` redirect in `readlink`/`open`/`fopen`/`realpath` (lines 502–538); GNU gettext stubs (542–545); `res_ninit`/`res_nclose` no-ops (548–549); `s_isoc23_vsscanf` (552, missing `SHIM_PUBLIC` in upstream `BionicExtras`); API-29 fallbacks `pthread_cond_clockwait` (580) & `posix_spawn_file_actions_addchdir_np` (594); 11 offline Steamworks stubs (607–655).
- **Allocator & `xz` JNI (`pin: 48015f9`):** `alloc_mimalloc.c` guards cross-heap `realloc`/`free`/`malloc_usable_size` with `mi_any_heap_contains(ptr)` (so Bionic-allocated `realpath`/`strdup` buffers free safely) and sets `mi_option_purge_delay=250`; `xz_jni.c` uses `lzma_stream_decoder_mt` (capped at 8 threads, `128 MiB` threading limit, single-threaded fallback) with `GetByteArrayRegion`/`SetByteArrayRegion` bounce buffers (max `16 MiB` chunk, no `GetPrimitiveArrayCritical` held across MT waits).
- **Build & CMake invariants (`CMakeLists.txt`, `pin: 48015f9`):** `CMAKE_C_EXTENSIONS ON` (line 6, required by `BionicExtras/ucontext` GNU `asm`); `-Wl,-z,max-page-size=16384` (line 11); `MI_OVERRIDE=OFF` & `MI_OPT_ARCH=OFF` (lines 37–44); `-include stdbool.h` injected onto `mojoexec` (line 53); `factorio_app` exports only `Java_io_github_cozmicat123_factorio_*` via `factorio_app.map` (`native-ci.yml:265-271` fails on leaked `mi_`/`lzma_`/`fa_elf_`); local Termux builds need `-DANDROID_ABI=arm64-v8a`.

## Blast-Radius Table (Read Before Editing)
| If You Change | Must Also Inspect / Update | Verification Command |
| --- | --- | --- |
| `native/core/` ABI shims or `tls_slow.S` | `loader.h`, `CMakeLists.txt`, `native-ci.yml` (`clang-tidy` + ELF/TLS audit) | `native-ci.yml` + `factorio-cli --version` on device |
| `third_party/MojoSDL` or `sdl3_bridge.c` | `native/tests/{mock_sdl3,test_sdl3_bridge}.c`, `CMakeLists.txt:55-63,90-101` | Host ASan+UBSan `test_sdl3_bridge` + live launch past `Initialised OpenGL` |
| `native/app_jni/*` or `factorio_app.map` | `FactorioNative.java`, `Archives.kt:115-124`, `CMakeLists.txt:210-250` | `native-ci.yml` + `android-apk-ci.yml` + real `.tar.xz` import |
| `third_party/mojoexec` | `CMakeLists.txt:50-53`, `native/graphics/fa_egl_host.h:200-292`, `GameActivity.kt:130-150` | `native-ci.yml` + `fa-drivercheck zink-probe` with custom Vulkan `.zip` |

## Upstream Mirrors
| Upstream (`repo@sha:file:line`) | Local Path | Divergence / Patch |
| --- | --- | --- |
| `Yarpopcat08/BionicExtras@2e8a3741` | `third_party/BionicExtras` | Verbatim submodule; extended in `native/core/abi_overrides.c` |
| `microsoft/mimalloc@d152301e` (`v3.7.2`) | `third_party/mimalloc` | Verbatim submodule (`MI_OVERRIDE=OFF`, `MI_OPT_ARCH=OFF` in `CMakeLists.txt:37-45`) |
| `MojoLauncher/mojoexec@52e770a6` | `third_party/mojoexec` | Verbatim submodule (`-include stdbool.h` via `CMakeLists.txt:53`) |
| `MojoLauncher/MojoSDL@4c885be2` (`SDL 3.5.0`) | `third_party/MojoSDL` | Verbatim submodule (obsolete AAudio patches dropped in `afb4032`); bridged by `native/sdl_bridge/sdl3_bridge.c` |
| `tukaani-project/xz@v5.8.5` (`sha256:7393bd41...`) | `CMakeLists.txt:212-223` (`FetchContent`) | Static `liblzma` wrapped by adapted `native/app_jni/xz_jni.c` (from `pocket-foundry@7bb35b37`) |

## 2026-12-29 Phase 0/1 Audit Verdict (`VERIFIED`)
- **Result:** `NO VERIFIED DEFECTS` across `native/core/`, `native/sdl_bridge/`, and `native/app_jni/` (zero Pocket Foundry code in loader/SDL3 bridge; `xz_jni.c` rewritten with `lzma_stream_decoder_mt` + safe JNI bounce buffers). No Phase 0/1 correctness revisit required.
- **Verified `mimalloc` retention:** Interleaved OP12 A/B benchmark confirmed `mimalloc` v3.7.2 beats Bionic `scudo` by `10.2–16.2%` ms/tick and `6.8–16.8 MiB` lower peak RSS with identical Factorio checksums (`2955447631`).
- **Minor Phase 2B CMake optimization:** Add `set(MI_STATS OFF CACHE BOOL "" FORCE)` and `set(MI_PROFILE OFF CACHE BOOL "" FORCE)` in `CMakeLists.txt:37-45` (currently default `ON` in Release).
- **Non-critical observations (no edit required):** `abi_overrides.c:320` copies `a->ai_flags` from Bionic output; `elf_loader.c:320-325` records only the last `PF_X` `PT_LOAD` (Factorio has 1); `abi_overrides.c:560` (`s_libc_start_main`) is unreachable while `fa_elf_run` calls `main` directly.
