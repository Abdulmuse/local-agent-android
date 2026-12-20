# Native build: llama.cpp + libmtmd (CPU, arm64-v8a) + our JNI bridge.
# Vendored source lives in native/llama.cpp (pinned commit, see README).
# No network features: no tools/server/common/OpenSSL/curl/subprocess.
cmake_minimum_required(VERSION 3.22)
project(localagent_llama C CXX)

set(CMAKE_CXX_STANDARD 17)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_MTMD ON CACHE BOOL "" FORCE) # mtmd library standalone
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(LLAMA_SUBPROCESS OFF CACHE BOOL "" FORCE)
set(LLAMA_USE_PREBUILT_UI OFF CACHE BOOL "" FORCE)
set(MTMD_VIDEO OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)     # avoid libomp dependency
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)     # cross-compile: no host flags
set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod" CACHE STRING "" FORCE)

add_subdirectory(llama.cpp)

add_library(localagent_llama SHARED jni_bridge.cpp)
target_include_directories(localagent_llama PRIVATE
    llama.cpp/include
    llama.cpp/ggml/include
    llama.cpp/tools/mtmd)
target_link_libraries(localagent_llama PRIVATE llama mtmd log android)
target_compile_options(localagent_llama PRIVATE -O3 -fvisibility=hidden)
# Only the JNI entry points leave the .so; everything else stays local.
target_link_options(localagent_llama PRIVATE
    -Wl,--exclude-libs,ALL
    -Wl,-z,relro -Wl,-z,now)
