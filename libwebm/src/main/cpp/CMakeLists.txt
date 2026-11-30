cmake_minimum_required(VERSION 3.22)
project(hortaywebm C)

set(ABI ${ANDROID_ABI})
set(FF ${CMAKE_SOURCE_DIR}/../jniLibs/${ABI})

add_library(hortaywebm SHARED webm_alpha_decoder.c webm_decode.c)
target_include_directories(hortaywebm PRIVATE ${CMAKE_SOURCE_DIR}/include-${ABI})
# Only the JNIEXPORT entry point leaves the .so; the decoder core (webm_decode.c) stays internal.
target_compile_options(hortaywebm PRIVATE -fvisibility=hidden)

# Reproducible: the linker hashes the unstripped library, debug info included, into its build
# ID, which stays in the stripped .so in the APK. Debug info names the checkout, the CMake build
# directory and the NDK, which differ between our release runner and F-Droid's build server,
# so map each to a fixed name. Clang applies the last matching map, so the build directory,
# which sits inside the checkout, comes last. Each is mapped by its real path too: clang names
# the working directory and its own headers by resolved paths, CMake by the ones it was given.
get_filename_component(HORTAY_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../.." ABSOLUTE)
get_filename_component(HORTAY_ROOT_REAL "${HORTAY_ROOT}" REALPATH)
get_filename_component(NDK_REAL "${ANDROID_NDK}" REALPATH)
get_filename_component(BUILD_REAL "${CMAKE_BINARY_DIR}" REALPATH)
target_compile_options(hortaywebm PRIVATE
  "-ffile-prefix-map=${ANDROID_NDK}=/ndk"
  "-ffile-prefix-map=${NDK_REAL}=/ndk"
  "-ffile-prefix-map=${HORTAY_ROOT}=/hortay"
  "-ffile-prefix-map=${HORTAY_ROOT_REAL}=/hortay"
  "-ffile-prefix-map=${CMAKE_BINARY_DIR}=/hortay/build"
  "-ffile-prefix-map=${BUILD_REAL}=/hortay/build")

# Static archives. Declare each as an IMPORTED target; link order matters for static libs
# (dependents before dependencies): avformat -> avcodec -> {swscale,swresample} -> avutil, and
# libvpx after avcodec (avcodec's libvpx_vp9 decoder references it).
foreach(lib avformat avcodec swscale swresample avutil vpx)
  add_library(${lib} STATIC IMPORTED)
  set_target_properties(${lib} PROPERTIES IMPORTED_LOCATION ${FF}/lib${lib}.a)
endforeach()

find_library(log-lib log)
# --start-group/--end-group makes static symbol resolution order-insensitive across the ffmpeg
# <-> libvpx cycle, so we don't have to hand-tune the link order.
target_link_libraries(hortaywebm
  -Wl,--start-group avformat avcodec swscale swresample avutil vpx -Wl,--end-group
  ${log-lib} z)

# Android 15 / 16 KB page support: align the .so's LOAD segments to 16 KB so the loader
# accepts it on 16 KB-page devices (otherwise System.loadLibrary fails there).
target_link_options(hortaywebm PRIVATE "-Wl,-z,max-page-size=16384")
