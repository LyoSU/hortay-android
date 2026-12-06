cmake_minimum_required(VERSION 3.22)
project(hortayasr C)

set(ABI ${ANDROID_ABI})

add_library(hortayasr SHARED asr_jni.c)
target_include_directories(hortayasr PRIVATE ${CMAKE_SOURCE_DIR}/include)
target_compile_options(hortayasr PRIVATE -fvisibility=hidden)

# Reproducible: map the checkout, the NDK and the build directory to fixed names (same scheme as
# :libwebm — see its CMakeLists for why each path is mapped twice).
get_filename_component(HORTAY_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../.." ABSOLUTE)
get_filename_component(HORTAY_ROOT_REAL "${HORTAY_ROOT}" REALPATH)
get_filename_component(NDK_REAL "${ANDROID_NDK}" REALPATH)
get_filename_component(BUILD_REAL "${CMAKE_BINARY_DIR}" REALPATH)
target_compile_options(hortayasr PRIVATE
  "-ffile-prefix-map=${ANDROID_NDK}=/ndk"
  "-ffile-prefix-map=${NDK_REAL}=/ndk"
  "-ffile-prefix-map=${HORTAY_ROOT}=/hortay"
  "-ffile-prefix-map=${HORTAY_ROOT_REAL}=/hortay"
  "-ffile-prefix-map=${CMAKE_BINARY_DIR}=/hortay/build"
  "-ffile-prefix-map=${BUILD_REAL}=/hortay/build")

# The Rust static archive from scripts/build-tinyasr.sh (gitignored).
add_library(tinyasr STATIC IMPORTED)
set_target_properties(tinyasr PROPERTIES IMPORTED_LOCATION ${CMAKE_SOURCE_DIR}/lib-${ABI}/libtinyasr.a)

find_library(log-lib log)
# Rust's std on Android needs libc, libm, libdl and liblog. --exclude-libs keeps the archive's
# symbols (the whole Rust std included) out of the .so's dynamic table: only the JNIEXPORT
# entry points below are exported.
target_link_libraries(hortayasr tinyasr ${log-lib} m dl)
target_link_options(hortayasr PRIVATE
  "-Wl,--exclude-libs,ALL"
  "-Wl,--gc-sections"
  # Android 15 / 16 KB page support (see :libwebm).
  "-Wl,-z,max-page-size=16384")
