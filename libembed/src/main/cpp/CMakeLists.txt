cmake_minimum_required(VERSION 3.22)
project(hortayembed C CXX)

# llama.cpp is built from the pinned third_party/llama.cpp submodule as part of this CMake
# project (no download, no prebuilt archive): F-Droid and CI build it from the same sources.
# Pin and build options are recorded in scripts/llama-version.txt.
get_filename_component(HORTAY_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../.." ABSOLUTE)
set(LLAMA_SRC "${HORTAY_ROOT}/third_party/llama.cpp")
if(NOT EXISTS "${LLAMA_SRC}/CMakeLists.txt")
  message(FATAL_ERROR
    "third_party/llama.cpp is empty. :libembed builds llama.cpp from that submodule; fetch it with\n"
    "  git submodule update --init --depth 1 third_party/llama.cpp\n"
    "(the pin is recorded in scripts/llama-version.txt).")
endif()
# The checkout must be the pinned commit: another llama.cpp would build, but not the
# libhortayembed.so the release and F-Droid compare. Skipped when the tree has no git metadata.
file(STRINGS "${HORTAY_ROOT}/scripts/llama-version.txt" HORTAY_LLAMA_PIN REGEX "^LLAMA_CPP_COMMIT=")
string(REPLACE "LLAMA_CPP_COMMIT=" "" HORTAY_LLAMA_PIN "${HORTAY_LLAMA_PIN}")
find_program(HORTAY_GIT_EXE NAMES git)
if(HORTAY_GIT_EXE AND HORTAY_LLAMA_PIN AND EXISTS "${LLAMA_SRC}/.git")
  execute_process(COMMAND "${HORTAY_GIT_EXE}" -C "${LLAMA_SRC}" rev-parse HEAD
    OUTPUT_VARIABLE HORTAY_LLAMA_HEAD OUTPUT_STRIP_TRAILING_WHITESPACE
    RESULT_VARIABLE HORTAY_LLAMA_GIT_RC ERROR_QUIET)
  if(HORTAY_LLAMA_GIT_RC EQUAL 0 AND NOT HORTAY_LLAMA_HEAD STREQUAL HORTAY_LLAMA_PIN)
    message(FATAL_ERROR
      "third_party/llama.cpp is at ${HORTAY_LLAMA_HEAD}, but scripts/llama-version.txt pins "
      "${HORTAY_LLAMA_PIN}. Run `git submodule update --init --depth 1 third_party/llama.cpp`, "
      "or move the pin and the submodule together.")
  endif()
endif()

# One static llama + ggml, CPU backend only, linked into libhortayembed.so.
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(GGML_STATIC OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
set(GGML_CPU ON CACHE BOOL "" FORCE)
set(GGML_METAL OFF CACHE BOOL "" FORCE)
set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
set(GGML_OPENCL OFF CACHE BOOL "" FORCE)
set(GGML_CUDA OFF CACHE BOOL "" FORCE)
set(GGML_BLAS OFF CACHE BOOL "" FORCE)
set(GGML_RPC OFF CACHE BOOL "" FORCE)
# NOT -march=native: the build host's CPU says nothing about the phone's. With no
# GGML_CPU_ARM_ARCH the NDK's arm64 default (ARMv8-A + NEON) applies, which every arm64
# Android device runs. Dotprod / i8mm kernels are compile-time in ggml, so enabling them here
# would SIGILL on ARMv8.0 cores (Cortex-A53 / A73) — the same trap libvpx hit (issue #2).
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS OFF CACHE BOOL "" FORCE)
# ggml's own thread pool instead of the NDK's libomp.so (one fewer shared library to ship).
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE ON CACHE BOOL "" FORCE)
set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
# ccache would make the outputs depend on whatever the build host has installed.
set(GGML_CCACHE OFF CACHE BOOL "" FORCE)
set(GGML_ALL_WARNINGS OFF CACHE BOOL "" FORCE)
set(LLAMA_ALL_WARNINGS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_UI OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_MTMD OFF CACHE BOOL "" FORCE)
set(LLAMA_USE_PREBUILT_UI OFF CACHE BOOL "" FORCE)
set(LLAMA_CONNECT OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(LLAMA_LLGUIDANCE OFF CACHE BOOL "" FORCE)

# Reproducible: llama.cpp and ggml ask git for the commit hash and a dirty flag and bake them
# into llama-version.h / ggml-version.h. The dirty flag would differ between a clean F-Droid
# checkout and a CI one, so both lookups are pointed at `true`: rev-parse prints nothing
# ("unknown"), diff-index exits 0 (clean). The pin itself lives in scripts/llama-version.txt.
find_program(HORTAY_TRUE_EXE NAMES true REQUIRED)
set(GIT_EXE "${HORTAY_TRUE_EXE}" CACHE FILEPATH "" FORCE)
set(GIT_EXECUTABLE "${HORTAY_TRUE_EXE}" CACHE FILEPATH "" FORCE)
set(LLAMA_BUILD_NUMBER 0)
set(LLAMA_BUILD_COMMIT "unknown")

# Debug info names the checkout, the CMake build directory and the NDK, which differ between
# our release runner and F-Droid's build server, and the linker hashes it into the build ID
# that survives stripping. Same mapping as :libwebm; the build directory comes last because
# clang applies the last matching map and it sits inside the checkout.
get_filename_component(HORTAY_ROOT_REAL "${HORTAY_ROOT}" REALPATH)
get_filename_component(NDK_REAL "${ANDROID_NDK}" REALPATH)
get_filename_component(BUILD_REAL "${CMAKE_BINARY_DIR}" REALPATH)
add_compile_options(
  "-ffile-prefix-map=${ANDROID_NDK}=/ndk"
  "-ffile-prefix-map=${NDK_REAL}=/ndk"
  "-ffile-prefix-map=${HORTAY_ROOT}=/hortay"
  "-ffile-prefix-map=${HORTAY_ROOT_REAL}=/hortay"
  "-ffile-prefix-map=${CMAKE_BINARY_DIR}=/hortay/build"
  "-ffile-prefix-map=${BUILD_REAL}=/hortay/build"
  # Optimised in every variant: AGP builds debug variants at -O0, where ggml's kernels run an
  # order of magnitude slower. Comes after the per-config flags, so it wins.
  "-O2"
  # Every symbol but the JNI entry points stays inside the .so.
  "-fvisibility=hidden"
  "$<$<COMPILE_LANGUAGE:CXX>:-fvisibility-inlines-hidden>")

# EXCLUDE_FROM_ALL: only what libhortayembed links (llama, ggml, ggml-base, ggml-cpu) builds.
add_subdirectory("${LLAMA_SRC}" "${CMAKE_BINARY_DIR}/llama.cpp" EXCLUDE_FROM_ALL)

add_library(hortayembed SHARED embed_jni.cpp embed_core.cpp)
target_compile_features(hortayembed PRIVATE cxx_std_17)
find_library(log-lib log)
target_link_libraries(hortayembed PRIVATE llama ggml ${log-lib})
# Android 15 / 16 KB page support (as :libwebm), drop unused sections, and keep the static
# C++ runtime and ggml's symbols out of the dynamic table.
target_link_options(hortayembed PRIVATE
  "-Wl,-z,max-page-size=16384"
  "-Wl,--gc-sections"
  "-Wl,--exclude-libs,ALL"
  "-Wl,--build-id=sha1")
