#!/usr/bin/env bash
# Single source of truth for the pinned Android native toolchain.
# Sourced by tools/build.sh, tools/build-native.sh and the release workflow.
# Bump MLIB_NATIVE_STAMP_VERSION whenever the stamp format or build inputs change
# so existing native output is rebuilt instead of silently reused.

MLIB_NATIVE_STAMP_VERSION=1
MLIB_NDK_VERSION=28.2.13676358
MLIB_TD_COMMIT=d1085f9cebc5a62379991ae1652673954f229c1f
MLIB_OPENSSL_COMMIT=286ddeaac037533bbdce65b3c689e3f7ffebf0f6
