cmake_minimum_required(VERSION 3.22)
project(factorio_android LANGUAGES C CXX ASM)

set(CMAKE_C_STANDARD 17)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_C_EXTENSIONS ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(CMAKE_EXPORT_COMPILE_COMMANDS ON)

if(ANDROID)
    add_link_options(-Wl,-z,max-page-size=16384)
endif()

option(FACTORIO_BUILD_MOJOSDL "Build MojoSDL + mojoexec (requires Android NDK)" ${ANDROID})
option(FACTORIO_BUILD_CLI "Build Termux/Android CLI loader binary (factorio-cli)" ON)

# Place all runtime artifacts in a single directory so dlopen finds sibling .so files cleanly.
set(CMAKE_RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/bin")
set(CMAKE_LIBRARY_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/bin")

set(FA_STRICT_C_FLAGS
    -Wall -Wextra -Werror
    -Wshadow -Wundef -Wnull-dereference
    -Wstrict-prototypes -Wmissing-prototypes
    -Werror=format-security
)

# ---------------------------------------------------------------------------
# 1. Layer 1 Bionic shim: Yarpopcat08/BionicExtras (pinned submodule, untouched)
# ---------------------------------------------------------------------------
add_subdirectory(third_party/BionicExtras)

# ---------------------------------------------------------------------------
# 2. Allocator: microsoft/mimalloc v3.7.2 (static, MI_OVERRIDE=OFF)
# ---------------------------------------------------------------------------
set(MI_OVERRIDE OFF CACHE BOOL "" FORCE)
set(MI_OVERRIDE_CXX OFF CACHE BOOL "" FORCE)
set(MI_BUILD_SHARED OFF CACHE BOOL "" FORCE)
set(MI_BUILD_STATIC ON CACHE BOOL "" FORCE)
set(MI_BUILD_OBJECT OFF CACHE BOOL "" FORCE)
set(MI_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(MI_INSTALL_TOPLEVEL OFF CACHE BOOL "" FORCE)
set(MI_OPT_ARCH OFF CACHE BOOL "" FORCE)
add_subdirectory(third_party/mimalloc)

# ---------------------------------------------------------------------------
# 3. Optional MojoExec + MojoSDL (built in Android NDK / APK builds)
# ---------------------------------------------------------------------------
if(FACTORIO_BUILD_MOJOSDL)
    add_subdirectory(third_party/mojoexec)
    # Upstream mojoexec uses bool/true/false in C17 without <stdbool.h>
    target_compile_options(mojoexec PRIVATE -include stdbool.h)

    set(SDL_SHARED ON CACHE BOOL "" FORCE)
    set(SDL_STATIC OFF CACHE BOOL "" FORCE)
    set(SDL_TESTS OFF CACHE BOOL "" FORCE)
    set(SDL_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(SDL_DISABLE_INSTALL ON CACHE BOOL "" FORCE)
    set(SDL_ANDROID_JAR OFF CACHE BOOL "" FORCE)
    add_subdirectory(third_party/MojoSDL)
    target_link_libraries(SDL3-shared PRIVATE mojoexec)
endif()

# ---------------------------------------------------------------------------
# 4. Core C17 in-process ELF loader + Layer 2 Bionic ABI override shim
# ---------------------------------------------------------------------------
add_library(factorio_loader STATIC
    native/core/log.c
    native/core/tls_slow.S
    native/core/tls_aarch64.c
    native/core/alloc_mimalloc.c
    native/core/abi_overrides.c
    native/core/elf_loader.c
)
target_include_directories(factorio_loader PUBLIC
    "${CMAKE_CURRENT_SOURCE_DIR}/native/core"
)
target_compile_options(factorio_loader PRIVATE
    $<$<COMPILE_LANGUAGE:C>:${FA_STRICT_C_FLAGS}>
)
target_link_libraries(factorio_loader PUBLIC mimalloc-static dl)
if(ANDROID)
    target_link_libraries(factorio_loader PUBLIC log)
endif()

# ---------------------------------------------------------------------------
# 5. SDL3_DYNAMIC_API bridge (libSDL3_bridge.so)
# ---------------------------------------------------------------------------
add_library(SDL3_bridge SHARED
    native/sdl_bridge/sdl3_bridge.c
)
target_include_directories(SDL3_bridge PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}/third_party/MojoSDL/src/dynapi"
)
target_compile_options(SDL3_bridge PRIVATE ${FA_STRICT_C_FLAGS})
target_link_libraries(SDL3_bridge PRIVATE dl)
set_target_properties(SDL3_bridge PROPERTIES
    OUTPUT_NAME "SDL3_bridge"
    C_VISIBILITY_PRESET hidden
)

# ---------------------------------------------------------------------------
# 6. CLI smoke runner (Termux / adb shell headless --version & --benchmark)
# ---------------------------------------------------------------------------
if(FACTORIO_BUILD_CLI)
    add_executable(factorio-cli
        native/core/entry_cli.c
    )
    target_compile_options(factorio-cli PRIVATE ${FA_STRICT_C_FLAGS})
    target_link_libraries(factorio-cli PRIVATE factorio_loader)
    add_dependencies(factorio-cli bionicextras SDL3_bridge)
endif()
