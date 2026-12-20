#!/usr/bin/env bash
# Build liblocalagent_llama.so (arm64-v8a, CPU) from vendored llama.cpp.
# Path A: full Android NDK r26+ (ANDROID_NDK_HOME or ~/android-sdk/ndk/<ver>).
# Path B: host clang/lld + selectively-fetched NDK r27c sysroot in toolchain/
#         (python3 toolchain/fetch_ndk_sysroot.py fetches ~10MB via HTTP Range
#          from the official NDK zip; no 664MB download needed).
# Output: app/src/main/jniLibs/arm64-v8a/liblocalagent_llama.so
# build.sh packages it if present; the APK works (rules-only) without it.
set -euo pipefail
cd "$(dirname "$0")"
export PATH="/usr/lib/llvm-23/bin:$PATH"

if [ ! -d native/llama.cpp ]; then
  echo "ERROR: native/llama.cpp missing (vendored llama.cpp, pinned commit in README)." >&2
  exit 1
fi

NDK="${ANDROID_NDK_HOME:-}"
if [ -z "$NDK" ]; then
  for d in "$HOME"/android-sdk/ndk/*/; do [ -d "$d" ] && NDK="${d%/}"; done
fi

if [ -n "$NDK" ] && [ -f "$NDK/build/cmake/android.toolchain.cmake" ]; then
  echo "Using full NDK: $NDK"
  cmake -S native -B native/build-arm64 \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a \
    -DANDROID_PLATFORM=android-31 \
    -DANDROID_STL=c++_static \
    -DCMAKE_BUILD_TYPE=Release
  STRIP="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
else
  SYSROOT="toolchain/ndk-extract/android-ndk-r27c/toolchains/llvm/prebuilt/linux-x86_64/sysroot"
  if [ ! -f "$SYSROOT/usr/include/jni.h" ]; then
    echo "No NDK and no fetched sysroot. Fetching sysroot (~10MB, range requests)..."
    python3 toolchain/fetch_ndk_sysroot.py
  fi
  # clang resource dir: host builtin headers + fetched aarch64 compiler-rt
  mkdir -p toolchain/clang-resource/lib/linux
  ln -sfn "$(clang -print-resource-dir)/include" toolchain/clang-resource/include
  ln -sfn "$PWD/toolchain/ndk-extract/android-ndk-r27c/toolchains/llvm/prebuilt/linux-x86_64/lib/clang/18/lib/linux/libclang_rt.builtins-aarch64-android.a" \
    toolchain/clang-resource/lib/linux/libclang_rt.builtins-aarch64-android.a
  echo "Using host clang + fetched NDK sysroot (static libc++)"
  cmake -S native -B native/build-arm64 \
    -DCMAKE_TOOLCHAIN_FILE="$PWD/native/android-clang-toolchain.cmake" \
    -DCMAKE_BUILD_TYPE=Release
  STRIP="$(command -v llvm-strip || echo strip)"
fi

cmake --build native/build-arm64 --target localagent_llama -j"$(nproc)"

mkdir -p app/src/main/jniLibs/arm64-v8a
cp native/build-arm64/liblocalagent_llama.so app/src/main/jniLibs/arm64-v8a/
"$STRIP" app/src/main/jniLibs/arm64-v8a/liblocalagent_llama.so
ls -lh app/src/main/jniLibs/arm64-v8a/liblocalagent_llama.so
file app/src/main/jniLibs/arm64-v8a/liblocalagent_llama.so
readelf -d app/src/main/jniLibs/arm64-v8a/liblocalagent_llama.so | grep NEEDED || true
echo "Native lib ready. Now run ./build.sh to package the APK."
