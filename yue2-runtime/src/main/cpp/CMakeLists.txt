cmake_minimum_required(VERSION 3.22)
project(yue2runtime C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# ---- NPU capability probe (no dependencies) ---------------------------------
add_library(yue2probe SHARED npu_probe.c)
target_compile_options(yue2probe PRIVATE -Wall -Wextra -Werror -O2)
target_link_libraries(yue2probe PRIVATE dl log)

# ---- YuE2 engine: yue2.cpp + its ggml, CPU backend only (milestone 3) -------
# yue2.cpp is a pinned git submodule (third_party/yue2.cpp, MIT); see NOTICE.
set(YUE2_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/yue2.cpp")
get_filename_component(YUE2_DIR "${YUE2_DIR}" ABSOLUTE)
if(NOT EXISTS "${YUE2_DIR}/src/pipeline.h")
    message(FATAL_ERROR "yue2.cpp not found at ${YUE2_DIR}: run git submodule update --init --recursive")
endif()

# Tensor names can exceed ggml's default 64 (yue2.cpp sets the same)
add_compile_definitions(GGML_MAX_NAME=128)

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
set(GGML_OPENCL OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
# Snapdragon 8 Elite Gen 5 (Oryon) and other recent arm64 cores: dot product, fp16 and int8
# matrix multiply. A phone without i8mm would fault here; the device check reports the SoC.
set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16+i8mm" CACHE STRING "" FORCE)
# Hexagon NPU backend (milestone 4), built only when the Hexagon SDK is given
# (-DYUE2_HEXAGON_SDK=<sdk root>, from the Snapdragon toolchain image). It also builds the DSP-side
# libggml-htp-v*.so, which the app ships and FastRPC loads onto the cDSP.
if(YUE2_HEXAGON_SDK)
    set(GGML_HEXAGON ON CACHE BOOL "" FORCE)
    set(HEXAGON_SDK_ROOT "${YUE2_HEXAGON_SDK}" CACHE PATH "" FORCE)
    set(PREBUILT_LIB_DIR "android_aarch64" CACHE STRING "" FORCE)
    file(READ "${YUE2_HEXAGON_SDK}/hexagon_sdk.json" YUE2_HEX_JSON)
    string(JSON YUE2_HEX_TOOLS GET "${YUE2_HEX_JSON}" "root" "tools" "info" 0 "path")
    set(HEXAGON_TOOLS_ROOT "${YUE2_HEXAGON_SDK}/${YUE2_HEX_TOOLS}" CACHE PATH "" FORCE)
    message(STATUS "YuE2: Hexagon NPU backend ON (SDK ${YUE2_HEXAGON_SDK})")
else()
    set(GGML_HEXAGON OFF CACHE BOOL "" FORCE)
    message(STATUS "YuE2: Hexagon NPU backend OFF (no YUE2_HEXAGON_SDK)")
endif()
# ggml is built from a patched copy in the build folder so the submodule stays pristine. The patches
# (ours, MIT, in third_party/patches) are listed here in order; the copy is redone only when the
# submodule commit or a patch changes, and a patch that no longer applies stops the build.
set(YUE2_GGML_PATCHES
    "${YUE2_DIR}/../patches/ggml-hexagon-sin.patch")
set(YUE2_GGML_DIR "${CMAKE_CURRENT_BINARY_DIR}/ggml-patched")
execute_process(COMMAND git -C "${YUE2_DIR}/ggml" rev-parse HEAD
                OUTPUT_VARIABLE YUE2_GGML_REV OUTPUT_STRIP_TRAILING_WHITESPACE ERROR_QUIET)
set(YUE2_GGML_STAMP "rev=${YUE2_GGML_REV}")
foreach(P ${YUE2_GGML_PATCHES})
    file(SHA256 "${P}" H)
    string(APPEND YUE2_GGML_STAMP " ${H}")
endforeach()
set(YUE2_GGML_OLD_STAMP "")
if(EXISTS "${YUE2_GGML_DIR}.stamp")
    file(READ "${YUE2_GGML_DIR}.stamp" YUE2_GGML_OLD_STAMP)
endif()
if(NOT YUE2_GGML_OLD_STAMP STREQUAL YUE2_GGML_STAMP OR NOT EXISTS "${YUE2_GGML_DIR}/CMakeLists.txt")
    find_program(YUE2_PATCH_EXE patch REQUIRED)
    file(REMOVE_RECURSE "${YUE2_GGML_DIR}")
    file(COPY "${YUE2_DIR}/ggml/" DESTINATION "${YUE2_GGML_DIR}" PATTERN ".git" EXCLUDE)
    foreach(P ${YUE2_GGML_PATCHES})
        execute_process(COMMAND "${YUE2_PATCH_EXE}" -p1 --forward --batch -i "${P}"
                        WORKING_DIRECTORY "${YUE2_GGML_DIR}" RESULT_VARIABLE R OUTPUT_VARIABLE O ERROR_VARIABLE E)
        if(NOT R EQUAL 0)
            message(FATAL_ERROR "YuE2: ggml patch ${P} does not apply: ${O}${E}")
        endif()
        message(STATUS "YuE2: applied ${P}")
    endforeach()
    file(WRITE "${YUE2_GGML_DIR}.stamp" "${YUE2_GGML_STAMP}")
endif()
add_subdirectory("${YUE2_GGML_DIR}" ggml)

add_library(yue2_yyjson STATIC "${YUE2_DIR}/vendor/yyjson/yyjson.c")
target_include_directories(yue2_yyjson PUBLIC "${YUE2_DIR}/vendor/yyjson")
target_compile_options(yue2_yyjson PRIVATE -w)

# yue2.cpp embeds its version; we generate the same header from the pinned commit
set(YUE2_VERSION_STRING "1c5453a (pinned submodule)")
file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/version.h" "#pragma once\n#define YUE2_VERSION \"${YUE2_VERSION_STRING}\"\n")

# One build-time change to upstream, made on a copy so the submodule stays pristine: the CPU thread
# count. Upstream uses half the cores (made for desktops with SMT); the SM8850's 8 cores are all
# performance cores. The engine sets yue2_cpu_threads_override per job (0 keeps upstream's choice).
set(YUE2_SRC "${CMAKE_CURRENT_BINARY_DIR}/yue2src")
file(GLOB YUE2_SRC_FILES "${YUE2_DIR}/src/*")
file(REMOVE_RECURSE "${YUE2_SRC}")  # a clean copy each configure, so the patches below apply once
file(COPY ${YUE2_SRC_FILES} DESTINATION "${YUE2_SRC}")
file(READ "${YUE2_DIR}/src/backend.h" YUE2_BACKEND_H)
set(YUE2_THREADS_OLD "static int backend_cpu_n_threads(void) {\n    int n = (int) std::thread::hardware_concurrency() / 2;")
set(YUE2_THREADS_NEW "inline int yue2_cpu_threads_override = 0;  // YuE2-Android patch\ninline const char * yue2_current_label = nullptr;  // YuE2-Android patch\nstatic int backend_cpu_n_threads(void) {\n    if (yue2_cpu_threads_override > 0) return yue2_cpu_threads_override;\n    int n = (int) std::thread::hardware_concurrency() / 2;")
string(FIND "${YUE2_BACKEND_H}" "${YUE2_THREADS_OLD}" YUE2_THREADS_AT)
if(YUE2_THREADS_AT EQUAL -1)
    message(FATAL_ERROR "yue2.cpp backend.h changed: update the thread-count patch in this file")
endif()
string(REPLACE "${YUE2_THREADS_OLD}" "${YUE2_THREADS_NEW}" YUE2_BACKEND_H "${YUE2_BACKEND_H}")
# Remember which stage (LM, NAR, VAE...) is initialising, for the placement report.
set(YUE2_INIT_OLD "static BackendPair backend_init(const char * label) {\n")
string(FIND "${YUE2_BACKEND_H}" "${YUE2_INIT_OLD}" YUE2_INIT_AT)
if(YUE2_INIT_AT EQUAL -1)
    message(FATAL_ERROR "yue2.cpp backend.h changed: update the backend_init patch in this file")
endif()
string(REPLACE "${YUE2_INIT_OLD}" "${YUE2_INIT_OLD}    yue2_current_label = label;  // YuE2-Android patch\n" YUE2_BACKEND_H "${YUE2_BACKEND_H}")
# Placement report (our own file, MIT): wraps ggml_backend_sched_alloc_graph for the modules.
string(APPEND YUE2_BACKEND_H "\n#include \"yue2_hooks.h\"  // YuE2-Android patch\n")
string(APPEND YUE2_BACKEND_H "\n#include \"yue2_placement.h\"  // YuE2-Android patch\n")
string(APPEND YUE2_BACKEND_H "\n#include \"yue2_split.h\"  // YuE2-Android patch\n")
file(WRITE "${YUE2_SRC}/backend.h" "${YUE2_BACKEND_H}")
# Source patches (ours, MIT, in third_party/patches), applied in order to the copy; paths are
# relative to the yue2.cpp root (a/src/...). One that no longer applies stops the build.
set(YUE2_SRC_PATCHES
    "${YUE2_DIR}/../patches/yue2-lm-head-window.patch"
    "${YUE2_DIR}/../patches/yue2-vae-row-split.patch"
    "${YUE2_DIR}/../patches/yue2-two-sessions.patch"
    "${YUE2_DIR}/../patches/yue2-side-pass.patch"
    "${YUE2_DIR}/../patches/yue2-end-push.patch"
    "${YUE2_DIR}/../patches/yue2-one-piece.patch"
    "${YUE2_DIR}/../patches/yue2-checkpoint.patch")
find_program(YUE2_PATCH_EXE patch REQUIRED)
foreach(P ${YUE2_SRC_PATCHES})
    execute_process(COMMAND "${YUE2_PATCH_EXE}" -p2 --forward --batch -i "${P}"
                    WORKING_DIRECTORY "${YUE2_SRC}" RESULT_VARIABLE R OUTPUT_VARIABLE O ERROR_VARIABLE E)
    if(NOT R EQUAL 0)
        message(FATAL_ERROR "YuE2: yue2.cpp patch ${P} does not apply: ${O}${E}")
    endif()
    message(STATUS "YuE2: applied ${P}")
endforeach()
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS ${YUE2_SRC_PATCHES} ${YUE2_GGML_PATCHES})

add_library(yue2engine SHARED
    yue2_engine_jni.cpp
    "${YUE2_SRC}/request.cpp"
    "${YUE2_SRC}/model-store.cpp"
)
target_include_directories(yue2engine PRIVATE "${YUE2_SRC}" "${YUE2_DIR}" "${CMAKE_CURRENT_BINARY_DIR}" "${CMAKE_CURRENT_SOURCE_DIR}")
target_include_directories(yue2engine SYSTEM PRIVATE "${YUE2_GGML_DIR}/include")
target_compile_options(yue2engine PRIVATE -O3 -Wno-unused-function -Wno-unused-parameter)
target_link_libraries(yue2engine PRIVATE ggml ggml-base ggml-cpu yue2_yyjson log android)

if(YUE2_HEXAGON_SDK)
    # The DSP-side libraries (one per Hexagon version: SM8550 v73, SM8650 v75, SM8750 v79,
    # SM8850 v81) are external projects; build them with the engine and place them next to it so
    # the APK carries them. FastRPC loads the matching one onto the cDSP at run time.
    set(YUE2_HTP_VERSIONS v73 v75 v79 v81)
    foreach(V ${YUE2_HTP_VERSIONS})
        add_dependencies(yue2engine htp-${V})
        add_custom_command(TARGET yue2engine POST_BUILD
            COMMAND ${CMAKE_COMMAND} -E copy_if_different
                "${CMAKE_CURRENT_BINARY_DIR}/ggml/src/ggml-hexagon/libggml-htp-${V}.so"
                "$<TARGET_FILE_DIR:yue2engine>/libggml-htp-${V}.so")
    endforeach()
    target_compile_definitions(yue2engine PRIVATE YUE2_HEXAGON=1)
endif()
