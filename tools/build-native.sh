#!/bin/sh
# Builds the native parts into out/native. Runs inside the build-env container:
#   tools/build-native.sh android   phone library and NPU programs (arm64)
#   tools/build-native.sh emulator  the same library without NPU parts (x86_64)
#   tools/build-native.sh lab       command line program for Linux, to compare models and settings
#   tools/build-native.sh dryrun    the same with the NPU backend and a stand-in for the phone's driver
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd)
OUT=$ROOT/out/native
export CCACHE_DIR=${CCACHE_DIR:-$ROOT/.ccache}
LAUNCH="-DCMAKE_C_COMPILER_LAUNCHER=ccache -DCMAKE_CXX_COMPILER_LAUNCHER=ccache"

ndk() { # abi, build folder, further options
  abi=$1; dir=$2; shift 2
  cmake -S "$ROOT/native" -B "$dir" -G Ninja $LAUNCH -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-31 -DANDROID_STL=c++_static "$@"
}
strip() { "$ANDROID_NDK"/toolchains/llvm/prebuilt/*/bin/llvm-strip --strip-unneeded "$@"; }

case "$1" in
android)
  B=$ROOT/build/android
  ndk arm64-v8a "$B" -DHEXPOSURE_CLI=${CLI:-OFF} -DGGML_HEXAGON=ON -DGGML_OPENMP=OFF \
    -DGGML_CPU_ARM_ARCH=armv8.6-a+dotprod+fp16+i8mm+bf16 \
    -DHEXAGON_SDK_ROOT="$(dirname "$(ls -d /opt/hexagon/*/hexagon_sdk.json /opt/hexagon/hexagon_sdk.json 2>/dev/null | head -1)")" \
    -DPREBUILT_LIB_DIR=android_aarch64
  cmake --build "$B"
  mkdir -p "$OUT/arm64-v8a"
  cp "$B/bin/libhexposure.so" "$OUT/arm64-v8a/" 2>/dev/null || cp "$(find "$B" -name libhexposure.so | head -1)" "$OUT/arm64-v8a/"
  strip "$OUT/arm64-v8a/libhexposure.so"
  find "$B" -name 'libggml-htp-v*.so' -path '*ggml-hexagon/*' -maxdepth 8 -exec cp {} "$OUT/arm64-v8a/" \;
  DUMP=$(ls -d /opt/hexagon/*/tools/HEXAGON_Tools/*/Tools/bin/hexagon-llvm-objdump | head -1)
  for lib in "$OUT"/arm64-v8a/libggml-htp-v*.so; do "$DUMP" -d --no-show-raw-insn "$lib" > "$B/program.txt"; python3 "$ROOT/tools/check-formats.py" < "$B/program.txt"; done
  ls -l "$OUT/arm64-v8a" ;;
emulator)
  B=$ROOT/build/emulator
  ndk x86_64 "$B" -DHEXPOSURE_CLI=OFF -DGGML_OPENMP=OFF -DGGML_SSE42=ON -DGGML_AVX=ON -DGGML_AVX2=ON -DGGML_FMA=ON -DGGML_F16C=ON -DGGML_BMI2=ON
  cmake --build "$B"
  mkdir -p "$OUT/x86_64"
  cp "$(find "$B" -name libhexposure.so | head -1)" "$OUT/x86_64/"
  strip "$OUT/x86_64/libhexposure.so"; ls -l "$OUT/x86_64" ;;
lab)
  B=$ROOT/build/lab
  cmake -S "$ROOT/native/sdcpp" -B "$B" -G Ninja $LAUNCH -DCMAKE_BUILD_TYPE=Release -DSD_WEBM=OFF -DGGML_NATIVE=ON
  cmake --build "$B" --target sd-cli
  ls -l "$B/bin" ;;
dryrun)
  B=$ROOT/build/dryrun; SDK=$(dirname "$(ls /opt/hexagon/*/hexagon_sdk.json | head -1)")
  cmake -S "$ROOT/native/sdcpp" -B "$B" -G Ninja $LAUNCH -DCMAKE_BUILD_TYPE=Release -DSD_WEBM=OFF -DGGML_NATIVE=ON \
    -DGGML_HEXAGON=ON -DHEXAGON_SDK_ROOT="$SDK" -DPREBUILT_LIB_DIR=android_aarch64 -DCMAKE_C_COMPILER=clang -DCMAKE_CXX_COMPILER=clang++
  cmake --build "$B" --target sd-cli
  clang++ -std=c++17 -O2 -shared -fPIC -I"$SDK/incs" -I"$SDK/incs/stddef" -I"$ROOT/native/sdcpp/ggml/src/ggml-hexagon/htp" \
    -o "$B/bin/libcdsprpc.so" "$ROOT/tools/dryrun/cdsprpc.cpp"
  D=$B/ggml/src
  clang++ -std=c++17 -O1 -fopenmp -I"$ROOT/native/sdcpp/ggml/include" -o "$B/bin/pace" "$ROOT/native/tests/pace.cpp" -Wl,--start-group \
    "$D/libggml.a" "$D/libggml-base.a" "$D/libggml-cpu.a" "$D/ggml-hexagon/libggml-hexagon.a" -Wl,--end-group -ldl -lpthread
  LD_LIBRARY_PATH=$B/bin "$B/bin/pace"
  ls -l "$B/bin" ;;
*) sed -n 2,7p "$0"; exit 2 ;;
esac
