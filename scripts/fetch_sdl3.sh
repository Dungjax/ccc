#!/usr/bin/env bash
# Fetches SDL3, builds libSDL3.so for arm64 with the Android NDK, and stages:
#   app/src/main/jniLibs/arm64-v8a/libSDL3.so   (loaded by SDLActivity)
#   app/src/main/java/org/libsdl/app/*.java      (SDL's Java glue)
#   app/src/main/assets/sdl-include/SDL3/*.h     (headers the IDE feeds to clang)
# Set SDL_TAG to pin a version (default: newest stable release-3.4.* tag).
set -euo pipefail
cd "$(dirname "$0")/.."

TAG="${SDL_TAG:-}"
if [ -z "$TAG" ]; then
  TAG=$(git ls-remote --tags --refs https://github.com/libsdl-org/SDL 'release-3.4.*' \
        | sed 's#.*refs/tags/##' | sort -V | tail -1)
fi
[ -n "$TAG" ] || { echo "Could not resolve an SDL3 release tag" >&2; exit 1; }
echo "SDL3 tag: $TAG"

NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
[ -f "$NDK/build/cmake/android.toolchain.cmake" ] || { echo "Android NDK not found (set ANDROID_NDK_HOME)" >&2; exit 1; }

rm -rf .sdl-src
git clone --depth 1 --branch "$TAG" https://github.com/libsdl-org/SDL .sdl-src

rm -rf app/src/main/java/org/libsdl app/src/main/assets/sdl-include
mkdir -p app/src/main/java/org/libsdl app/src/main/assets/sdl-include app/src/main/jniLibs/arm64-v8a
cp -r .sdl-src/android-project/app/src/main/java/org/libsdl/app app/src/main/java/org/libsdl/
cp -r .sdl-src/include/SDL3 app/src/main/assets/sdl-include/
echo "$TAG" > app/src/main/assets/sdl-include/VERSION

cmake -S .sdl-src -B .sdl-src/build-android \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Release \
  -DSDL_SHARED=ON -DSDL_STATIC=OFF -DSDL_TESTS=OFF -DSDL_EXAMPLES=OFF -DSDL_TEST_LIBRARY=OFF
cmake --build .sdl-src/build-android -j"$(nproc)"
cp .sdl-src/build-android/libSDL3.so app/src/main/jniLibs/arm64-v8a/
ls -la app/src/main/jniLibs/arm64-v8a/
