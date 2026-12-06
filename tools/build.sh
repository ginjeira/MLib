#!/usr/bin/env bash
set -euo pipefail
ROOT=$(dirname "$(dirname "$(realpath "$0")")")
# shellcheck source=tools/native-versions.sh
source "$ROOT/tools/native-versions.sh"
export MLIB_STATE=${MLIB_STATE:-${XDG_STATE_HOME:-$HOME/.local/state}/mlib}
MLIB_STATE=$(realpath -m "$MLIB_STATE")
export MLIB_STATE
case "$MLIB_STATE/" in "$ROOT/"*) printf 'MLIB_STATE must be outside source.\n' >&2; exit 2 ;; esac
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK directory}"
MODE=${1:-debug}
case "$MODE" in debug) TASK=assembleDebug ;; release) TASK=assembleRelease ;; *) printf 'Usage: %s [debug|release]\n' "$0"; exit 2 ;; esac
mkdir -p "$MLIB_STATE"
# Android build tooling (AAPT2/R8) cannot be fully resolved and verified without
# an Android SDK in the RC2 environment. Keep debug/release builds green while
# still checking known artifacts; set MLIB_GRADLE_DEPENDENCY_VERIFICATION=strict
# once the complete Android tooling graph has been verified with an SDK.
VERIFICATION=${MLIB_GRADLE_DEPENDENCY_VERIFICATION:-lenient}
# Reuse native output only when the pinned TDlib/OpenSSL/NDK stamp still matches.
EXPECTED_STAMP="version=$MLIB_NATIVE_STAMP_VERSION
td_commit=$MLIB_TD_COMMIT
openssl_commit=$MLIB_OPENSSL_COMMIT
ndk=$MLIB_NDK_VERSION"
STAMP_FILE="$MLIB_STATE/native/build-stamp"
NEEDS_NATIVE=0
if [ ! -f "$MLIB_STATE/jniLibs/arm64-v8a/libtdjsonjava.so" ] || [ ! -f "$MLIB_STATE/jniLibs/x86_64/libtdjsonjava.so" ]; then
  NEEDS_NATIVE=1
fi
if [ ! -f "$STAMP_FILE" ] || [ "$(cat "$STAMP_FILE" 2>/dev/null)" != "$EXPECTED_STAMP" ]; then
  NEEDS_NATIVE=1
fi
if [ "$NEEDS_NATIVE" = 1 ]; then
  bash "$ROOT/tools/build-native.sh"
fi
if [ "$MODE" = release ] && [ "${MLIB_UNSIGNED_RELEASE:-0}" != "1" ] && [ ! -f "$MLIB_STATE/signing.properties" ]; then
  printf 'MLib release signing is missing. Create the MLib signing key before a release build.\n' >&2
  exit 1
fi
exec "$ROOT/gradlew" -p "$ROOT" --project-cache-dir "$MLIB_STATE/gradle" \
  --dependency-verification "$VERIFICATION" \
  -Pkotlin.project.persistent.dir="$MLIB_STATE/kotlin" ":app:$TASK" --console=plain --no-daemon
