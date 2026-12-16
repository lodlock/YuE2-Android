# Desktop (Linux/macOS) build of the engine's JNI library, CPU only, for tests without a phone.
# The yue2.cpp sources are prepared like the Android build does (prepare_src.py: backend.h string
# patches + third_party/patches/yue2-*.patch). ggml is the submodule's, unpatched (the only ggml
# patch is for the Hexagon NPU).
cmake_minimum_required(VERSION 3.22)
project(yue2_host_harness C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_BUILD_TYPE Release)
find_package(JNI REQUIRED)
find_package(Python3 REQUIRED COMPONENTS Interpreter)
get_filename_component(REPO "${CMAKE_CURRENT_SOURCE_DIR}/../.." ABSOLUTE)
set(YUE2_DIR "${REPO}/third_party/yue2.cpp")
set(SRCDIR "${CMAKE_CURRENT_BINARY_DIR}/yue2src")
execute_process(COMMAND "${Python3_EXECUTABLE}" "${CMAKE_CURRENT_SOURCE_DIR}/prepare_src.py" "${REPO}" "${SRCDIR}"
                RESULT_VARIABLE R)
if(NOT R EQUAL 0)
    message(FATAL_ERROR "prepare_src.py failed")
endif()
file(GLOB PATCHES "${REPO}/third_party/patches/yue2-*.patch")
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS ${PATCHES} "${YUE2_DIR}/src/backend.h"
             "${CMAKE_CURRENT_SOURCE_DIR}/prepare_src.py")
add_compile_definitions(GGML_MAX_NAME=128)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
add_subdirectory("${YUE2_DIR}/ggml" ggml)
add_library(yue2_yyjson STATIC "${YUE2_DIR}/vendor/yyjson/yyjson.c")
target_include_directories(yue2_yyjson PUBLIC "${YUE2_DIR}/vendor/yyjson")
file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/version.h" "#pragma once\n#define YUE2_VERSION \"host-test\"\n")
add_library(yue2engine SHARED "${REPO}/yue2-runtime/src/main/cpp/yue2_engine_jni.cpp" "${SRCDIR}/request.cpp"
            "${SRCDIR}/model-store.cpp")
target_include_directories(yue2engine PRIVATE stub "${SRCDIR}" "${REPO}/yue2-runtime/src/main/cpp" "${YUE2_DIR}"
                           "${CMAKE_CURRENT_BINARY_DIR}" ${JNI_INCLUDE_DIRS})
target_link_libraries(yue2engine PRIVATE ggml ggml-base ggml-cpu yue2_yyjson pthread)
target_compile_options(yue2engine PRIVATE -fpermissive -w)
# Redraws the last part of a saved song to see whether and where it ends: see ending_probe.cpp.
add_executable(ending_probe ending_probe.cpp "${SRCDIR}/request.cpp" "${SRCDIR}/model-store.cpp")
target_include_directories(ending_probe PRIVATE "${SRCDIR}" "${REPO}/yue2-runtime/src/main/cpp" "${YUE2_DIR}")
target_link_libraries(ending_probe PRIVATE ggml ggml-base ggml-cpu yue2_yyjson pthread)
target_compile_options(ending_probe PRIVATE -fpermissive -w)
