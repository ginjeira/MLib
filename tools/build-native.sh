#!/usr/bin/env bash
set -euo pipefail
ROOT=$(dirname "$(dirname "$(realpath "$0")")")
# shellcheck source=tools/native-versions.sh
source "$ROOT/tools/native-versions.sh"
: "${MLIB_STATE:?Set MLIB_STATE to a directory outside the source tree}"
MLIB_STATE=$(realpath -m "$MLIB_STATE")
export MLIB_STATE
case "$MLIB_STATE/" in "$ROOT/"*) printf 'MLIB_STATE must be outside source.\n' >&2; exit 2 ;; esac
: "${ANDROID_HOME:?Set ANDROID_HOME to your Android SDK}"
NDK="$ANDROID_HOME/ndk/$MLIB_NDK_VERSION"
JOBS=${MLIB_JOBS:-2}
TD_COMMIT=$MLIB_TD_COMMIT
OPENSSL_COMMIT=$MLIB_OPENSSL_COMMIT
mkdir -p "$MLIB_STATE/native" "$MLIB_STATE/jniLibs"
if [ ! -d "$MLIB_STATE/tdlib-src/.git" ]; then
  git init "$MLIB_STATE/tdlib-src"
  git -C "$MLIB_STATE/tdlib-src" remote add origin https://github.com/tdlib/td.git
  git -C "$MLIB_STATE/tdlib-src" fetch --depth 1 origin "$TD_COMMIT"
fi
if ! git -C "$MLIB_STATE/tdlib-src" cat-file -e "$TD_COMMIT^{commit}" 2>/dev/null; then
  git -C "$MLIB_STATE/tdlib-src" fetch --depth 1 origin "$TD_COMMIT"
fi
git -C "$MLIB_STATE/tdlib-src" checkout "$TD_COMMIT"
if [ ! -d "$MLIB_STATE/native/openssl/.git" ]; then
  git init "$MLIB_STATE/native/openssl"
  git -C "$MLIB_STATE/native/openssl" remote add origin https://github.com/openssl/openssl.git
  git -C "$MLIB_STATE/native/openssl" fetch --depth 1 origin "$OPENSSL_COMMIT"
fi
if ! git -C "$MLIB_STATE/native/openssl" cat-file -e "$OPENSSL_COMMIT^{commit}" 2>/dev/null; then
  git -C "$MLIB_STATE/native/openssl" fetch --depth 1 origin "$OPENSSL_COMMIT"
fi
git -C "$MLIB_STATE/native/openssl" checkout "$OPENSSL_COMMIT"
export ANDROID_NDK_ROOT="$NDK"
export PATH="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin:$PATH"
TD="$MLIB_STATE/tdlib-src/example/android"
GEN_STAMP="$MLIB_STATE/native/generate-td-commit"
if [ -d "$MLIB_STATE/native/generate" ] && [ "$(cat "$GEN_STAMP" 2>/dev/null)" != "$TD_COMMIT" ]; then
  rm -rf "$MLIB_STATE/native/generate"
fi
cmake -S "$TD" -B "$MLIB_STATE/native/generate" -GNinja -DTD_ANDROID_JSON_JAVA=ON -DTD_GENERATE_SOURCE_FILES=ON
cmake --build "$MLIB_STATE/native/generate" -j "$JOBS"
printf '%s\n' "$TD_COMMIT" > "$GEN_STAMP"
for ABI in ${MLIB_ABIS:-arm64-v8a x86_64}; do
  case "$ABI" in
    arm64-v8a) SSL_TARGET=android-arm64 ;;
    x86_64) SSL_TARGET=android-x86_64 ;;
    *) exit 2 ;;
  esac
  PREFIX="$MLIB_STATE/native/openssl-$ABI"
  OPENSSL_STAMP="$PREFIX/openssl-commit"
  if [ ! -f "$PREFIX/lib/libcrypto.a" ] || [ "$(cat "$OPENSSL_STAMP" 2>/dev/null)" != "$OPENSSL_COMMIT" ]; then
    # A changed OpenSSL commit invalidates every object in the old build tree.
    rm -rf "$MLIB_STATE/native/ssl-build-$ABI"
    mkdir -p "$MLIB_STATE/native/ssl-build-$ABI"
    (cd "$MLIB_STATE/native/ssl-build-$ABI"
      "$MLIB_STATE/native/openssl/Configure" "$SSL_TARGET" no-shared no-tests -D__ANDROID_API__=26 --prefix="$PREFIX" --libdir=lib
      make -j"$JOBS"
      make install_sw)
    mkdir -p "$PREFIX"
    printf '%s\n' "$OPENSSL_COMMIT" > "$OPENSSL_STAMP"
  fi
  TD_STAMP="$MLIB_STATE/native/td-commit-$ABI"
  if [ -d "$MLIB_STATE/native/td-$ABI" ] && [ "$(cat "$TD_STAMP" 2>/dev/null)" != "$TD_COMMIT" ]; then
    rm -rf "$MLIB_STATE/native/td-$ABI"
  fi
  cmake -S "$TD" -B "$MLIB_STATE/native/td-$ABI" -GNinja \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DOPENSSL_ROOT_DIR="$PREFIX" -DCMAKE_BUILD_TYPE=RelWithDebInfo \
    -DANDROID_ABI="$ABI" -DANDROID_STL=c++_static -DANDROID_PLATFORM=android-26 \
    -DCMAKE_SHARED_LINKER_FLAGS="-Wl,--thinlto-jobs=$JOBS -Wl,--threads=$JOBS" \
    -DTD_ANDROID_JSON_JAVA=ON
  cmake --build "$MLIB_STATE/native/td-$ABI" --target tdjni -j "$JOBS"
  mkdir -p "$MLIB_STATE/jniLibs/$ABI"
  cp "$MLIB_STATE/native/td-$ABI/libtdjsonjava.so" "$MLIB_STATE/jniLibs/$ABI/"
  printf '%s\n' "$TD_COMMIT" > "$TD_STAMP"
done
STAMP="$MLIB_STATE/native/build-stamp"
printf 'version=%s\ntd_commit=%s\nopenssl_commit=%s\nndk=%s\n' \
  "$MLIB_NATIVE_STAMP_VERSION" "$TD_COMMIT" "$OPENSSL_COMMIT" "$MLIB_NDK_VERSION" > "$STAMP"
printf 'TDLib %s built. Libraries: %s/jniLibs\n' "$TD_COMMIT" "$MLIB_STATE"
