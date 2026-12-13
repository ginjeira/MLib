# MLib implementation baseline audit

> **HISTÓRICO / HISTORICAL (12-11-2026).** This document records the repository state observed during this audit and is kept as evidence. It does not describe the current HEAD. Where it says schema 8, `mlib-sync/3`, `app.spotygram` or Spotygram update endpoints, that is historical.
>
> **Release-state note (13-12-2026):** the snapshot below is retained as historical evidence. The latest public release is **v0.1.82** (published 13-12-2026); **v0.1.83** is in preparation and is not published. See [`DEVICE-VALIDATION.md`](DEVICE-VALIDATION.md) for the current checklist.
>
> **Snapshot (0.1.67, 11-12-2026):** SQLite schema 16 (adds the loudness analysis cache: `loudness_tracks`, `loudness_links`, `loudness_albums`; on top of the schema-15 year/genre provenance and metadata job history); CloudSync wire format 6 with caption `mlib-sync/6`, envelope magic `MLIB4`, and internal historical AAD literal `mlib-sync/4`; sync limits 32 MiB compressed / 128 MiB expanded; channel prefix `mlib-`; identity `pt.ginjeira.mlib` (debug `.dev`), state directory `MLIB_STATE`, version 0.1.67; desktop packaging disabled and desktop update verification fail-closed. Track-level measured loudness (EBU R128/BS.1770 LUFS plus true peak) is implemented for Android local/offline files; normalization v2 (0.1.65, published) adds album gain and a safety limiter, while desktop measured gain and device/Android Auto validation remain pending. Publication is manual and environment-gated: a `v*` tag push does not publish; the release workflow is dispatched with an existing tag, builds and verifies unsigned APKs in a read-only job, and signs/publishes only in the protected `release` environment. A failed attempt before publication deletes the tag. The Android Auto legacy-bind regression is fixed: Media3's synthetic LEGACY_CONTROLLER_VERSION controller is accepted in onGetSession and authorization stays in onConnect with the real package/UID; physical Android Auto/DHU validation remains pending. The crossfade scheduling latch is fixed: `PlaybackQueue.scheduleCrossfade` uses `crossfadeStartDelayMs` to start a shortened fade inside the fade window, claims `crossfadeStartKey` only after validation, clears it on every abort for retry, retries a `NotReady` next-track gain with no lookup in flight, recovers stale composite fades, preloads after handoff, self-repairs the logical advance, logs `schedule skip reason=...`, and retries the composite build once; device/Android Auto/DHU audio validation remains pending. Lote 1+2 (0.1.63) is implemented and published as 0.1.63 (10-12-2026): coherent duplicate handling with a refreshed destination and shared strong/possible model, tombstone-protected merges, a bulk Review duplicates merge with an optional JSON snapshot, the On-device filter and inline minimum-duration help, and a Custom eight-band equalizer with preamp on Android and mpv; device/Android Auto validation remains pending. Lote 3 (0.1.64) is implemented; published as 0.1.64 (11-12-2026): per-surface DEVICE/Android Auto equalizer profiles selected automatically from a connected car-host controller, with local persistence and device inheritance, plus streaming loudness normalization resolved by Telegram fileKey, a non-positive fallback that keeps playback defined and lets crossfade proceed, on-demand analysis of the complete cached file in MEASURED mode with re-resolution on download completion, and a deferred gain refresh after crossfade handoff/cancel; device/Android Auto validation remains pending. Normalization v2 (0.1.65) is implemented; published as 0.1.65 (11-12-2026): automatic, default-on loudness normalization with ReplayGain/R128 tags read from MP3/FLAC/Ogg/Opus/MP4-M4A, on-demand measurement of complete local/TDLib-cached files, fileKey stream resolution before a local path, album versus track gain selection, a 250 ms gain ramp, a `DynamicsProcessing` safety limiter and Android 15 CTA-2075 applied automatically by Media3 for AAC/xHE-AAC; physical device/Android Auto validation remains pending. Radio (Lote 5a, 0.1.66) is implemented; published as 0.1.66 (11-12-2026): a Radio Browser area with search/popular stations, local-JSON favourites and recents, live HTTP/HTTPS and HLS playback through the existing MediaSession, HTTPS-only stations and retryable errors, plus Android Auto Radio (Favourites/Recents) under a simpler Home/Library/Radio root; the Android Auto auto-resume setting now restarts the last radio station or resumes the last music queue, and radio is live/not seekable and excluded from crossfade and measured normalization; physical device/Android Auto/DHU validation remains pending. Radio redesign, Android Auto For You (`isSuggested` plus a fallback “Para si” folder) and global radio reliability (stream probing/health caches, re-resolution, locale-derived country/language defaults, custom stations, M3U/PLS import, TuneIn as a second source with a kill switch) are prepared for 0.1.67; published as 0.1.67 (11-12-2026); physical device/Android Auto/DHU validation remains pending.

> **Current authoritative decision (12 Nov 2026):** MLib is an independent application that coexists with third-party Spotygram. The earlier in-place successor strategy described in the historical audit below is superseded. Follow [INDEPENDENT-IDENTITY.md](INDEPENDENT-IDENTITY.md) for current package, storage, signing, CloudSync and release decisions. No Spotygram private keys or private data are reused.

**Audit date:** 2026-11-12  
**Scope:** static inspection of the `main` branch of `ginjeira/MLib`. No build, device test, authenticated Telegram session or release installation was performed.

## Executive finding

The repository is already a substantial Spotygram fork, not an empty application shell. It contains a shared Kotlin/Compose application compiled by Android and desktop targets, a TDLib integration, a SQLite-backed music catalogue, Telegram library synchronisation, Media3 playback on Android, libmpv playback on desktop, downloads/imports, playlists, profile music, sharing and a signed update mechanism.

The MLib upgrade should therefore be an **in-place product evolution of this codebase**. Replacing core modules, resetting the database or changing installation identity as an early branding step would introduce unnecessary risk.

## Verified build and identity baseline

| Area | Current observed value | Upgrade constraint |
| --- | --- | --- |
| Gradle root project | `spotygram` | Internal name can be changed later, independently of user data. |
| Modules | `:app` and `:desktop`; shared Kotlin source is compiled into both | Keep the shared application and platform boundaries. |
| Android namespace | `app.spotygram` | Preserve while the upgrade is intended to update an existing installation. |
| Android application ID | `app.spotygram`; debug suffix `.dev` | Do not change without an explicit migration/install strategy. |
| Android signing | Release alias `spotygram`, external `release.jks` and `signing.properties` | Reuse the existing private signing key; never generate a replacement for an update build. |
| Android version | `versionCode = 50`; version name inherited from root version `0.28.0` | Keep versionCode monotonic for upgrades. |
| Desktop identity | `app.spotygram` bundle/keyring identity; Spotygram installer/package naming | Preserve OS upgrade identities and credential lookup until migration is designed. |
| Build state | `MLIB_STATE`, default `~/.local/state/mlib` | Preserve/locate existing native and signing state; do not silently move it. |
| Android user data | Private app storage | Same application ID is required to update in place and retain it. |
| Desktop user data | Spotygram per-user profile paths | Keep paths stable during the first product rename. |
| Database | SQLite schema 8, incremental migrations on both adapters | Never reset the catalogue; migrations must be additive and recoverable. |
| Update source | GitHub latest release for `Krablante/spotygram` | Must be moved to the MLib release channel before publishing MLib updates; do not leave a branded MLib build installing upstream Spotygram packages. |

## Existing functionality to preserve

The architecture guide and inspected application entry point establish these existing responsibilities:

- `SpotygramApp` coordinates application lifecycle, Telegram, library, sync, profiles, sharing, downloads, cache and update services.
- `Telegram` owns a single TDLib client, authorization and request correlation.
- `Library` owns SQLite and immutable catalogue snapshots.
- `CloudSync` stores portable library state in a private, muted Telegram channel in the user's archive. It is account-bound and has durable pending edits.
- `PlaybackQueue` owns ordering, repeat, speed and listening positions.
- Android uses Media3 and native Android services; desktop uses libmpv and desktop media controls.
- Imports create app-owned copies. The code documents staged cleanup and transaction rules.
- Duplicate hiding is a reversible view, not destructive deletion.
- Android update installation verifies asset size, SHA-256, package, version and signer before handing the APK to Android.
- Desktop update installation verifies package digest and an Ed25519 release signature before invoking the OS installer or replacing a portable application.

These are preservation requirements, not features to rewrite merely to change the product name.

## High-risk coupling discovered

1. Product name, application identity and storage identity are currently coupled in several places, but they are not interchangeable.
2. Android `applicationId`, namespace, FileProvider authority, keyring identities, desktop bundle ID, installer IDs, data paths and release signer affect upgrades and access to existing data.
3. The update checker is hard-coded to `Krablante/spotygram`; Android and desktop asset names are also Spotygram-specific. A release-channel migration must be delivered as a coherent change, not a string replacement.
4. The release-signing material is intentionally outside the repository. The repository audit cannot prove that the existing private keys are available to the build operator.
5. Existing launcher artwork includes Takopi artwork with a separate notice. It must not be assumed to be freely reusable under the repository MIT licence. New MLib artwork or an explicitly licensed replacement is required before removing that notice or distributing changed artwork.
6. The current MCat integration is not present in the inspected Spotygram application. It must be introduced behind a dedicated adapter and must not bypass the existing TDLib session or library ownership boundaries.

## Initial upgrade policy

- Treat MLib as the successor product to this Spotygram fork, not as a parallel app.
- Preserve Android package ID, release signing identity, desktop bundle/installer identities, user-data paths, database and Telegram sync format during the first upgrade stages.
- Keep internal Kotlin packages and storage identifiers stable initially; user-visible branding can be migrated separately.
- Do not change release endpoints or asset names until the MLib release workflow and signing continuity have been verified. The MLib build must never offer an upstream Spotygram binary as its own update.
- Do not modify the MCat production service as part of this work.
- No database reset, automatic deletion, destructive deduplication or forced reauthentication.
- Make changes on an isolated upgrade branch and keep the documentation-foundation PR separate until its review/merge is decided.

## Next implementation gates

1. Complete the source-level inventory of Android/desktop platform adapters, storage paths, SQLite migrations, TDLib session handling, release workflows, signing and all user-visible brand references.
2. Establish a baseline build and test/verification record where a suitable build environment is available.
3. Implement a first MLib identity slice: visible product name and resources, while preserving package/signing/data identities.
4. Migrate the update channel and release asset naming only together with a tested MLib release pipeline and verified key continuity.
5. Add MCat integration as a separate adapter and onboarding flow, reusing Spotygram's existing Telegram authorization and chat discovery.
6. Revalidate upgrades over an existing Spotygram installation and confirm the existing catalogue, session, playlists, sync channel and downloads remain intact.

## Evidence inspected

- `README.md`
- `settings.gradle.kts`
- `build.gradle.kts`
- `app/build.gradle.kts`
- `desktop/build.gradle.kts`
- `app/src/main/AndroidManifest.xml`
- `app/src/main/java/app/spotygram/AndroidApplication.kt`
- `app/src/main/java/app/spotygram/MainActivity.kt`
- `shared/src/main/kotlin/app/spotygram/SpotygramApp.kt`
- `shared/src/main/kotlin/app/spotygram/AppUpdates.kt`
- `shared/src/main/res/values/strings.xml`
- `tools/build.sh`
- `tools/build-desktop.py`
- `tools/package-desktop.py`
- `docs/architecture.md`
- `docs/build.md`
- `docs/usage.md`

The evidence above is static source/document inspection only. It is not a claim that a build, update, migration or runtime behaviour has been validated.


## Upgrade work started on `upgrade/mlib-phase-0`

The first implementation slice introduces the MLib name in the Android launcher label, shared user-facing wording and desktop runtime/window/tray labels.

The following identities were deliberately left unchanged in this slice: Android namespace/application ID and debug suffix, signing alias and external keystore paths, database/keyring identifiers, desktop bundle/installer identities, per-user data directories, SQLite schema and TDLib session storage. The existing Takopi artwork and its separate notice were also left untouched pending a properly licensed MLib identity asset.

**Not yet migrated:** release endpoint, release asset names, desktop installer branding, root Gradle project name, internal Kotlin package names, build-state directory and all remaining repository/docs branding. In particular, updater-related strings still mention Spotygram because the update channel itself has not yet been migrated; this is an intentional temporary gate, not the final product state.

**Validation:** GitHub branch comparison confirms only the audit document and the three intended branding files differ from `main`. No Gradle build, APK build, desktop package build, device test or existing-install update test has been run. The branch is therefore a draft implementation, not a validated release.

## Deeper source inventory

### Gradle and platform composition
- Root Gradle project name is spotygram; version is 0.28.0.
- Two Gradle modules exist: :app (Android) and :desktop (Compose Desktop). Shared Kotlin source is compiled into both; there is no independent :shared Gradle module.
- Android compiles shared source at JVM 17, min SDK 26, target SDK 36, compile SDK 37, with arm64-v8a and x86_64 APK outputs.
- Desktop compiles shared source at JVM 21 and packages native dependencies per OS/architecture.
- Android debug uses app.spotygram.dev; release uses app.spotygram. Telegram API credentials are build-time application credentials, not the user's Telegram account session.
- Build state defaults to ~/.local/state/mlib via MLIB_STATE. Caches, generated output, native TDLib libraries, credentials and signing material live outside the checkout.

### Database and account state
- Both platforms use the same logical library.db SQLite schema, currently version 8, through platform-specific adapters.
- Tables include tracks, sources, playlists, playlist_tracks, downloads, temporary_audio, playback_progress, profiles, sync_meta and sync_values.
- Migrations are incremental and version-gated in Library.onUpgrade.
- Android database encryption uses Android Keystore plus an encrypted preference value; desktop uses the OS credential store keyed to the canonical data directory.
- TDLib data is below the platform private files directory at telegram/db and telegram/files. The database key is retrieved before those directories are created, distinguishing a new profile from an existing profile with a missing key.
- On open, stale TDLib numeric file bindings are cleared because they belong to a client lifetime. This does not delete catalogue records or media copies.

### Telegram and library ownership
- Telegram owns one TDLib client per application instance, authorization, connection state, chat/file caches, request correlation, message updates and confirmed message sends.
- MLib must reuse this session and must not create a second login/session for MCat.
- SpotygramApp coordinates library, Telegram, sync, profiles, downloads, cache, sharing and updates.
- Library owns catalogue persistence and immutable snapshots. Selected chats are sources; profile music has separate profile-owned identities.
- Existing chat discovery supports loading main/archive lists, local and server search, resolving public chats by username and adding chats as sources.
- Existing sharing code inspects group/channel type, membership, posting rights, audio/document permissions, send-as identities, forum topics and protected-content restrictions. This is groundwork for onboarding checks, not an MCat setup wizard.
- No existing code path was identified that creates a Telegram group, joins a bot to a group, or configures an MCat backend destination. Do not assume these operations exist.

### Telegram library sync is not the MCat music destination
- CloudSync uses the authenticated TDLib client and discovers/maintains private, muted storage channels in the user's Telegram archive.
- Current sync identifiers are spotygram-sync/3 and spotygram-storage/1; channels are discovered using protocol markers and titles beginning spotygram-.
- LibrarySync format is 3. It validates portable records for tracks, favorites, sources, profiles, playlists and selected settings. Playback queue and progress are local-only.
- These identifiers, channel titles, protocol markers and persisted format are compatibility data. Renaming them or changing discovery without dual-read/dual-write migration risks making libraries appear empty or creating duplicate storage channels.
- The MCat destination group is a separate operational resource and needs its own configuration and identity.

### Playback, imports, downloads and duplicates
- Android playback uses Media3 through PlaybackService and PlayerConnection; the shared queue handles selection, ordering, repeat, speed and progress.
- Desktop playback uses libmpv through a native adapter, with desktop media controls and single-instance/window lifecycle.
- Downloads are persisted in the library queue and executed by a platform-owned service/lifecycle. Temporary playback cache is separate from explicitly saved or imported copies.
- Local imports are copied into app-owned storage; catalogue records file keys, remote IDs, size and path.
- Duplicate hiding is recording-level grouping and non-destructive. Telegram message/file identity and recording identity must remain distinct when adding MCat acquisition.
- Explicit sharing/forwarding to Telegram recipients confirms send results, but this is not the same as importing an MCat job result.

### CI, release and update observations
- The only workflow in .github/workflows is a manually dispatched desktop release-assets workflow. No Android build/test workflow was found in the current tree.
- Desktop workflow requires Telegram API credentials and the desktop Ed25519 release private key as repository secrets.
- Android release signing uses an external JKS and properties file in build state; neither is available for inspection from repository source.
- Android update checking is hard-coded to Krablante/spotygram and uses Spotygram release tags and ABI-specific APK asset names. Desktop updates also use Spotygram assets and a trusted Ed25519 public key.
- Desktop package metadata, installer scripts, artifact names and notices remain Spotygram-specific.
- docs/verification.md contains historical evidence for Spotygram 0.28.0, including Android 16 update retention from 0.17.0 to 0.28.0, certificate continuity, desktop package verification and UI checks. This is not validation of the current MLib branch.

### Brand migration inventory
Brand references fall into distinct classes: user-visible name/descriptions; OS-visible labels/notifications/installer metadata; resource names/artwork; internal package/application/keyring/database identifiers; cloud-sync protocol markers; update endpoints/assets/trusted keys; build-state environment variables and filesystem paths.
Only user-visible wording and selected runtime labels have changed in the initial MLib slice. Compatibility/security-sensitive identifiers must not be globally replaced. Packaging changes require a coordinated release migration. Artwork requires a rights review. Build-state paths need compatibility fallbacks.

### Conclusions and validation gates
- The architecture supports in-place MLib evolution; a rewrite or parallel Android package is not required for the successor strategy.
- Static inspection confirms persistence/platform boundaries, but cannot prove that actual signing keys are available or that an upgrade APK works.
- Android debug/release and desktop image builds still need to run in an environment with required SDK/NDK/native dependencies and external state.
- First upgrade validation must use a copy of an existing Spotygram installation/profile and prove same-signer update, retained TDLib login, database readability, cloud-sync discovery and local media/playback continuity.
- Do not change package ID, signing identity, storage paths, SQLite version, cloud-sync markers or release endpoints before this proof.
## MLib update-channel transition (implemented in this branch; not yet release-tested)

- Android latest-release lookup and release-page links now target ginjeira/MLib rather than Krablante/spotygram.
- The shared UpdateAsset download URL now resolves against the MLib repository.
- Desktop update requests identify as MLib; Android update download notifications use MLib.
- User-facing update labels have been aligned with the MLib channel.
- Transitional release asset filenames remain Spotygram-specific because the existing platform assetName methods, desktop packaging workflow, signed installer manifest text and installed desktop directory are still Spotygram-specific. This is deliberate until a coordinated packaging identity migration is tested.
- **HISTÓRICO (12-11-2026):** the MLib repository then had no validated MLib release pipeline/assets, so manual update checks from an MLib build found no usable update. **Current state:** the release pipeline now exists and v0.1.60 is published (manual, environment-gated); automatic checks remain non-blocking. The remainder of this bullet records the historical situation only.
- Existing cached update metadata is retained, but the download URL is derived from the new repository. An old cached Spotygram version is therefore not intentionally fetched from the upstream Spotygram repository.
- Desktop Ed25519 verification key and Android signing identity were not changed. Availability of their private keys has not been verified.
## Baseline CI added (not yet executed/observed)

- Added `.github/workflows/mlib-baseline.yml` on the implementation branch.
- Android job provisions JDK 21, Android SDK platform 37, build-tools 36.0.0, NDK 28.2.13676358, CMake and native build tools; it builds pinned TDLib and OpenSSL and assembles debug APKs for ARM64 and x86_64.
- Desktop job builds the Linux application image only, using pinned TDLib/libmpv prebuilts. It does not generate installers, sign artifacts, or publish a release.
- Both jobs use isolated temporary build state outside the checkout. Telegram API build credentials are set to non-working placeholders (0/empty) because compile validation does not require a real Telegram account or production API credentials. No user session or signing key is used.
- The workflow has push, pull_request and workflow_dispatch triggers. The GitHub Actions run and commit status endpoints available during this work returned no run/status for the latest workflow commits. Therefore the workflow is committed but neither successful execution nor build output has yet been verified.
- The baseline workflow is deliberately separate from the existing signed desktop release workflow and does not modify the release pipeline.
## Baseline CI execution update (12 Nov 2026)

- Run `43132643507` (`fix(ci): install Android 17 API 37.0 SDK package`) is executing against the current implementation branch.
- Desktop Linux application image job completed successfully: `:desktop:createDistributable` finished and the workflow's launcher/runtime-image assertions passed. This validates Linux image assembly only; it does not validate installer packaging, signatures, desktop runtime behaviour or other operating systems.
- Android job successfully provisioned JDK 21, Android SDK platform 37.0, build-tools 36.0.0, NDK 28.2.13676358 and native build tools. Native build is running; logs show OpenSSL Android ARM64 compilation with non-fatal `__ANDROID_API__` macro-redefinition warnings. TDLib compilation and APK assembly/output assertions have not yet been reported complete.
- Android result remains NOT VALIDATED until the job completes and both ABI APK output assertions pass.
- No artifacts are uploaded by this baseline workflow. It is not a release or signing workflow.

## Superseding decision: independent MLib installation (12 Nov 2026)

The initial in-place successor assumption recorded above is superseded. The user confirmed that Spotygram is a third-party project, that the two original private release keys are unavailable, and that MLib must coexist with Spotygram. MLib must not replace or update Spotygram.

The new authoritative decision is documented in [INDEPENDENT-IDENTITY.md](INDEPENDENT-IDENTITY.md). This branch implements the first isolation slice:

- Android release application ID is now `pt.ginjeira.mlib`; debug uses `pt.ginjeira.mlib.dev`. The inherited source namespace `app.spotygram` is retained temporarily to avoid a broad source/R-class refactor and is not the Android install identity.
- MLib version starts at 0.1.0 / versionCode 1. It is not an update of Spotygram.
- Android database keystore alias is MLib-specific.
- Build state is now `MLIB_STATE`, defaulting to `~/.local/state/mlib`; no fallback to `SPOTYGRAM_STATE` is allowed.
- Desktop runtime paths, cache paths, keyring account and runtime app ID are MLib-specific. The desktop image is named MLib.
- Desktop release packaging is explicitly disabled until the inherited installer/updater/manifest identities are migrated and a new MLib Ed25519 key pair is provisioned. No Spotygram private key is requested or reused.

No Spotygram private data is imported. Android package sandboxing and the new desktop paths/keyring account provide separate storage boundaries. MLib may authenticate to the same Telegram account using its own TDLib database and session.

### Validation status for this branch

The identity and build configuration changes are committed, but a new baseline build on this branch has not yet completed. The earlier CI run on `upgrade/mlib-phase-0` does not validate this branch. APK manifest inspection, side-by-side installation, Telegram login, database, playback, CloudSync and desktop coexistence remain NOT VALIDATED. Do not distribute this branch as a production build.


### CloudSync isolation correction for coexistence

The inherited Spotygram CloudSync identifiers must not be retained for an independent installation. This supersedes the earlier in-place-upgrade compatibility recommendation in this audit. MLib now uses a separate namespace: `mlib-sync/3`, `mlib-storage/1`, MLib-prefixed channel titles and an MLib-specific local cache filename. Discovery searches for MLib storage descriptions only; the protocol parser accepts MLib markers only. The payload/schema format remains version 3, but the channel identity and protocol markers are intentionally different so that MLib cannot adopt or mutate the Spotygram library-sync channel on the same Telegram account.

This change is source-level only and has not yet been verified against a live Telegram account. The first authenticated run must prove that MLib creates/discovers its own channel and leaves the Spotygram sync channel untouched.


## Current implementation status (12 Nov 2026)

- Android release/debug application IDs: `pt.ginjeira.mlib` / `pt.ginjeira.mlib.dev`.
- Android version name starts at 0.1.0; versionCode is derived monotonically from MAJOR.MINOR.PATCH. Android update assets are named `mlib-VERSION-ABI.apk`.
- Android release workflow `.github/workflows/android-release.yml` is manual and requires the MLib keystore and Telegram application credentials as repository Actions secrets. It verifies package, version, ABI, signature and SHA-256; it can create a draft release. It is not runnable until the workflow file is on the repository default branch and secrets are configured.
- Desktop development image identity and runtime paths are MLib-specific. Desktop installer generation and the inherited Spotygram packager/workflow are disabled until the installer format and new Ed25519 trust key are migrated.
- Build scripts use only `MLIB_STATE`; generated output and native sources remain outside the checkout.
- CloudSync uses a separate `mlib-sync/3` / `mlib-storage/1` namespace and MLib channel titles. It does not discover or parse Spotygram sync markers.
- The baseline CI run for the current identity branch has been repeatedly cancelled by subsequent pushes under its concurrency policy; no successful build on this branch is claimed yet. Earlier PASS evidence on `upgrade/mlib-phase-0` does not validate this branch.


## Validation and localization update (12 Nov 2026, 09:20 UTC)

This section supersedes the earlier statements in this audit that the current independent-identity branch had no successful baseline build. Those statements were accurate when written but are now outdated.

### Current baseline evidence

- Branch: `feat/mlib-independent-identity`
- PR: [#3](https://github.com/ginjeira/MLib/pull/3)
- PR head: `68687e96f610ef44a198134c323009ac15ebb65a` (localization update; subsequent Russian screenshot cleanup is in the branch history)
- Baseline workflow: [run 43217923574](https://github.com/ginjeira/MLib/actions/runs/43217923574)
- Android debug build (both ABIs): **PASS**. TDLib and OpenSSL native builds completed; Gradle reported `BUILD SUCCESSFUL`; two APKs were generated.
- APK metadata: both use `pt.ginjeira.mlib.dev`, `versionName=0.1.0`, `versionCode=1000`. The output assertions identified ARM64 and x86_64 APKs.
- Desktop Linux application image: **PASS**. `:desktop:createDistributable` completed and launcher/runtime-image assertions passed.
- This workflow produced no release artifact and performed no signing/release publication. It used placeholder Telegram application credentials; it does not validate Telegram authentication or runtime API access.

### Russian-language removal and locale scope

- Russian documentation files have been removed from the implementation branch.
- The Android locale configuration contains only `en` and `pt-PT`.
- The Russian Android resource directory is absent.
- The current Portuguese resource bundle is `shared/src/main/res/values-pt-rPT/strings.xml`.
- A key audit compared the English default bundle and the Portuguese bundle: all 424 English resource groups have Portuguese counterparts; 3 additional Portuguese-only keys are retained. No missing or duplicate keys, resource-type mismatches or placeholder mismatches were found. Plural resources were included in the structural parity check. This validates resource coverage and format, not visual review of every screen.
- A repository-tree audit found no Russian Markdown files, `values-ru` resources or Russian locale configuration. The remaining Russian-labelled screenshot `docs/screenshots/speed-light-ru.png` was removed in commit `96079c3c6790c4d9cf4dfd1ef2f79a209bb05a97`. The Android locale configuration lists only `en` and `pt-PT`.

### Still NOT VALIDATED

- Visual review of Portuguese translations across Android screens and validation of plural behaviour at runtime.
- Installation on a physical Android device and side-by-side coexistence with Spotygram.
- Upgrade/reinstall behaviour for an existing MLib installation and retention of MLib's own data.
- Telegram authentication using real MLib-owned application credentials.
- TDLib source discovery, library persistence, imports, downloads, playback, queue and background operation.
- Live CloudSync creation/discovery and proof that the Spotygram CloudSync channel remains untouched.
- Android updater download, signature verification and installation.
- Desktop runtime execution and coexistence on a user machine; desktop installers and release packaging remain disabled.
- MCat authentication, acquisition, job-to-destination-message correlation and import.

A successful CI compile is a build baseline only. It is not a functional acceptance test or a production-release approval.


## Branch implementation update — 13 Nov 2026

The following work was added to `feat/mlib-independent-identity` after the historical `main`-branch snapshot above. It is source implementation evidence, not runtime validation:

- Added original MLib artwork: an M-shaped audio waveform in mint, a coral pulse and a deep-navy launcher field. Android now has vector adaptive foreground/background resources, a monochrome icon and MLib notification artwork.
- Replaced the inherited Spotygram mark/wordmark on the authentication screen. Desktop window and generated PNG/ICO/ICNS package icons now use the MLib launcher artwork and filenames.
- Removed the unused inherited launcher, mark and silhouette artwork from active resources; retained the separate Takopi artwork notice for legal traceability.
- Reused the existing single TDLib client and authorization state machine for phone number, Telegram verification code and optional two-step verification password. QR and email fallback states remain available.
- Phone input now accepts either an international number or a national number interpreted using the device's default region and normalized to E.164 before submitting to TDLib.
- No second Telegram client, separate MCat login, Spotygram data access, or MCat production changes were introduced.

**Not yet validated:** Android resource/build checks for these changes, Desktop image build after icon migration, physical installation, real Telegram sign-in, 2FA, force-stop/restart session persistence, or coexistence with Spotygram. These remain explicit acceptance tests; a successful baseline build before this commit is not evidence for this update.

## Independent audit remediation — 20 Nov 2026

The independent audit findings were addressed in [INDEPENDENT-AUDIT-REMEDIATION.md](INDEPENDENT-AUDIT-REMEDIATION.md). **HISTÓRICO:** at this date, automatic evaluation releases from `main` were considered intentional for the single-user workflow; that is no longer the policy (current state: automatic bumps are disabled by default with `MLIB_AUTO_RELEASE=true`; publication is manual and environment-gated, and a tag push alone does not publish). All other audit findings have source fixes or explicit documentation. These changes still require the normal CI and device acceptance runs.
