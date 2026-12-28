cmake_minimum_required(VERSION 3.22)
project(qingyu_bridge C)

# libclash.so is produced by `go build -buildmode=c-shared` (see
# .github/workflows/build-libclash.yml) and staged next to this file under
# prebuilt/<abi>/ before CMake runs. The link is a hard dependency on
# purpose: a missing core must fail the build, never silently ship an APK
# without a kernel.
if(NOT DEFINED QINGYU_ABI)
    set(QINGYU_ABI ${ANDROID_ABI})
endif()
set(QINGYU_LIBCLASH ${CMAKE_CURRENT_SOURCE_DIR}/prebuilt/${QINGYU_ABI}/libclash.so)
if(NOT EXISTS ${QINGYU_LIBCLASH})
    message(FATAL_ERROR "libclash.so not found at ${QINGYU_LIBCLASH}; build the Go core first")
endif()

add_library(clash SHARED IMPORTED)
set_target_properties(clash PROPERTIES IMPORTED_LOCATION ${QINGYU_LIBCLASH})

add_library(bridge SHARED jni_bridge.c)
target_compile_options(bridge PRIVATE -Wall -Wextra -fPIC)
# 16 KB page alignment: NDK r28+ defaults to it, keep the flags explicit so
# older NDKs still produce compliant PT_LOAD segments.
target_link_options(bridge PRIVATE
    "-Wl,-z,max-page-size=16384"
    "-Wl,-z,common-page-size=16384")
target_link_libraries(bridge log clash)
