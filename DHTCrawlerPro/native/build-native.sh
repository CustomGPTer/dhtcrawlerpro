#!/usr/bin/env bash
# Rebuilds app/src/main/jniLibs/arm64-v8a/libdhttranslate.so (offline translation engine).
# Needs: git, cmake 3.18+, ninja, the Android NDK 27.2.12479018 (set ANDROID_NDK), about 1 hour on 2 cores.
# Only needed if the translation engine itself changes; the app builds without running this.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"; WORK="${WORK:-$HERE/../.native-work}"
NDK="${ANDROID_NDK:?Set ANDROID_NDK to the NDK folder, e.g. ~/Android/Sdk/ndk/27.2.12479018}"
MOZ_COMMIT=69c16b73f5e907466799d79e14b8df2241479c41   # github.com/mozilla/translations (folder "inference")
mkdir -p "$WORK"; cd "$WORK"
if [ ! -d moz ]; then
  git clone --filter=blob:none --sparse https://github.com/mozilla/translations.git moz
  (cd moz && git checkout "$MOZ_COMMIT" && git sparse-checkout set inference)
  for p in inference/3rd_party/ssplit-cpp inference/marian-fork/src/3rd_party/sentencepiece inference/marian-fork/src/3rd_party/intgemm inference/marian-fork/src/3rd_party/ruy inference/marian-fork/src/3rd_party/simd_utils; do (cd moz && git submodule update --init --depth 1 "$p"); done
  (cd moz/inference/marian-fork/src/3rd_party/ruy && git submodule update --init --depth 1)
  mkdir -p moz/inference/3rd_party/ssplit-cpp/src/3rd-party
  (cd moz/inference/3rd_party/ssplit-cpp/src/3rd-party && curl -sL https://github.com/PhilipHazel/pcre2/releases/download/pcre2-10.39/pcre2-10.39.tar.gz | tar xz)
fi
cmake -S "$HERE" -B build -G Ninja -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-29 -DANDROID_STL=c++_static -DCMAKE_BUILD_TYPE=Release \
  -DBERGAMOT_DIR="$WORK/moz/inference" -DGIT_SUBMODULE=OFF -DBUILD_ARCH=armv8-a -DSSPLIT_USE_INTERNAL_PCRE2=ON -DCOMPILE_TESTS=OFF -DUSE_MKL=OFF -DUSE_FBGEMM=OFF -DCOMPILE_CUDA=OFF -DUSE_DOXYGEN=OFF -DUSE_STATIC_LIBS=ON \
  -DCMAKE_CXX_FLAGS="-DARM -DFMA -DSSE -fno-strict-aliasing -flax-vector-conversions -include cfenv -ffunction-sections -fdata-sections -Wno-everything" -DCMAKE_C_FLAGS="-ffunction-sections -fdata-sections"
ninja -C build dhttranslate
"$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded -o "$HERE/../app/src/main/jniLibs/arm64-v8a/libdhttranslate.so" build/libdhttranslate.so
echo "Done: app/src/main/jniLibs/arm64-v8a/libdhttranslate.so"
