# Building MLib

[Documentation](README.md) · **English**

MLib is built as an independent application. It does not update or share private data with the third-party Spotygram application.

## Build state

Keep generated data outside the checkout. The only supported state variable is `MLIB_STATE`; it holds native sources, build outputs, caches, credentials and private signing material.

Default: `~/.local/state/mlib`. The Android build wrapper also honors `XDG_STATE_HOME`. Do not set this to Spotygram's state directory and do not use `SPOTYGRAM_STATE`.

Both Gradle modules use the same MLib state directory. Build scripts reject state inside the checkout.

## Android build machine

Use Linux, JDK 21, Android SDK platform 37, build-tools 36.0.0, NDK `28.2.13676358`, CMake, Ninja, gperf, Perl, a C++ compiler, Git and Make. The Gradle wrapper pins Gradle 9.3.1 with Android Gradle plugin 9.1.1 and Kotlin 2.4.20. MLib targets Android 36 and supports Android 8+.

Set the SDK and private state:

```sh
export ANDROID_HOME=/path/to/android-sdk
export MLIB_STATE="$HOME/.local/state/mlib"
```

Create `$MLIB_STATE/telegram.env` with your own application credentials from my.telegram.org:

```dotenv
TELEGRAM_API_ID=YOUR_NUMERIC_API_ID
TELEGRAM_API_HASH=YOUR_API_HASH
```

These identify the application, not a Telegram user account or bot. They are embedded in the APK and must not be treated as unrecoverable secrets after distribution. Never put a user session or bot token here.

## Development APK

Run from the repository root:

```sh
bash tools/build.sh debug
```

The first native build downloads official TDLib and OpenSSL at the commits pinned in `tools/native-versions.sh`, then builds ARM64 and x86-64 JNI libraries. Later builds reuse the output only while the TDlib commit, OpenSSL commit and NDK version match the recorded `$MLIB_STATE/native/build-stamp`; a pin change forces a rebuild. `tools/build-native.sh` also rebuilds OpenSSL when its pinned commit differs from the per-ABI stamp.

Debug APKs are written to `$MLIB_STATE/build/app/outputs/apk/debug/`. The installed application ID is `pt.ginjeira.mlib.dev`; the release ID is `pt.ginjeira.mlib`. Both are independent from Spotygram's `app.spotygram` ID.

## Android release signing

MLib must have its own release key. Never use or request Spotygram's private keystore.

Create a new keystore once and back it up securely:

```sh
keytool -genkeypair -keystore "$MLIB_STATE/mlib-release.jks" \
  -alias mlib -keyalg RSA -keysize 3072 -validity 10000
```

Create private `$MLIB_STATE/signing.properties`:

```properties
storePassword=YOUR_KEYSTORE_PASSWORD
keyAlias=mlib
keyPassword=YOUR_KEY_PASSWORD
```

Restrict both files to your user and keep them outside source control. Every future MLib Android release must use this same MLib key. Then:

```sh
bash tools/build.sh release
```

The ARM64 and x86-64 release APKs are written to `$MLIB_STATE/build/app/outputs/apk/release/`. The release workflow in `.github/workflows/android-release.yml` is **manual only**: it is dispatched with an existing `vMAJOR.MINOR.PATCH` tag and a `v*` tag push never publishes. The workflow validates `release_tag` before checkout, builds unsigned APKs in a read-only job, and then a separate publish job runs in the protected `release` environment. Configure that environment with required reviewers in repository settings. The publish job signs both APKs, verifies the pinned MLib signer certificate SHA-256 and SHA-256 checksums, generates an SPDX SBOM, attests build provenance, and creates the GitHub release exactly once. Published assets are immutable: the workflow never uses `--clobber` and refuses to reuse an existing release/tag; publish a new tag instead. If the build or publish job fails before a release is created, a guarded cleanup job deletes the tag so a failed attempt does not leave a public tag for an unpublished version. Once a release exists the tag is retained.

Scopes: `TELEGRAM_API_ID` and `TELEGRAM_API_HASH` are compile-time application credentials and are exposed only to the build step. `MLIB_ANDROID_KEYSTORE_BASE64`, `MLIB_ANDROID_KEYSTORE_PASSWORD`, `MLIB_ANDROID_KEY_ALIAS` and `MLIB_ANDROID_KEY_PASSWORD` are release secrets scoped to the protected publish environment. Store the keystore as base64 (`base64 -w0 mlib-release.jks` on Linux) and never commit the keystore or signing configuration.

Automatic version preparation is disabled by default. With the repository variable `MLIB_AUTO_RELEASE=true`, a successful baseline run may commit the next patch version on `main`; it never creates a tag, dispatches a release or publishes. A maintainer reviews the bump, creates the tag and dispatches the gated release workflow. New releases require owner agreement. Debug builds always use Android's debug signer; the production key is used only by the release publish job.

## Web (MLib Web PWA)

`web/` contains the MLib Web PWA as an independent React 19 + Vite + TypeScript project outside Gradle. It requires Node 24 and npm; no JDK or Android SDK is needed.

```sh
cd web
npm ci
npm run dev
```

The Vite development server proxies `/api` and `/healthz` to `http://127.0.0.1:8080`, so run the MLib server separately and use same-origin requests without CORS. The API base defaults to same-origin; set `VITE_API_BASE` only when the API is mounted under a different same-origin base. Preferences (PT-PT/EN language and light/dark/system theme) persist in browser local storage. The browser never stores Telegram credentials, session strings or stream tokens.

Typecheck, test and build:

```sh
cd web
npm run typecheck
npm test -- --run
npm run build
```

`npm run build` writes the production bundle to `web/dist/` and generates the web manifest and service worker with `vite-plugin-pwa` (`autoUpdate`). The service worker is shell-only: it precaches the app shell and never caches `/api/*`, `/healthz` or audio streams. The manifest and icons are original MLib assets; PWA installation uses `beforeinstallprompt` where available and shows iOS Share → Add to Home Screen guidance otherwise. The web app makes no native in-car integration claims. See `web/README.md` and `web/NOTICE` for scripts, structure and third-party notices.

The `mlib-baseline.yml` workflow includes a Node 24 npm CI job for `web/` that runs `npm ci`, `npm run typecheck`, `npm test -- --run` and `npm run build`.

## Supply chain, reproducibility and licenses

- Dependency locking is enabled for every configuration, and `app/gradle.lockfile`, `desktop/gradle.lockfile` and `server/gradle.lockfile` are committed. Regenerate all three with `./gradlew :app:dependencies :server:dependencies :desktop:dependencies --write-locks`. `gradle/verification-metadata.xml` is committed; regenerate it with `./gradlew --write-verification-metadata sha256 help`. Gradle 9.3.1 has no `--locked` flag and does not fail when a lockfile is missing, so the baseline regenerates all three with `--write-locks` and fails if the committed lockfiles are missing or changed, while `:server:test` and `:desktop:test` run with `--dependency-verification=strict`. Android build and packaging steps use lenient verification because the AAPT2/R8 tooling graph cannot be fully resolved without the Android SDK in the RC2 environment; set `MLIB_GRADLE_DEPENDENCY_VERIFICATION=strict` or remove the override once that graph has been generated and verified with the SDK.
- The release build sets `SOURCE_DATE_EPOCH` from the tagged commit and records the resolved Java, Gradle, CMake, Ninja, gperf, compiler, Python, NDK and TDLib/OpenSSL versions in `TOOLCHAIN.txt`, which is attached to the release. The native cache key includes a SHA-256 of those resolved toolchain versions (excluding the release tag), so a changed JDK, wrapper, NDK, CMake, Ninja, gperf, compiler or SDK tool cannot reuse stale TDLib/OpenSSL output.
- `tools/generate-sbom.py --platform android` produces a deterministic SPDX 2.3 SBOM for the signed APKs and checksum file and excludes desktop-only components (libmpv/FFmpeg, SQLite JDBC, JNA, java-keyring, jaudiotagger, Nucleus and Commons Compress). Use `--platform desktop` for the JVM artifacts. The publish job attaches the Android SBOM and creates a build-provenance attestation with a SHA-pinned action.
- The APK includes `OSS-LICENSES.txt`, `THIRD-PARTY.md`, the MLib MIT text, the Fluent Emoji MIT text and the native TDLib (Boost 1.0) and OpenSSL (Apache 2.0) license texts. `META-INF/{AL2.0,LGPL2.1}` is no longer excluded, so upstream notices remain in the APK. Missing native license files fail release packaging; compile-only validation may pass `-PmlibRequireNativeLicenses=false`. The OSS inventory is regenerated on every run; release packaging fails if `releaseRuntimeClasspath` cannot be resolved, while debug/dev builds fall back to a placeholder notice so they stay usable offline.

## Desktop development image

Build on the target operating system with JDK 21, Python 3.12+ and the OpenSSL 3 CLI (on macOS, `brew install openssl@3`). Windows and Linux use x86-64; macOS has x86-64 and ARM64 builds.

```sh
python3 tools/build-desktop.py --image-only
```

On Windows use `python` instead of `python3`. The MLib application image is written below `$MLIB_STATE/build/desktop/distributions/main/app/`. It uses MLib's own runtime data paths and keyring identity.

TDLib comes from `prebuilt-tdlib` 0.1008067.0. The LGPL libmpv 0.41.0 runtime comes from the pinned `jason-yau/mpv-prebuilt` release. Downloads, unpacking and native binaries stay under `MLIB_STATE`. `tools/desktop-dependencies.py` writes a SHA-256 sidecar next to every runtime library; the desktop app verifies the sidecar before loading and refuses group/other-writable POSIX paths, failing closed when a sidecar is missing or mismatched.

## Desktop release status

**Native desktop installer and signed release packaging are intentionally disabled.** The inherited package scripts, installed-root detection, signed bundle manifest and updater still contain Spotygram-specific assumptions. The old Spotygram update public key has been removed from the repository, so desktop update verification now fails closed. Before publishing a desktop release, migrate those identities as one change, generate a new MLib Ed25519 key pair, add the new trusted public key, and test portable and installed updates. The old Spotygram private key is unavailable and must not be used.

Do not run the old Spotygram release workflow or upload its artifacts as MLib. The desktop image-only build is for development and validation, not a production installer.
