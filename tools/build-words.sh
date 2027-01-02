#!/bin/sh
# Builds the small prompt helper's library (native/words). Needs cmake and, for the phone, the Android NDK.
#   tools/build-words.sh android           out/arm64-v8a/libgravenwords.so
#   tools/build-words.sh test [FILE.gguf]  builds it for this computer and tries it, with a model if there is one
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd)
case "$1" in
android)
  NDK=${ANDROID_NDK:-$(ls -d "${ANDROID_HOME:-$HOME/Library/Android/sdk}"/ndk/* | sort -V | tail -1)}
  B=$ROOT/build/words-android
  cmake -S "$ROOT/native/words" -B "$B" -DCMAKE_BUILD_TYPE=Release -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-31 -DANDROID_STL=c++_static -DGGML_CPU_ARM_ARCH=armv8.6-a+dotprod+fp16+i8mm > "$B.log" 2>&1 || { tail -20 "$B.log"; exit 1; }
  cmake --build "$B" -j 8 --target gravenwords >> "$B.log" 2>&1 || { grep -A5 error: "$B.log" | head -40; exit 1; }
  mkdir -p "$ROOT/out/arm64-v8a"
  "$NDK"/toolchains/llvm/prebuilt/*/bin/llvm-strip --strip-unneeded -o "$ROOT/out/arm64-v8a/libgravenwords.so" "$B/libgravenwords.so"
  ls -l "$ROOT/out/arm64-v8a/libgravenwords.so" ;;
test)
  B=$ROOT/build/words-test
  cmake -S "$ROOT/native/words" -B "$B" -DCMAKE_BUILD_TYPE=Release -DGGML_NATIVE=ON > "$B.log" 2>&1 || { tail -20 "$B.log"; exit 1; }
  cmake --build "$B" -j 8 --target words-test >> "$B.log" 2>&1 || { grep -A5 error: "$B.log" | head -40; exit 1; }
  "$B/words-test" $2 $3 ;;
*) sed -n 2,5p "$0"; exit 2 ;;
esac
