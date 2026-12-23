#!/usr/bin/env bash
# Builds the llama.cpp submodule (v1.2.0) with the Snapdragon toolchain (ggml-hexagon + OpenCL + CPU backends),
# compiles the Geto JNI against it and copies the .so set into app/src/main/jniLibs/arm64-v8a.
# Needs Docker (the image is linux/amd64) and the llama.cpp submodule in app/src/main/cpp.
#
#   tools/build-android-npu.sh [work dir, default /tmp/geto-npu]
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="${1:-/tmp/geto-npu}"
IMAGE="ghcr.io/snapdragon-toolchain/arm64-android:v0.8"
HERE="$ROOT/app/src/main/cpp"

rm -rf "$WORK"
mkdir -p "$WORK/out"
rsync -a --exclude .git "$HERE/llama.cpp/" "$WORK/llama.cpp/"

docker run --rm --platform linux/amd64 \
  -v "$WORK:/w" -v "$HERE/geto_jni.cpp:/jni/geto_jni.cpp:ro" "$IMAGE" bash -c '
set -e
cd /w/llama.cpp
cp docs/backend/snapdragon/CMakeUserPresets.json .
cmake --preset arm64-android-snapdragon-release -B /w/build \
  -DGGML_BACKEND_DL=ON \
  -DLLAMA_BUILD_TOOLS=OFF -DLLAMA_BUILD_APP=OFF -DLLAMA_BUILD_EXAMPLES=OFF \
  -DLLAMA_BUILD_SERVER=OFF -DLLAMA_BUILD_TESTS=OFF
cmake --build /w/build -j 10
cmake --install /w/build --prefix /w/pkg

NDK=$(ls -d /opt/android-ndk-* | head -1)
CXX=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android34-clang++
STRIP=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip
$CXX -O2 -std=c++17 -shared -fPIC -I/w/pkg/include -I/w/llama.cpp/common -I/w/llama.cpp/include \
  /jni/geto_jni.cpp /w/pkg/lib/libllama-common.so /w/pkg/lib/libllama.so \
  /w/pkg/lib/libggml.so /w/pkg/lib/libggml-base.so -llog -o /w/out/libgeto.so
cp /w/pkg/lib/lib*.so /w/out/
cp /w/pkg/bin/lib*.so /w/out/
cp "$(find $NDK/toolchains/llvm/prebuilt/linux-x86_64/sysroot -name libc++_shared.so | grep aarch64 | head -1)" /w/out/
$STRIP --strip-unneeded /w/out/*.so
'

mkdir -p "$ROOT/app/src/main/jniLibs/arm64-v8a"
rm -f "$ROOT/app/src/main/jniLibs/arm64-v8a/"*.so
cp "$WORK/out/"*.so "$ROOT/app/src/main/jniLibs/arm64-v8a/"
ls -la "$ROOT/app/src/main/jniLibs/arm64-v8a"
