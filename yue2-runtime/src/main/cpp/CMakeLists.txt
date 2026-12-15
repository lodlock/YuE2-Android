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
add_subdirectory("${YUE2_DIR}/ggml" ggml)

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
file(COPY ${YUE2_SRC_FILES} DESTINATION "${YUE2_SRC}")
file(READ "${YUE2_DIR}/src/backend.h" YUE2_BACKEND_H)
set(YUE2_THREADS_OLD "static int backend_cpu_n_threads(void) {\n    int n = (int) std::thread::hardware_concurrency() / 2;")
set(YUE2_THREADS_NEW "inline int yue2_cpu_threads_override = 0;  // YuE2-Android patch\nstatic int backend_cpu_n_threads(void) {\n    if (yue2_cpu_threads_override > 0) return yue2_cpu_threads_override;\n    int n = (int) std::thread::hardware_concurrency() / 2;")
string(FIND "${YUE2_BACKEND_H}" "${YUE2_THREADS_OLD}" YUE2_THREADS_AT)
if(YUE2_THREADS_AT EQUAL -1)
    message(FATAL_ERROR "yue2.cpp backend.h changed: update the thread-count patch in this file")
endif()
string(REPLACE "${YUE2_THREADS_OLD}" "${YUE2_THREADS_NEW}" YUE2_BACKEND_H "${YUE2_BACKEND_H}")
file(WRITE "${YUE2_SRC}/backend.h" "${YUE2_BACKEND_H}")

add_library(yue2engine SHARED
    yue2_engine_jni.cpp
    "${YUE2_SRC}/request.cpp"
    "${YUE2_SRC}/model-store.cpp"
)
target_include_directories(yue2engine PRIVATE "${YUE2_SRC}" "${YUE2_DIR}" "${CMAKE_CURRENT_BINARY_DIR}")
target_include_directories(yue2engine SYSTEM PRIVATE "${YUE2_DIR}/ggml/include")
target_compile_options(yue2engine PRIVATE -O3 -Wno-unused-function -Wno-unused-parameter)
target_link_libraries(yue2engine PRIVATE ggml ggml-base ggml-cpu yue2_yyjson log android)
