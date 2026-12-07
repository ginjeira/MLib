# MLib — decision record

Record decisions and unresolved questions here. Add new decisions rather than silently rewriting history.

## D-001 — Product identity

**Status:** Accepted  
**Decision:** The new product is named **MLib**.  
**Rationale:** Library describes the product more broadly than a catalogue or player and gives it an identity separate from Spotygram and MCat Player.

## D-002 — Technical starting point

**Status:** Accepted as initial direction  
**Decision:** Retain the forked Spotygram application as the initial technical base. Preserve existing functionality and change visual identity only where appropriate.  
**Rationale:** Kotlin/Compose, TDLib, SQLite and playback provide a substantial base. A rewrite adds risk without an established need.

## D-003 — MCat meaning and boundary

**Status:** Accepted  
**Decision:** MCat is the separately developed system for obtaining music through a Telegram bot. It is a capability integrated into MLib, not the application name.  
**Rationale:** Separates product/library responsibilities from acquisition.

## D-004 — MCat Player status and role

**Status:** Accepted  
**Decision:** MCat Player was never in production, so it has no production history to preserve and is not a runtime dependency. It is nevertheless an explicit functional and knowledge source for MLib. Its useful workflows, features and lessons must be inventoried and selectively reimplemented.  
**Rationale:** MLib should benefit from the work already done in MCat Player without inheriting its architectural/security weaknesses or treating it as an operational system.

## D-005 — Platform scope and sequence

**Status:** Accepted  
**Decision:** Initial focus is Android. Web follows Android stabilisation. Android Auto and Android TV / Google TV are evaluated afterwards. Native iOS is out of scope; Web is the intended Apple-device access path.  
**Rationale:** Focuses initial delivery and allows platform-specific requirements to be designed deliberately.

## D-006 — Preserve Android local-first operation

**Status:** Accepted  
**Decision:** Do not make Android dependent on a new central MLib backend.  
**Rationale:** Spotygram operates directly with Telegram and local storage. A future Web service must not become a critical Android dependency.

## D-007 — Automatic playlist creation

**Status:** Accepted requirement; implementation details pending  
**Decision:** MLib should optionally create a local playlist when a playlist is obtained through MCat. The option must be configurable.  
**Rationale:** Organises imported collections while allowing users to opt out.

## D-008 — Album identification and completion

**Status:** Accepted requirement; matching design pending  
**Decision:** MLib should identify likely albums from the existing library and offer to search MCat for missing tracks.  
**Rationale:** Makes the library an active collection-management tool. Matching confidence and release identity require care.

## D-009 — No automatic destructive deduplication

**Status:** Accepted  
**Decision:** Matching may reuse existing tracks or flag duplicates, but must not automatically delete or overwrite user media. Ambiguous matches require review.  
**Rationale:** Telegram object, recording and library-entry identity are not interchangeable.

## D-010 — Existing MCat production system

**Status:** Accepted  
**Decision:** MLib development must not modify the existing MCat production system without separate explicit authorisation.  
**Rationale:** Protects the working acquisition system.

## D-011 — Application identity and update compatibility

**Status:** Open — blocking before first distributable MLib APK  
**Update:** Settled by [D-021](#d-021--settled-mlib-identity) for the current independent MLib identity.\
**Question:** Should MLib install alongside Spotygram as a separate app, or replace/migrate an existing Spotygram installation?  
**Impact:** Application ID, signing identity, update channel, package naming and data migration depend on this. Do not change inherited identity/signing until decided.

## D-012 — MCat bot protocol and acquisition behaviour

**Status:** Accepted as a functional reference  
**Finding:** MCat uses a Telegram user session to interact with the music bot, collect audio messages and forward them to a destination. MCat Player contains the richer user-facing workflow for search filters, numbered result selection, collection acquisition, deduplication and playlist/album handling.  
**Impact:** These behaviours are to be ported into MLib; neither repository's service/session/API is a runtime dependency. See D-019.

## D-013 — Desktop product support

**Status:** Open  
**Question:** Will MLib ship inherited Windows, Linux and macOS builds, or focus on Android plus Web?  
**Impact:** Branding, packaging, update channels and regression scope.

## D-014 — Album metadata source

**Status:** Open  
**Question:** Should initial album grouping rely on local tags and MCat results, or should an external metadata catalogue be considered?  
**Impact:** Determines confidence in missing-track identification and release distinction. Do not require an external service without demonstrated need.

## D-015 — Web service boundary

**Status:** Open — decide after Android stabilisation  
**Question:** Which Web operations require a service, and how will authentication, user isolation, MCat credentials and media delivery work?  
**Impact:** Web must not expose privileged credentials or make Android dependent on a central service.

## D-016 — Visual identity and inherited artwork

**Status:** Open  
**Question:** Which Spotygram visual assets will be retained, adapted or replaced?  
**Impact:** Upstream notice says the Takopi character/photo is not covered by the software's MIT licence. The code licence does not grant rights to that artwork.


## D-017 — Both MCat projects as knowledge sources

**Status:** Accepted  
**Decision:** Both the MCat acquisition system and the separate MCat Player project are sources of functionality and technical knowledge for MLib. Spotygram remains the initial codebase.  
**Rationale:** MCat supplies the working acquisition workflow; MCat Player supplies additional user-facing capabilities and lessons. The feature matrix records candidate carry-forward decisions.

## D-018 — MCat HTTP/API integration

**Status:** Rejected / superseded  
**Decision:** MLib will not use the MCat FastAPI service, Web credentials, job endpoints or shared server-side Telegram session.  
**Rationale:** MLib must implement the acquisition behaviour directly using its own authenticated TDLib client. This avoids an operational dependency on MCat and preserves MLib independence.

## D-019 — Native MLib acquisition engine

**Status:** Accepted  
**Decision:** Port the MCat and MCat Player acquisition behaviour into MLib using its existing TDLib session and native SQLite/library pipeline. The MLib client communicates directly with `@MusicsHuntersbot`, uses TDLib callbacks to select filters/results, collects the bot's audio messages, forwards them to the selected Telegram destination and imports the forwarded messages into its own library.  
**Explicit exclusions:** No MCat HTTP API, Web login, Telethon/GramJS client, MCat session, server process, shared jobs or MCat production changes.  
**Rationale:** MCat and MCat Player are functional references, not runtime services required by MLib.  
**Implementation constraints:** Serialize bot operations; correlate messages using a pre-selection message cursor; preserve partial successes; deduplicate conservatively; never delete existing media automatically. GinjMusic is the currently confirmed destination.  
**Validation:** Source implementation is in progress. CI, live bot interaction, destination forwarding, duplicate retry, playlist acquisition and playback must pass before the feature is considered validated.

## D-020 — Library sorting and custom playlist order

**Status:** Accepted  
**Decision:** Every library surface sorts by an explicit field and direction using a shared pure comparator module. The choice is persisted per surface in app preferences. Playlist track order and custom playlist order remain stored data; sorting is a view and must never mutate that order.  
**Rationale:** Users expect Spotify-like ordering in every tab without risking destructive reorders or silent data changes. Locale-aware comparison and missing values last keep ordering predictable in PT/EN.  
**Implementation constraints:** Sorting runs locally and is not part of CloudSync. Playlist `created_at`/`updated_at`/`position` are local columns (schema v13). The custom playlist order is local per account and is not synced.

## D-021 — Settled MLib identity

**Status:** Accepted\
**Decision:** The application is `MLib`; Android release package `pt.ginjeira.mlib`, debug package `pt.ginjeira.mlib.dev`; build state uses `MLIB_STATE`; the current version is `0.1.49`. This settles the identity question in D-011.\
**Rationale:** The independent identity is implemented and validated in the build and release configuration. It prevents coexistence and update conflicts with Spotygram.\
**Implementation constraints:** The inherited Kotlin source namespace `app.spotygram` is retained temporarily; it is not the Android install identity. Do not reuse Spotygram data directories, keys, sessions or CloudSync channels.

## D-022 — Release publication policy

**Status:** Accepted — implemented in RC2\
**Decision:** Publication is manual and gated by the protected GitHub `release` environment with reviewers. A `v*` tag push does not publish.\
**Implementation:** `.github/workflows/android-release.yml` is dispatched (or called) with an existing `vMAJOR.MINOR.PATCH` tag. A read-only job builds and verifies unsigned APKs; a separate publish job in the `release` environment signs them, verifies the pinned signer certificate, generates the SBOM, attests provenance and creates an immutable release. If the build or publish job fails before a release exists, a guarded cleanup job deletes the tag. Automatic version bumps remain disabled by default and require `MLIB_AUTO_RELEASE=true`; they never tag or publish.\
**Rationale:** Evaluation builds are not a stable production channel and must not become public merely because a tag was pushed.\
**Implementation constraints:** Do not reintroduce tag-push publication, a manual publish toggle, or asset overwrite (`--clobber`). After a release is published, a correction requires a new tag.

## D-023 — Desktop packaging and update trust

**Status:** Accepted\
**Decision:** Desktop packaging remains disabled and desktop update verification fails closed until the installer, manifest and updater identities are migrated to MLib and a new MLib Ed25519 key is provisioned. The inherited Spotygram public key has been removed.\
**Rationale:** A stale Spotygram trust chain could accept the wrong identity. Fail-closed is safer than a signed-update claim that is not true.\
**Implementation constraints:** `desktop.yml` is disabled, `package-desktop.py` refuses to run, `build-desktop.py` supports image-only builds, and `SignedBundle` requires a provisioned `update-key.pub`. Do not describe signed desktop auto-updates as working.
