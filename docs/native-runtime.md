# Subsystem: Native Runtime (ELF Loader, Bionic ABI Shim, SDL3 Bridge & JNI)
Last Verified: 2026-12-28 | Repo Pin: `48015f9`

## Scope & Entry Points
- **Owns:** `CMakeLists.txt`, `native/core/{elf_loader,abi_overrides,alloc_mimalloc,tls_aarch64,log,entry_cli}.c`, `native/core/{loader.h,tls_slow.S}`, `native/sdl_bridge/sdl3_bridge.c`, `native/app_jni/{factorio_jni,xz_jni}.c`, `native/app_jni/factorio_app.map`, `native/tests/{mock_sdl3,test_sdl3_bridge}.c`, and submodules `third_party/{BionicExtras,mimalloc,MojoSDL,mojoexec}`.
- **Does NOT own:** Graphics translation/Mesa/LTW patches (`docs/graphics-backends.md`) or Android Kotlin UI/storage orchestration (`docs/android-app.md`).
- **Entry points:** `native/app_jni/factorio_jni.c` (JNI calls from `FactorioNative.java` -> `elf_loader.c`), `native/app_jni/xz_jni.c` (multithreaded `liblzma` unpacker called from `Archives.kt`), `native/core/entry_cli.c` (`factorio-cli` standalone harness), `native/sdl_bridge/sdl3_bridge.c:SDL_DYNAPI_entry` (loaded via `SDL3_DYNAMIC_API` by Factorio).

## Execution & Data Flow
1. `GameActivity.kt` applies `plan.env` via `FactorioNative.nativeSetEnv` (`setenv` in-process, including `SDL3_DYNAMIC_API=/.../libSDL3_bridge.so`), then launches the Factorio PIE via `factorio_jni.c` -> `elf_loader.c`.
2. `elf_loader.c` maps the untouched `factorio/bin/arm64/factorio` `ET_DYN` ELF, resolves glibc symbols against Bionic + `BionicExtras` + `abi_overrides.c` + static `mimalloc`, patches AArch64 local-exec TLS instructions (`mrs Xn, tpidr_el0`) to `tls_aarch64.c` / `tls_slow.S`, and enters `main`.
3. Factorio calls `SDL_InitDynamicAPI` -> `libSDL3_bridge.so:SDL_DYNAPI_entry` (`1315` slots) -> statically/linked `MojoSDL` (`SDL 3.5.0`) -> Android `SurfaceView`, input, and `AAudio`.
4. On exit, `nativeExit` calls `_exit(rc)` so process destructors do not unload EGL while Android `hwui` is still drawing.

## Invariants & Non-Obvious Traps (`VERIFIED`)
- **Exact 49 missing glibc symbols vs. Android 17 Bionic (`1777` exports vs. `437` Factorio undefs, `pin: 2.1.23`):**
  `__ctype_b_loc`, `__ctype_tolower_loc`, `__duplocale`, `__errno_location`, `__freelocale`, `__getauxval`, `__h_errno_location`, `__isoc23_fscanf`, `__isoc23_sscanf`, `__isoc23_strtol`, `__isoc23_strtoll`, `__isoc23_strtoul`, `__isoc23_strtoull`, `__isoc23_vsscanf`, `__isoc23_wcstol`, `__isoc99_sscanf`, `__iswctype_l`, `__libc_single_threaded`, `__libc_start_main`, `__newlocale`, `__nl_langinfo_l`, `__sigsetjmp`, `__strcoll_l`, `__strftime_l`, `__strtod_l`, `__strtof_l`, `__strxfrm_l`, `__towlower_l`, `__towupper_l`, `__uselocale`, `__wcscoll_l`, `__wcsftime_l`, `__wcsxfrm_l`, `__wctype_l`, `__xpg_basename`, `__xpg_strerror_r`, `_dl_find_object`, `bcmp`, `bind_textdomain_codeset`, `bindtextdomain`, `dgettext`, `getcontext`, `gettext`, `makecontext`, `malloc_trim`, `pthread_setcanceltype`, `res_nquery`, `secure_getenv`, `setcontext`.
- **Verified Android Bionic AArch64 struct sizes/offsets (`pin: 2.1.23`):**
  `pthread_t=8`, `pthread_mutex_t=40`, `pthread_cond_t=48`, `pthread_rwlock_t=56`, `pthread_attr_t=56`, `sem_t=16`, `sigset_t=8`, `jmp_buf=256`, `sigjmp_buf=264`, `struct stat=128 (st_size@48, st_mtim@88)`, `struct statvfs=112`, `struct dirent=280 (d_name@19)`, `struct addrinfo=48 (ai_addr@32, ai_next@40)`, `struct rlimit=16`, `struct tm=56`.
- **Six ABI divergences handled in `native/core/` (`pin: 48015f9`):**
  1. Local-exec TLS (`mrs Xn, tpidr_el0`) redirected to per-thread fake TLS block in `TLS_SLOT_APP=2`; `fa_tls_slow` in `tls_slow.S` must preserve `q8..q15` upper 64 bits per AAPCS64 (`1c9a276`) and emit `.section .note.GNU-stack,"",%progbits`.
  2. `struct addrinfo` field order (`ai_addr` vs `ai_canonname`) and `EAI_*`/`AI_*` enum translation across `getaddrinfo`/`freeaddrinfo`/`gai_strerror`/`getnameinfo`.
  3. `struct sigaction` 128-byte glibc `sigset_t` -> 8-byte Bionic `sigset_t` and stripping glibc `SA_RESTORER` (`0x04000000`).
  4. `sysconf(_SC_*)` glibc-to-Bionic constant translation.
  5. `libstdc++` GNU locale emulation (`struct __locale_struct`: `ctype_b`, `ctype_tolower`, `ctype_toupper`, `names[13]`) with `_Alignas(64)` on `_Thread_local g_cur_locale` (`PT_TLS >= 64`).
  6. `__cxa_thread_atexit_impl` passes loader's `&__dso_handle` so Bionic does not abort on unknown `soinfo`.
- **Additional runtime shims (`pin: 48015f9`):** `/proc/self/exe` redirect; `dlopen` strips `RTLD_DEEPBIND` (`0x8`); loader-aware `_dl_find_object`/`dl_iterate_phdr`/`dladdr`; API-29 fallbacks (`pthread_cond_clockwait`, `posix_spawn_file_actions_addchdir_np`); 11 offline Steamworks stubs; static `mimalloc` (`MI_OVERRIDE=OFF`, `MI_OPT_ARCH=OFF` for baseline `arm64-v8a` + `-moutline-atomics`).
- **Build & CMake invariants (`pin: 48015f9`):** Keep `CMAKE_C_EXTENSIONS ON` (`BionicExtras/ucontext` GNU `asm`), inject `-include stdbool.h` onto `mojoexec` from top-level `CMakeLists.txt`, link with `-Wl,-z,max-page-size=16384` (16 KB alignment), and pass `-DANDROID_ABI=arm64-v8a` on local Termux builds.

## Blast-Radius Table (Read Before Editing)
| If You Change | Must Also Inspect / Update | Verification Command |
| --- | --- | --- |
| `native/core/` ABI shims or `tls_slow.S` | `loader.h`, `CMakeLists.txt`, `native-ci.yml` ELF/TLS audit | `native-ci.yml` (NDK `-Werror` + `clang-tidy` + ELF audit) + `factorio-cli --version` |
| `third_party/MojoSDL` or `sdl3_bridge.c` | `native/tests/{mock_sdl3,test_sdl3_bridge}.c`, `CMakeLists.txt` | Host ASan+UBSan `test_sdl3_bridge` + live Android launch past `Initialised OpenGL` |
| `native/app_jni/*` or `factorio_app.map` | `FactorioNative.java`, `Archives.kt`, `CMakeLists.txt` | `native-ci.yml` + `android-apk-ci.yml` + real `.tar.xz` import on device |
| `third_party/mojoexec` | `CMakeLists.txt` (`-include stdbool.h`), `native/graphics/drivercheck.c`, `BackendPlanner.kt` | `native-ci.yml` + `fa-drivercheck zink-probe` with custom Vulkan `.zip` |

## Upstream Mirrors
| Upstream (`repo@sha:file:line`) | Local Path | Divergence / Patch |
| --- | --- | --- |
| `Yarpopcat08/BionicExtras@2e8a3741` | `third_party/BionicExtras` | Verbatim submodule; extended in `native/core/abi_overrides.c` |
| `microsoft/mimalloc@d152301e` (`v3.7.2`) | `third_party/mimalloc` | Verbatim submodule (`MI_OVERRIDE=OFF`, `MI_OPT_ARCH=OFF` in `CMakeLists.txt`) |
| `MojoLauncher/mojoexec@52e770a6` | `third_party/mojoexec` | Verbatim submodule (`-include stdbool.h` injected via `CMakeLists.txt`) |
| `MojoLauncher/MojoSDL@4c885be2` (`SDL 3.5.0`) | `third_party/MojoSDL` | Verbatim submodule (obsolete AAudio patches dropped in `afb4032`); bridged via `native/sdl_bridge/sdl3_bridge.c` |
