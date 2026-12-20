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
option(FACTORIO_BUILD_APP_JNI "Build Android app JNI library (libfactorio_app.so + liblzma)" OFF)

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

    set(FA_MOJOSDL_DIR "${CMAKE_BINARY_DIR}/_patched/MojoSDL")
    execute_process(
        COMMAND bash "${CMAKE_CURRENT_SOURCE_DIR}/scripts/graphics/stage-mojosdl.sh"
                "${CMAKE_CURRENT_SOURCE_DIR}/third_party/MojoSDL"
                "${CMAKE_CURRENT_SOURCE_DIR}/patches/mojosdl"
                "${FA_MOJOSDL_DIR}"
        RESULT_VARIABLE FA_MOJOSDL_RC
    )
    if(NOT FA_MOJOSDL_RC EQUAL 0)
        message(FATAL_ERROR "Failed to stage patched MojoSDL (rc=${FA_MOJOSDL_RC})")
    endif()

    set(SDL_SHARED ON CACHE BOOL "" FORCE)
    set(SDL_STATIC OFF CACHE BOOL "" FORCE)
    set(SDL_TESTS OFF CACHE BOOL "" FORCE)
    set(SDL_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(SDL_DISABLE_INSTALL ON CACHE BOOL "" FORCE)
    set(SDL_ANDROID_JAR OFF CACHE BOOL "" FORCE)
    add_subdirectory("${FA_MOJOSDL_DIR}" "${CMAKE_BINARY_DIR}/MojoSDL")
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
# 5b. Standalone GL ASTC 4x4 + Low-sprite + OpenGL 3.3->4.1 shim (libfactorio_gl_layer.so)
#     Upstream: JulioFerrero/pocket-foundry@7bb35b37 + ARM-software/astc-encoder@5.7.1
# ---------------------------------------------------------------------------
set(ASTCENC_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/astc-encoder/Source")
file(GLOB ASTCENC_CORE_SOURCES CONFIGURE_DEPENDS "${ASTCENC_DIR}/astcenc_*.cpp")

add_library(astcenc_core STATIC
    ${ASTCENC_CORE_SOURCES}
    native/gl_layer/low-astc-encode.cpp
)
target_include_directories(astcenc_core PRIVATE
    "${ASTCENC_DIR}"
    "${CMAKE_CURRENT_SOURCE_DIR}/native/gl_layer"
)
target_compile_features(astcenc_core PRIVATE cxx_std_17)
set_target_properties(astcenc_core PROPERTIES
    CXX_VISIBILITY_PRESET hidden
    VISIBILITY_INLINES_HIDDEN ON
)
target_compile_definitions(astcenc_core PRIVATE
    NDEBUG
    ASTCENC_SVE=0
    ASTCENC_SSE=0
    ASTCENC_AVX=0
    ASTCENC_POPCNT=0
    ASTCENC_F16C=0
)
if(CMAKE_SYSTEM_PROCESSOR MATCHES "^(aarch64|arm64|ARM64)$" OR ANDROID_ABI STREQUAL "arm64-v8a")
    target_compile_definitions(astcenc_core PRIVATE ASTCENC_NEON=1)
else()
    target_compile_definitions(astcenc_core PRIVATE ASTCENC_NEON=0)
endif()
target_compile_options(astcenc_core PRIVATE -O3)

add_library(factorio_gl_layer SHARED
    native/gl_layer/gl_layer.c
)
target_include_directories(factorio_gl_layer PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}/native/gl_layer"
    "${CMAKE_CURRENT_SOURCE_DIR}/third_party/MojoSDL/include"
)
target_compile_options(factorio_gl_layer PRIVATE
    -Wall -Wextra -Wshadow -Werror
)
target_link_libraries(factorio_gl_layer PRIVATE astcenc_core dl m)
if(NOT ANDROID)
    target_link_libraries(factorio_gl_layer PRIVATE pthread)
endif()
target_link_options(factorio_gl_layer PRIVATE
    -Wl,--exclude-libs,ALL
    "-Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/native/gl_layer/gl_layer.map"
)
if(ANDROID AND ANDROID_NDK)
    target_link_options(factorio_gl_layer PRIVATE -static-libstdc++)
endif()
set_target_properties(factorio_gl_layer PROPERTIES
    OUTPUT_NAME "factorio_gl_layer"
    CXX_VISIBILITY_PRESET hidden
)


# ---------------------------------------------------------------------------
# 5c. GPU-vendor / AdrenoTools / toggle gating + Android EGL drivercheck & speedtest
# ---------------------------------------------------------------------------
add_library(factorio_gpu_gating STATIC
    native/graphics/gpu_gating.c
)
target_include_directories(factorio_gpu_gating PUBLIC
    "${CMAKE_CURRENT_SOURCE_DIR}/native/graphics"
)
target_compile_options(factorio_gpu_gating PRIVATE ${FA_STRICT_C_FLAGS})

if(FACTORIO_BUILD_CLI)
    foreach(tool IN ITEMS drivercheck speedtest)
        add_executable(fa-${tool}
            native/graphics/${tool}.c
        )
        target_include_directories(fa-${tool} PRIVATE
            "${CMAKE_CURRENT_SOURCE_DIR}/native/graphics"
            "${CMAKE_CURRENT_SOURCE_DIR}/third_party/MojoSDL/include"
        )
        target_compile_options(fa-${tool} PRIVATE ${FA_STRICT_C_FLAGS})
        target_link_libraries(fa-${tool} PRIVATE factorio_gpu_gating dl m)
        if(FACTORIO_BUILD_MOJOSDL)
            target_compile_definitions(fa-${tool} PRIVATE FA_HAS_MOJOEXEC=1)
            target_link_libraries(fa-${tool} PRIVATE mojoexec)
        endif()
    endforeach()
endif()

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

# ---------------------------------------------------------------------------
# 7. Android App JNI library (libfactorio_app.so: ELF loader + gpu_gating + multithreaded liblzma)
#    Adapted from JulioFerrero/pocket-foundry@7bb35b37 (app/src/main/cpp/CMakeLists.txt)
# ---------------------------------------------------------------------------
if(FACTORIO_BUILD_APP_JNI)
    include(FetchContent)
    FetchContent_Declare(xz
        URL https://github.com/tukaani-project/xz/releases/download/v5.8.5/xz-5.8.5.tar.gz
        URL_HASH SHA256=7393bd41ebac79c9817547f27b599a55db5574978f5902453f5a9e6665fec789
        DOWNLOAD_EXTRACT_TIMESTAMP TRUE
    )
    FetchContent_GetProperties(xz)
    if(NOT xz_POPULATED)
        FetchContent_Populate(xz)
        set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
        set(XZ_NLS OFF CACHE BOOL "" FORCE)
        add_subdirectory(${xz_SOURCE_DIR} ${xz_BINARY_DIR} EXCLUDE_FROM_ALL)
    endif()

    add_library(factorio_app SHARED
        native/app_jni/factorio_jni.c
        native/app_jni/xz_jni.c
    )
    target_include_directories(factorio_app PRIVATE
        "${xz_SOURCE_DIR}/src/liblzma/api"
    )
    target_compile_options(factorio_app PRIVATE ${FA_STRICT_C_FLAGS} -O2)
    target_link_libraries(factorio_app PRIVATE
        factorio_loader
        factorio_gpu_gating
        liblzma
        dl
    )
    if(ANDROID)
        target_link_libraries(factorio_app PRIVATE log)
    endif()
    target_link_options(factorio_app PRIVATE
        -Wl,--exclude-libs,ALL
        "-Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/native/app_jni/factorio_app.map"
    )
    set_target_properties(factorio_app PROPERTIES
        OUTPUT_NAME "factorio_app"
        C_VISIBILITY_PRESET hidden
    )
endif()
