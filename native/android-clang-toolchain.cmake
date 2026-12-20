# Cross-compile toolchain: host clang/lld + NDK r27c sysroot (selectively
# fetched, see toolchain/fetch_ndk_sysroot.py) for arm64-v8a / API 31.
# Used when a full NDK install is unavailable. Static libc++ so the .so
# depends only on Android system libraries.
set(CMAKE_SYSTEM_NAME Linux)
set(CMAKE_SYSTEM_PROCESSOR aarch64)

get_filename_component(_proj "${CMAKE_CURRENT_LIST_DIR}/.." ABSOLUTE)
set(_sysroot "${_proj}/toolchain/ndk-extract/android-ndk-r27c/toolchains/llvm/prebuilt/linux-x86_64/sysroot")
set(_resource "${_proj}/toolchain/clang-resource")
if(NOT EXISTS "${_sysroot}/usr/include/jni.h")
  message(FATAL_ERROR "NDK sysroot missing. Run toolchain/fetch_ndk_sysroot.py first.")
endif()

find_program(_clang NAMES clang PATHS /usr/lib/llvm-23/bin /usr/local/bin REQUIRED)
find_program(_clangxx NAMES clang++ PATHS /usr/lib/llvm-23/bin /usr/bin REQUIRED)
find_program(_llvm_ar NAMES llvm-ar PATHS /usr/lib/llvm-23/bin /usr/local/bin REQUIRED)
find_program(_llvm_ranlib NAMES llvm-ranlib PATHS /usr/lib/llvm-23/bin /usr/bin)
find_program(_llvm_strip NAMES llvm-strip PATHS /usr/lib/llvm-23/bin /usr/bin)

set(_common "--target=aarch64-linux-android31 --sysroot=${_sysroot} --rtlib=compiler-rt -resource-dir=${_resource} -fPIC")
set(CMAKE_C_COMPILER "${_clang}")
set(CMAKE_CXX_COMPILER "${_clangxx}")
set(CMAKE_AR "${_llvm_ar}")
if(_llvm_ranlib)
  set(CMAKE_RANLIB "${_llvm_ranlib}")
endif()
if(_llvm_strip)
  set(CMAKE_STRIP "${_llvm_strip}")
endif()
set(CMAKE_C_FLAGS_INIT "${_common}")
set(CMAKE_CXX_FLAGS_INIT "${_common} -stdlib=libc++")
set(CMAKE_EXE_LINKER_FLAGS_INIT "${_common} -stdlib=libc++ -static-libstdc++ -fuse-ld=lld")
set(CMAKE_SHARED_LINKER_FLAGS_INIT "${_common} -stdlib=libc++ -static-libstdc++ -fuse-ld=lld")
set(CMAKE_MODULE_LINKER_FLAGS_INIT "${_common} -stdlib=libc++ -static-libstdc++ -fuse-ld=lld")

set(CMAKE_FIND_ROOT_PATH "${_sysroot}")
set(CMAKE_FIND_ROOT_PATH_MODE_PROGRAM NEVER)
set(CMAKE_FIND_ROOT_PATH_MODE_LIBRARY ONLY)
set(CMAKE_FIND_ROOT_PATH_MODE_INCLUDE ONLY)
set(CMAKE_FIND_ROOT_PATH_MODE_PACKAGE ONLY)
set(CMAKE_TRY_COMPILE_TARGET_TYPE STATIC_LIBRARY)

# bionic: pthread lives in libc; stop FindThreads emitting -lpthreads
set(CMAKE_HAVE_LIBC_PTHREAD 1 CACHE INTERNAL "")
set(CMAKE_THREAD_LIBS_INIT "")
