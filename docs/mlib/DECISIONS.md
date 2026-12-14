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
**Decision:** The application is `MLib`; Android release package `pt.ginjeira.mlib`, debug package `pt.ginjeira.mlib.dev`; build state uses `MLIB_STATE`; the current version is `0.1.91` (0.1.90 published; 0.1.91 in preparation). This settles the identity question in D-011.\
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

## D-024 — Crossfade duration policy

**Status:** Accepted — implemented (0.1.47–0.1.59)\
**Decision:** Crossfade offers Off/2/4/6/8/12/15/20/30/45/60 s and is **Android-only**. Durations longer than the remaining time of the outgoing track are shortened to fit, and the overlap is skipped (normal transition) when there is not enough time.\
**Rationale:** Longer overlaps were requested by the owner; clamping to the remaining time avoids cutting tracks or producing invalid transitions.\
**Implementation constraints:** Duration is the only control; there is no `true_crossfade` toggle and no synthetic fade. Seek, manual skip, pause, stop and repeat-one cancel or skip the overlap. The desktop shows the setting as “Android only”. The 60 s limit is a product cap, not a technical maximum.

## D-025 — Measured loudness scope (P1)

**Status:** Accepted — implemented at track level (0.1.60); normalization v2 implemented (0.1.65, not published) and the earlier track-level limitations (no album gain, stepped gain, no dynamic limiter) are superseded by v2; device and Android Auto validation pending\
**Decision:** Measured loudness normalization is **track-level**, **Android-only** and **local/offline files only**. It uses EBU R128/BS.1770 integrated LUFS plus true peak 4x, target -16 LUFS (options -14/-16/-18/-23), true-peak ceiling -1 dBTP (options -1/-2/-3/-4/-6) and preamp; positive gain uses `LoudnessEnhancer`, negative gain uses engine volume. Missing measurement falls back to ReplayGain tags. The cache uses schema 16 (`loudness_tracks`/`loudness_links`/`loudness_albums`) and the analysis never mutates media files.\
**Explicit exclusions:** no album gain, no dynamic limiter beyond the static true-peak ceiling, no desktop measured gain, no remote/streaming analysis. Device and Android Auto validation remains pending.\
**Update (0.1.65, not published):** v2 adds automatic/default-on operation, album gain (tags or an energy-weighted measured aggregate), a 250 ms gain ramp and a `DynamicsProcessing` safety limiter, and removes the bulk analysis action; the residual limits are no sample-accurate true-peak limiter, iTunNORM ignored, and album fingerprints refreshed on measurement rather than live membership edits. Device/Android Auto validation remains pending.\
**Rationale:** A real measured path fixes the “some tracks are much louder” complaint without changing files or the sync wire format.\
**Implementation constraints:** Settings stay local per device and outside `LibrarySync.settings`. `loudness_albums` now backs the v2 measured album aggregate (not published). Do not claim desktop measured gain or validated device behaviour; album gain and the `DynamicsProcessing` safety limiter exist in v2 (0.1.65, not published).

## D-026 — Custom graphic equalizer requirement

**Status:** Accepted requirement; MVP implemented (not published); device validation pending\
**Decision:** A custom graphic equalizer is an accepted requirement (LMGL point 3): per-band sliders with a saved custom curve/preamp, reset, applied to both crossfade engines and Android Auto. A separate equalizer profile for phone/tablet versus Android Auto is a companion requirement (LMGL point 4).\
**Rationale:** The current equalizer only offered fixed presets; the owner asked for user-defined curves and per-surface profiles.\
**Implementation note (MVP, 10-12-2026):** Implemented locally and uncommitted (not published): 8 fixed bands (60, 120, 250, 500, 1k, 2k, 4k, 8k Hz) ±12 dB with preamp `-12..0 dB`, `CUSTOM("custom")` in the preset enum, and a resolved `EqualizerCurve`/`CustomEqualizer`. Persistence uses local prefs `equalizer_preset=custom`, `equalizer_custom_gains` (CSV of 8 floats) and `equalizer_preamp_db` (float), **not** a versioned JSON document. The editor seeds from the stored custom curve, applies on slider release, Reset flattens and applies, and Close does not revert. Android folds the preamp into band levels and clamps to `bandLevelRange` (device-band mapping via nearest target); desktop mpv uses a real `volume` node plus `equalizer` filters. Everything stays local, unsynced (`LibrarySync.settings` untouched); no release/version. `AudioQualityTest` 23 and `MpvEqualizerTest` 7, total desktop 496, 0 failures. Fase 2 (vertical bars/a11y) and Fase 3 (per-surface profiles, LMGL point 4) remain. Detail in [`AUDIO-QUALITY-PLAN.md`](AUDIO-QUALITY-PLAN.md) §5.\
**Implementation note — per-surface profiles (MVP, 10-12-2026):** LMGL point 4 is implemented locally and uncommitted (not published): separate **DEVICE** and **CAR** profiles with local, unsynced prefs (`equalizer_preset_car`, `equalizer_custom_gains_car`, `equalizer_preamp_db_car`); the car profile inherits the device profile until a car key is stored and mirrors device changes until then. A car-host media controller connected to `PlaybackService` (gearhead, gms.car, apps.automotive, android.car) sets `carSession`; `onPostConnect`/`onDisconnected` derive it from the currently connected controllers and `onDestroy` clears it. `PlaybackQueue` combines `carSession` + both profiles, and the EQ dialog has a Phone/tablet vs Android Auto selector that shows both labels when they differ. `AudioQualityTest` 32 and `ServiceAccessTest` 16; total desktop 508, 0 failures. **Limitations:** AAOS/OEM package variance may not activate the car profile, `carSession` means a car-host controller is connected (not that audio is routed to the car), and device validation is pending. Not a release; version unchanged at 0.1.63.\
**Implementation constraints / residuals:** Device EQ band count, centre frequencies and gain range remain OEM-dependent, and multiple device bands can map to one target. Preamp is attenuation-only but band boost plus preamp can still saturate/clip, and there is no UI notice when the hardware EQ cannot attach (playback continues without EQ). Device/Android Auto validation is pending. Fase 2 (vertical bars, accessibility polish) and the AAOS/OEM detection refinement remain unscheduled. Per-surface EQ is an implemented MVP; do not describe the MVP as published or validated on device.

## D-027 — Radio via Radio Browser

**Status:** Accepted — implemented and published as 0.1.66; device/Android Auto/DHU validation pending\
**Decision:** MLib gains a **Radio** area backed by the public Radio Browser directory. The MVP offers search and popular stations, favourites and recently played, and live playback through the existing MediaSession/composite; HTTP and HTTPS streams plus HLS are accepted, but the station list is filtered to HTTPS-only entries. Favourites and recents are stored as **local JSON** and are not synced. Android Auto exposes Radio with Favourites/Recents under a simpler Home/Library/Radio root (at most four tabs).\
**Rationale:** Radio is a distinct, expected surface that reuses the existing playback stack instead of adding a second player, while keeping scope small and the directory usage respectful.\
**Explicit exclusions:** no recording, no scraping, no cross-device sync of favourites/recents, and no desktop radio.\
**Implementation constraints:** Radio is live/not seekable and is excluded from crossfade and measured normalization; EQ and the safety limiter still apply. The AA root must stay within the four-tab car limit, and AA radio search is not available (track search only). Do not claim ICY now-playing metadata, stream reconnect, or device validation as done.

## D-028 — Android Auto “For You” recommendations

**Status:** Accepted — implemented and published as 0.1.67 (11-12-2026); device/Android Auto/DHU validation pending\
**Decision:** Android Auto exposes a native recommendation source through `LibraryParams.isSuggested`, plus a browsable fallback folder (“Para si”) when the host does not request the suggested root. The suggested content is a **single flat list** of playlists and favourite radios (no nested tree), and a recommended playlist starts at its **first track in normal order** (not shuffled) when selected.\
**Rationale:** This is the Android Auto-native “For You” entry point and keeps the car surface simple and predictable, reusing the existing library and radio data without a second recommendation service.\
**Explicit exclusions / residuals:** only playlists and favourite radios are recommendations in this release; host support for `isSuggested` and its caching behaviour vary by AA host and remain to be validated on device; no online/algorithmic recommendation engine is added.

## D-029 — Radio sources and reliability

**Status:** Accepted — implemented and published as 0.1.67 (11-12-2026); device/Android Auto/DHU validation pending\
**Decision:** Radio uses **Radio Browser** as the primary directory, **TuneIn public search** as a second source behind a **kill switch**, and **custom station URLs** plus **M3U/PLS import** for user-supplied streams. Country and language defaults are **derived from the device locale**; there are **no hardcoded country lists**. Stream reliability adds **probing and health caches** with **re-resolution** of failed stations.\
**Rationale:** Multiple sources and local custom streams make radio resilient when a directory is unavailable, while locale-derived defaults avoid a PT-only assumption.\
**Explicit exclusions / residuals:** TuneIn depends on a public API with ToS/rate limits, and some streams are HTTP-only; Icecast and commercial directories are **deferred**; HLS ICY metadata is **not parsed**; the custom station file picker is absent; validation on device/Android Auto/DHU remains pending.

## D-030 — Podcasts

**Status:** Plan approved; Phase 0 published 0.1.74; Phase 1 complete in 0.1.76, with Discover hotfixes through 0.1.85, except residuals and device validation; Phase 2 pending\
**Decision:** MLib adds **audio-only** Podcasts, Android-first; desktop playback is unsupported, while desktop browsing/import may remain. Discovery v1 uses **RSS/Atom publisher feeds** as the source of truth plus the **keyless iTunes Search API** for discovery; it later evolves to **both iTunes and Podcast Index**, with Podcast Index optional behind a **user-provided key**. Subscriptions and progress are **local-only** in v1 and evolve later to **full sync** (subscriptions and progress) through a **new CloudSync protocol version**. Android Auto's root mirrors the phone's three first-level sections: **Música / Rádio / Podcasts**. Home ("Para si") and Library ("Biblioteca") become children of Música; Podcasts is the third root tab, leaving the fourth AA slot free. The Radio tab/children stay unchanged. This revises the AA root described in D-027. Downloads are **phase 2**. HTTP-only enclosures default to a clear “not supported” error. Episodes get a **SQLite catalogue** (additive migration, schema **17**) because they need search, sort and progress; episodes are **not** forced into `tracks`.\
**Rationale:** Podcasts are a natural extension of a music/radio library and can reuse the existing playback, queue, EQ, sleep-timer and Android Auto infrastructure without a second player, while keeping v1 keyless, scraping-free and low-risk. A dedicated episode schema avoids distorting the track model and leaves room for sync and offline later.\
**Explicit exclusions / residuals:** No downloads, no sync, no Podcast Index and no Android Auto podcast search in v1; no video; HTTP-only enclosures unsupported; desktop playback unsupported. The iTunes Search API is an external keyless dependency with ToS/rate-limit caveats.\
**Implementation constraints:** Additive SQLite migration to schema 17; secure XML parsing with DTD/external entities disabled and size/entry caps; on-demand playback with `isLive=false` (seekable); a distinct `podcast:` media namespace separate from `spotygram://` and `radio:`; keep the AA root aligned to the three first-level sections (Música/Rádio/Podcasts), with the fourth slot free; bundle no API keys. See [`PODCASTS-PLAN.md`](PODCASTS-PLAN.md).\
**Implementation note (Phase 0, 0.1.74, 12-12-2026):** Phase 0 is published in 0.1.74. Schema 17 adds `podcast_shows` and `podcast_episodes` (with local `played`/`position_ms`) via an additive migration; new files are `Podcasts.kt`, `PodcastStore.kt`, `PodcastFeedParser.kt`, `PodcastFeedClient.kt`, `PodcastRepository.kt`, `PodcastScreen.kt` and `PodcastPlayerScreen.kt`. The parser handles RSS 2.0, Atom and iTunes extensions with DTD/external entities disabled, a 5 MiB body cap and 500 episodes; the client uses conditional GET (ETag/Last-Modified). Phone Podcasts enables Continue/Subscriptions/Add feed/Settings and episode playback with resume/progress and mini/full player. Verification: 897 desktop tests, 0 failures, and a live RSS smoke test (Planet Money, 355 episodes, HTTPS audio). Residuals: iTunes discovery, Android Auto Podcasts (3-tab root, Phase 1), downloads/OPML, per-show speed, chapters/transcripts, video, sync, HTTP-only enclosures and desktop playback. Device validation pending.\
**Implementation note (Phase 1, 0.1.75, 12-12-2026):** Phase 1 is implemented and tested in 0.1.75. Phone Discover uses the keyless iTunes Search API (`itunes.apple.com/search`, query terms only, cached and rate-limited, “Data from Apple Podcasts” attribution) while Add feed remains; `PodcastSearchClient.kt` and its tests are new. The Android Auto root is aligned to Música/Rádio/Podcasts: Home (“Para si”) and Library (“Biblioteca”) are now children of Música, Podcasts is the third root tab, and its browse exposes Continue/Subscriptions/Recent and show → episode lists; episodes use `MEDIA_TYPE_PODCAST_EPISODE`. Auto-resume fixes: podcast playback records `LastMediaKind.PODCAST`, the restored music queue is only applied when the last kind was MUSIC, and `onPlaybackResumption` rebuilds radio/podcast playback for a radio/podcast last kind. Playlist robustness: normal play-all no longer returns an empty window that clears the queue and starts ordered/repeat-off without overwriting the saved mode; empty/dead playlist nodes are non-playable; a playable duplicate alias is used as fallback. Verification: 929 desktop tests, 0 failures. Residuals: AA podcast queue/next is single-episode, the resumed podcast progress watcher is not started, no AA podcast search, iTunes ToS/rate limits, and Phase 2 downloads/OPML/sync. Device/Android Auto validation pending.\
**Implementation note (0.1.76, 12-12-2026):** Discover now opens with the Apple Top Podcasts chart for the device region plus category shortcuts (Notícias/Comédia/Tecnologia/Desporto/Cultura/História/Ciência/Portugal), using keyless batch lookups that are cached, rate-limited and attributed; free-text search and Add feed remain. Episodes are auto-marked played at 95%, and the Android Auto resumption/native podcast path now also starts the podcast progress watcher (phone and normal AA already did), so resumed episodes are saved/marked and leave Continue; manual mark/unmark remains. Verification: 938 desktop tests, 0 failures. Phase 1 is complete except residuals (AA single-episode queue, no AA podcast search, Phase 2 downloads/OPML/sync) and device/Android Auto validation.\
**Implementation note (0.1.79, 12-12-2026):** Region fallback corrected. Any Portuguese (`pt`) app locale now defaults to **Portugal (PT)**, and when the PT chart fails or returns no entries the fallback performs a **same-country search in the PT store** rather than the US chart; the PT fallback is never US, and the **US is used only as the last-resort default for a locale without a country, or when explicitly selected**. The selected region is **persisted per user** (`podcast_region`, validated against PT/BR/US/GB) so the choice survives an app restart. The PT/BR/US/GB region chips remain and no US fallback is cached. Verification: 949 desktop tests, 0 failures; device validation pending.\
**Implementation note (0.1.80, 12-12-2026):** Region default now comes from the **device/system locale** (`Platform.deviceLocale`; on Android `Resources.getSystem()`), **independent of the app UI language**, and requests **no location permission**; a Portuguese phone opens **Portugal** even when the app UI is in another language. A **“Telemóvel/Automático”** option clears the manual preference and follows the device again, alongside **PT/BR/US/GB**; an explicit manual choice is **persisted per user** (`podcast_region`, validated against PT/BR/US/GB) and survives an app restart. The Portuguese Top stays Portuguese, and the **PT fallback remains a same-country search in the PT store**, never the US chart; the **US is used only as the last-resort default for a locale without a country, or when explicitly selected**. The 0.1.79 menu anchoring fix remains. Verification: 949 desktop tests, 0 failures; device validation pending.\
**Implementation note (0.1.85, 14-12-2026):** Portuguese Discover regressions fixed. The Top chart now tries the chart hosts **in order** — `rss.applemarketingtools.com` first, then `rss.marketingtools.apple.com` — and keeps the **first non-empty chart**; a host that fails or returns an invalid/empty chart is **not** sent to the iTunes lookup. When every host fails or is empty, the fallback remains a **same-country search in the selected store**, using `notícias` for **PT/BR** and `podcast` for other countries. The PT fallback still **never uses the US chart**, and the US remains only the last-resort default for a locale without a country or when explicitly selected, with no US fallback cached. Selecting **Portugal** (or **Telemóvel/Automático** on a PT device) restores Portuguese store content. Verification: **976 desktop tests, 0 failures**; device validation pending.\
**Implementation note (0.1.81, 12-12-2026):** Schema **18** adds `podcast_shows.sort_order` through an idempotent additive migration (the column is added only when missing, so a schema-17 database repaired in place is handled too). `PodcastStore.shows()` orders subscribed shows by `sort_order, title`; `PodcastStore.reorderShows(ids)` rewrites contiguous positions, ignores unknown/not-subscribed IDs, keeps any omitted show in its relative order at the end, and `PodcastRepository.reorderShows` reloads the flow. A brand-new subscription appends at `MAX(sort_order)+1`, while refresh and rename never change an existing slot. The Subscriptions tab has a **Reorder mode with up/down arrows** (no drag) and Android Auto lists shows in the same stored order (no reorder UI in the car). Separately, the Podcasts **“Definições”** entry in the section menu now opens the **global Settings sheet** instead of the empty `podcastTab=3`. Verification: **955 desktop tests, 0 failures**; device validation pending. Radio cache is **not** implemented.

## D-031 — Interrupção de notícias/trânsito (proposta)

**Status:** Proposed / backlog; **not implemented**. No code, version, changelog or commit. This is not an approval.
**Decision (summary):**
- Add a **Settings** option pair — “Ativar notícias” and “Ativar trânsito” — where the user selects **one verified news station** and **one verified traffic station**; each list shows only stations verified for that signal, and with none verified the app explains why instead of showing an empty list.
- Only trigger when something is playing; no action when idle. The app **pre-empts** playback, switches to the station for the detected block, and **restores** the previous content (track, playlist, album, radio or podcast episode) **and position** afterwards.
- Allow **manual cancel**; do **not** restore if the user changes content during the interruption.
- Use **one main player** with a **snapshot/pre-emption/restore controller** — **no second playback player**. Keep at most **one news + one traffic** lightweight monitor, using a silent decoder only if audio analysis is required.
- **Detection** depends on RDS/hybrid (RadioDNS/RadioPG), EPG, broadcaster metadata, schedule/format and on-device audio analysis; IP has no RDS, and third-party Android Auto apps do not see TP/TA/PTY. Ship in **phases**: A schedule/metadata (approximate), B live marker/hybrid (exact), C on-device audio detection (experimental).
- **No code until a verified signal strategy exists.**
**Rationale:** The feature mirrors RDS-TA behavior valued in FM radio but cannot rely on a canonical TA flag over IP. A one-player snapshot/restore keeps the existing radio/queue/podcast stack intact, and phasing avoids over-promising exact detection where broadcaster coverage is incomplete.
**Residuals / open questions:** verification source (RadioDNS/SPI vs broadcaster metadata vs schedule), one vs multiple stations per signal, behavior during manual interaction, and Android Auto presentation within third-party limits.
**Constraints:** IP has no RDS; AA third-party limits apply; broadcaster coverage, false positives, battery/data/privacy are real costs; **no recording**; **no paid/cloud dependency by default**. Full design in [`NEWS-TRAFFIC-PLAN.md`](NEWS-TRAFFIC-PLAN.md). Do not describe this as implemented or approved.

## D-032 — Navegação one-handed: seletor de secção na barra inferior

**Status:** Implemented in 0.1.78 (12-12-2026); menu anchoring fixed in 0.1.79 (12-12-2026); device/Android Auto validation pending\
**Implementation note (0.1.79, 12-12-2026):** The upward section menu is now anchored directly above the fourth button using a `Popup` plus a `PopupPositionProvider` (bottom at the button top, right-aligned) instead of opening mid-screen. The same hotfix also persists the podcast Discover region per user (`podcast_region`, PT/BR/US/GB), with Portuguese defaulting to Portugal. Verification: 949 desktop tests, 0 failures; device validation pending.\
**Implementation note (0.1.80, 12-12-2026):** The podcast Discover region default is now derived from the **device/system locale** (`Platform.deviceLocale`) rather than the app language, adds a **“Telemóvel/Automático”** option that clears the manual override and follows the device, and keeps a manual PT/BR/US/GB choice persisted in `podcast_region` across restarts. Verification: 949 desktop tests, 0 failures; device validation pending.\
**Decision:** The fourth bottom-bar cell (formerly Settings in every section) becomes a **section menu** showing the active section. Tapping it opens an **upward menu** with **Música/Rádio/Podcasts + Definições**, so section switching and settings live within one-handed reach. The **top section selector** and the **top-right settings gear** are removed; settings opens for the active section. The **first three destinations are unchanged** and **Android Auto is unaffected**.\
**Rationale:** Section switching and settings were split between a top selector and a top-right gear, both hard to reach one-handed on tall phones. A single bottom menu keeps the primary destinations untouched and consolidates the two secondary actions without changing the car surface.\
**Residual:** Settings now takes two taps (open the menu, then Definições), and device/Android Auto validation of the new menu and Back behaviour remains pending.\
**Implementation note (0.1.81, 12-12-2026):** In the Podcasts section the section-menu entry **Definições** now opens the global Settings sheet (`sheet = "settings"`) instead of setting `podcastTab = 3`, which opened an empty podcast tab. The four-item menu, its anchoring and the other sections are unchanged. Verification: **955 desktop tests, 0 failures**; device validation pending.

## D-033 — Buffer de rádio (implemented in 0.1.82)

**Status:** Accepted — implemented in 0.1.82; audit fixes in 0.1.83 (published, 13-12-2026); 0.1.88 radio resilience published 14-12-2026; device validation pending \
**Audit note (0.1.83):** Radio retry now scales with the configured buffer, permanent HTTP 4xx fails fast (except 408/425/429), the allocator target is raised for long buffers, a paused radio item seeks to the live/default position before playing, and the setting is hidden on desktop. The 30 s default remains a target rather than offline radio, and detecting a stalled network can take about the 15 s HTTP read timeout. \
**Update (0.1.87, radio resilience — published 14-12-2026):** Radio retry is now **unlimited with a capped finite backoff** while radio is selected, for all network, HTTP and parser failures; there is **no permanent-4xx fail-fast** on the radio path. A **service-level reconnect fallback** handles fatal player errors with capped backoff while keeping the station selected (see D-036). Radio remains live and not offline. \
**Decision:** Live radio keeps a **forward buffer**, **30 s by default**, configurable to **15/30/45/60/90/120 s** in Settings → Radio. The buffer is **radio-only**: it is implemented by a mutable `DefaultLoadControl` subclass (`RadioAwareLoadControl`) switched by `RadioBufferConfig.radioMode`, while music and podcast buffering keeps the stock 15/30 s decisions. A radio-aware retry policy (`RadioAwareLoadErrorHandlingPolicy`) retries a stream long enough for the configured buffer to survive a short outage. Values are local to the device and are not synced. \
**Rationale:** A short mobile-network loss should not stop a live station. A forward buffer bridges brief outages without turning radio into an offline/download feature or changing how music is buffered. \
**Explicit exclusions / residuals:** Radio stays **live and not available offline**; the buffer does not make streams seekable, does not record, and does not download episodes/tracks. The setting only affects the Android load control. Do not claim offline radio, downloaded radio, or device-validated buffering. \
**Implementation constraints:** Keep `RadioBufferConfig.radioMode` true only while a radio session is active so music/podcast decisions fall back to stock defaults. Persist the chosen duration through the existing local settings path; `allowedRadioBufferSeconds` normalises out-of-range values to the nearest offered duration (ties to the shorter one). Validation on device/Android Auto/DHU remains pending.

## D-034 — Manual da app e definições por áreas (implemented in 0.1.82)

**Status:** Accepted — implemented in 0.1.82; audit fixes in 0.1.83 (published, 13-12-2026); device validation pending \
**Audit note (0.1.83):** Settings areas are toggleable with state descriptions and headings for accessibility, the buffer chooser is selectable, and the radio buffer row is hidden on desktop. The manual Back returns to the embedded settings, and the manual text now uses present tense and the actual area names. The stale podcast tab 3 is removed, so the Podcasts settings entry opens the global sheet. \
**Decision:** Settings gains a **top item “Manual da app”** opening a dedicated `ManualScreen`, and the remaining options are grouped into **collapsible areas** (for example music/acquisition, playback/audio, library/metadata, appearance/language, sharing, Android Auto, storage/cache, downloads/bot/sources, account/sync and updates/about). The manual covers **initial Telegram setup**, the **destination channel**, the **bot**, **music**, **radio including the buffer**, **podcasts**, the **settings areas**, **sync**, **privacy/network** and **troubleshooting**, and is written to be readable without Telegram (local mode). \
**Rationale:** Settings had grown long and hard to scan, and users needed an in-app explanation of the main workflows and options instead of external documentation. Collapsible areas keep each group short while the manual provides the explanatory layer. \
**Explicit exclusions / residuals:** The manual is static/on-device text; it introduces no new network calls. Area expansion is **session-local** (not persisted across restarts). The settings **“Definições”** entry continues to open the **global Settings sheet** (including from the Podcasts section menu, fixed in 0.1.81). Do not describe the manual as replacing provider terms/privacy policies or as device-validated.

## D-035 — Now-playing: artista na linha principal em todas as superfícies (implemented in 0.1.82)

**Status:** Accepted — implemented in 0.1.82; audit fixes in 0.1.83 (published, 13-12-2026); queue-entry consistency in 0.1.84 (published, 13-12-2026); composite artwork and stale-song cleanup in 0.1.86 (published, 14-12-2026); device validation pending \
**Audit note (0.1.83, H1 accepted):** The accepted behaviour is confirmed as artist-first on **all** now-playing surfaces (phone notification, lock screen, Bluetooth and Android Auto) for both radio and music, with podcast episodes unchanged. A shared line helper removes duplicate station text from the secondary/album lines, the queue track item keeps the song-first base so RadioSessionPlayer remains the single artist-first producer, and the play button’s content description is station-specific. Crossfade metadata is preserved while a crossfade is active. \
**Update (0.1.84, queue consistency):** `RadioSessionPlayer` now applies the artist-first metadata to **all non-external session playlist entries**, not only the current item, so the Android Auto/session queue rows and the current now-playing stay consistent; external radio/podcast entries are not rewritten, and a running crossfade keeps its own label/badge. The stored queue base remains song-first; only the session display metadata is rebuilt. \
**Update (0.1.86, composite artwork and stale-song cleanup):** Android Auto and the phone notification now receive **composite radio artwork** from `RadioCompositeArtwork`: with a song cover the cover stays the base and a small station logo (or a station-name badge when no logo exists) is overlaid at the top-left; without a cover the station logo (or a generated background) is the base with the station name at the top-left. The composite is generated/cached off the main thread and passed to the session through `setArtworkData`; the phone UI and the original artwork are unchanged. **All now-playing surfaces remain artist-first.** Separately, a metadata event that carries ICY/song frames but no usable song (Dalet `DB_SONG_ID=0`, empty/ad/unknown `StreamTitle`, or HLS with no title) now **clears the song, artist and artwork while keeping the station**, so the UI/session fall back to the station name; timestamp-only HLS events do not clear the current song. Verification: **978 desktop tests, 0 failures**; device validation pending. \
**Decision:** On **all now-playing surfaces** — **phone notification, lock screen, Bluetooth and Android Auto** — the **artist/singer** is shown on the **primary `title` line** and the **song** on the **secondary `artist`/subtitle line** for both radio and music. For radio, the station stays in the album/subtitle context, and when a stream sends no artist the song (or station name) fills the primary line. **Podcast episodes are unchanged**. The session display metadata for queue entries is rebuilt artist-first; the stored base items are not rewritten. \
**Rationale:** The owner requested artist-first presentation, matching how the primary line is read at a glance while the song remains visible on the secondary line; keeping the same order on every surface avoids the phone and car showing different metadata. \
**Explicit exclusions / residuals:** This is a display-only change for the now-playing surfaces named above; it intentionally reorders phone notification/lock-screen/Bluetooth metadata as well as Android Auto. It does not alter persisted queue items, ICY parsing, podcast metadata or podcast episodes. Validation on device/Android Auto/DHU remains pending.

## D-036 — Radio playback reliability and Android Auto favourite queue (implemented and published in 0.1.87)

**Status:** Accepted — implemented and published in 0.1.87 (14-12-2026, release run [`49317348317`](https://github.com/ginjeira/MLib/actions/runs/49317348317)); device validation pending \
**Decision:** In Android Auto **Radio > Favorites**, selecting a favourite station expands it into the **HTTPS-playable favourites queue in persisted order** (falling back to recents when favourites are unavailable), exposed as an **external multi-item session queue**, so **Next/Previous** switches streams and updates now-playing, recents and last radio; resuming the last radio also builds the surrounding favourites queue. While radio is selected, the **Media3 loader retries indefinitely with a capped finite backoff** for all network, HTTP and parser failures (**no permanent-4xx fail-fast**), and a **service-level reconnect loop** handles fatal player errors with capped backoff, keeping the station selected and suppressing the generic playback-failed snackbar for radio. Stop/pause hardening: notification dismissal no longer sends **STOP** for radio (music/podcast unchanged), the session hides the play button during transient suppression, `onTaskRemoved` keeps ongoing radio alive while buffering or suppressed, `stop` no longer clears the selected station, `CrossfadePlayer` resets both engines' `playWhenReady` and logical state on stop, syncs external audio-focus/becoming-noisy and `SUPPRESSED_TOO_LONG` suppression-timeout `playWhenReady` changes and prepares again when resuming from IDLE, preserves live `MediaItem.LiveConfiguration` in the logical timeline so Android Auto/legacy Previous moves to the previous station instead of restarting the current stream, the radio toggle pauses while suppressed/buffering/IDLE reconnecting instead of restarting, and clearing the music cache no longer pauses/stops live radio. \
**Rationale:** The three user-reported regressions were: Android Auto favourites could not navigate Next/Previous between stations, radio stopped or failed permanently when the network dropped or the buffer ran out, and radio could be stopped unintentionally by notification dismissal, external focus changes, task removal or cache cleanup. The fixes address those regressions without changing music/podcast playback semantics. \
**Regression fixes:** Favourite-radio Next/Previous now switches streams within the favourites queue; preserved live metadata keeps Android Auto/legacy Previous switching stations instead of seeking the live stream back to zero; transient network/HTTP/parser failures and fatal player errors keep retrying with capped backoff and keep the station selected; `SUPPRESSED_TOO_LONG` timeout resyncs the logical play-when-ready state so a later station switch does not auto-play; pressing pause cancels a pending reconnect if the player reports external radio; notification dismissal, transient suppression, task removal, explicit stop/pause and cache cleanup no longer stop live radio unexpectedly. Verification: **991 desktop tests, 0 failures**; device/Android Auto validation pending. \
**Explicit exclusions:** Radio remains **live and not offline** (no recording, download, seek or offline radio); music behavior is unchanged, and music cache cleanup does not interrupt external streams (radio and podcasts); notification dismissal is radio-only (music/podcast unchanged); the suppression play-button icon applies to the session; there is **no offline** mode for radio.

## D-037 — Multi-source live radio endpoints and failover

**Status:** Accepted — implemented and published in 0.1.88 (14-12-2026, release run [`49330805436`](https://github.com/ginjeira/MLib/actions/runs/49330805436), tag [`v0.1.88`](https://github.com/ginjeira/MLib/releases/tag/v0.1.88)); device validation pending \
**Decision:** Each radio station may keep up to **3 fallback HTTPS endpoints** in a local sidecar store (`radio_endpoints_v1`), keyed by station UUID, discovered from Radio Browser raw `url`, TuneIn M3U/PLS alternatives and the station's `additionalUrls`, or added/removed manually from the radio player. Endpoints are preserved across snapshots and re-resolution. Fallback probes are TTL-validated on IO with a bounded **local** diagnostics sidecar (`radio_diagnostics_v1`, 200-event ring); HTTPS-only and the TuneIn kill switch policies are preserved. Resolution-time fallback replaces an invalid, placeholder or unresolvable primary stream. Failover triggers only when playback stalls after buffer exhaustion or on a fatal radio error, replacing the current stream URI while preserving station `mediaId`, external queue, now-playing and Android Auto identity; single-engine fallback preserves the playlist, stops tight cycling with cooldown/backoff, marks failed fallbacks unhealthy, and the loader retry remains infinite. The radio player Sources dialog shows the primary URL and fallbacks with status, add/remove, force test, bounded diagnostics and clear, with EN/PT strings and state keyed by station. \
**Rationale:** A station's primary URL can be dead, HTTP-only, a placeholder or unresolvable even when an alternative HTTPS stream exists. Local fallback endpoints keep live radio resilient without changing station identity or the surrounding Android Auto queue, and the cooldown/backoff prevents tight source cycling while keeping retry infinite. \
**Explicit exclusions / residuals:** Diagnostics and endpoints are **local-only and not synced** via CloudSync. Radio remains **live and not offline** (no recording, download or seek); **music and podcasts are unchanged**. Verification: **1025 desktop tests, 0 failures**; Android build/lint pending CI; device/Android Auto validation pending.

## D-038 — Radio → Library local discovery history

**Status:** Accepted — implemented and published in 0.1.89 (14-12-2026, tag `a654adb`, release run [`49337700648`](https://github.com/ginjeira/MLib/actions/runs/49337700648)); device validation pending \
**Decision:** MLib adds a local-only **Rádio → Biblioteca / “Ouvido na rádio”** discovery history. SQLite **schema 19** adds two additive tables through an idempotent migration and an idempotent `onOpen` repair: `radio_song_history` (station UUID + normalized song key, `first_seen_at`, `last_seen_at`, `seen_count`, unique per station+song, 30-minute dedupe window, cap of 500 non-wishlisted rows pruned by last-seen order) and `radio_song_wishlist` (`song_key` primary key, saved metadata; cap 500; wishlisted songs are protected from history pruning and survive it). `RadioRepository` records a song only after valid **changed** parsed ICY/Dalet/HLS metadata; ads, unknown/placeholder titles, Dalet `DB_SONG_ID=0` and unrecognized XML are ignored, and repeated ICY frames are deduped. Persistence runs off the main thread in `RadioHistoryRepository`; the history does not reload the library and is **local-only** — it is not part of CloudSync, `LibrarySync` or export. Matching uses Unicode-safe normalization (accents, Latin, Cyrillic, CJK, Greek) against `LibraryState` tracks that are `inLibrary` only, producing **IN_LIBRARY / POSSIBLE / MISSING** statuses computed off the main thread in the UI. The new “Ouvido na rádio” screen is reachable from the Radio header and Radio player, supports All/Saved/In library/Missing filters, wishlist save/remove, match badges, a local-only note and a **prefilled-only** Telegram acquisition search that opens the acquisition sheet without auto-searching; Back preserves the radio tabs and acquisition sheet host. Settings adds a clear-history row with counts, local-only/irreversible help, a confirmation dialog and success feedback after the async clear; EN/PT manual radio/privacy sections are updated. \
**Rationale:** Users want to keep track of songs heard on live radio and find missing ones locally without turning radio history into a synced library or cloud feature. Keeping matching tied to `inLibrary` tracks avoids false “already in library” results from hidden sources, and protecting the wishlist keeps saved discoveries while bounding the history size. \
**Explicit exclusions / residuals:** History and wishlist are deliberately **local-only** (no CloudSync/export/sync, no automatic library mutation or acquisition); radio remains live and not offline; only `inLibrary` tracks can match. Verification: **1050 desktop tests, 0 failures**; published in 0.1.89 (14-12-2026, tag `a654adb`, release run [`49337700648`](https://github.com/ginjeira/MLib/actions/runs/49337700648)); device validation pending.

## D-039 — Adaptive local crossfade

**Status:** Accepted — implemented and published in 0.1.90 (14-12-2026, tag `78d1f61`, release run [`49346902920`](https://github.com/ginjeira/MLib/actions/runs/49346902920)); device validation pending \
**Decision:** Crossfade now adapts locally to the **outgoing and incoming track envelopes**. A pure shared **`EnvelopeMeter`** (50 ms RMS windows, bounded head/tail capture) computes head/tail silence, head attack, tail fade and body RMS/duration from decoded PCM. It is piggybacked into `AndroidLoudnessAnalyzer`'s existing decode pass through `LoudnessAnalysis.envelope`, so there is **no extra decode**; the meter stays pure/shared and platform-usable. Envelopes are persisted locally in SQLite **schema 20** table **`crossfade_envelopes`**, keyed by `track_id`, with `file_key`, `source_size`, `source_mtime`, `analysis_version`, `analyzed_at` and the envelope fields (`head_silence_ms`, `head_attack_ms`, `tail_silence_ms`, `tail_fade_ms`, `body_rms_dbfs`, `duration_ms`). The table is **local-only** (not synced, exported or CloudSync), is created additively with an idempotent `onOpen` repair (missing columns added, empty/duplicate keys deleted, unique/key/version indexes ensured; a keyless cache table is rebuilt as local recomputable data). Freshness is revalidated by `analysis_version`, optional `file_key`, and source size/mtime; stale or mismatched records are reanalyzed. Background on-demand envelope analysis runs on **IO** with the shared loudness mutex and in-flight unification in **MEASURED** mode (one decode saves both loudness and envelope; bulk loudness saves link envelopes), while **non-MEASURED** analysis uses a separate path. The in-memory cache is bounded with metadata/TTL revalidation and invalidation when track files change; no main-thread DB/decode work and no blocking of playback is introduced. The adaptive policy leaves crossfade **off at 0**, treats the configured duration as the base/maximum target, uses a minimum overlap of `min(base, 1 s)`, shortens the overlap over outgoing tail silence/fade cues, protects an incoming head-silence lower bound, applies a **+10% bias** when a **>=8 LU** loudness mismatch is available (the policy accepts optional LUFS; production passes null when not cheaply available), quantizes to **50 ms**, and falls back to the **fixed overlap** when no summaries exist. `PlaybackQueue` recomputes and reschedules **before the fade begins** when a cached envelope arrives, requests the current and next envelopes, and preserves all existing gates/cancellation, repeat-one, external radio/podcast exclusion, `startKey`, the **CF-01 unresolved-gain gate**, equal-power curve, metadata and Android Auto contracts. The localized Settings crossfade dialog hint explains adaptive local analysis, the configured maximum and the fixed fallback in **EN/PT**. \
**Rationale:** Real tracks vary widely in leading silence, quiet attacks, trailing silence and natural fades; a fixed overlap can start too early over a fade or create a gap over trailing silence. Computing a tiny envelope in the existing loudness decode pass and caching it locally delivers adaptive transitions without extra decoding, cloud dependencies or main-thread stalls, while keeping the configured crossfade value as an upper bound and a safe fixed fallback. \
**Explicit exclusions / residuals:** No gain double-normalization is introduced and the **CF-01 unresolved-gain gate** remains in force; the equal-power curve, queue/session metadata, notification badge/countdown and Android Auto contracts are unchanged. External radio and podcasts never crossfade; repeat-one/seek/pause/stop/skip/queue edits and settings changes still cancel/reschedule as before. Envelopes are **local-only** (no sync/export/CloudSync), the cache is bounded and revalidated on file changes, and analysis never blocks playback. Verification: **1082 desktop tests, 0 failures**; Android build/lint pending CI; device validation pending.

## D-040 — Local description-based Smart DJ

**Status:** Accepted — implemented in 0.1.91 (in preparation); Android build/lint pending CI; device validation pending \
**Decision:** MLib adds a local description-based **Smart DJ** built on a pure, shared, deterministic **`SmartMix`** parser/search/mix engine. It understands **PT-PT, PT-BR and English** descriptions with Unicode and accent normalization, including years and decades, genre aliases (accent/Unicode normalized), a lexicon of moods/activities/intents (calm, energetic, happy, sad, romantic, aggressive, focus, party, workout, sleep, drive, rainy, night, morning and others), minimum/maximum duration, offline-only and liked/favourites filters, keywords, and artist/album matching. Scoped negations support `sem`, `without` and English `no` with lookahead, including excluded genres, intents, keywords, years and decades, and avoid false negations such as `no verão`. Album genre/year fallback is provided through `TrackFacets`. Ranking is local and deterministic using genre/energy heuristics, keyword/artist/album/source matches and small liked/availability tie-breaks with a stable order. **Hard filters and negations are never relaxed**; keywords are relaxed **only** as a fallback (`RELAXED_KEYWORDS`) while the other filters remain enforced. The deterministic mix applies a per-artist cap and supports a `hideDuplicates` option; only playable `inLibrary` tracks (`local || available`) are eligible. The full-screen Smart DJ UI is shared Compose for Android and desktop: debounced off-main search with explicit loading/error/stale-result gating, localized example queries, parsed filter chips and intent labels, relaxed/empty/no-play/no-match states, and a result list whose rows and actions all use the same mix list. **Play ordered** starts a transient ordered queue regardless of the saved playback mode; **shuffle** uses a deterministic seeded transient shuffle; clicking a row starts the same list at that index without altering the saved order/shuffle mode. **Save as playlist** validates the name, enforces length/entry limits, uses an app-scoped mutex with dedup against an identical name/description/track set, and shows localized notices. Entry points are provided from `SearchScreen` and the Music section DJ chip; navigation/back resets the screen and coexists with radio history, the full player and sheets. The in-app manual music/privacy note is updated in EN/PT with normalized string parity. \
**Rationale:** Users can describe a mix in natural language without cloud services, embeddings, BPM analysis, playback history or date-based inference. A pure shared deterministic rules engine keeps results predictable and testable across Android and desktop, while scoped negation, hard-filter preservation and explicit keyword fallback avoid surprising relaxations. Transient playback and deterministic shuffle make ad-hoc mixes safe to start without overwriting saved playback preferences, and saving produces an ordinary local playlist. \
**Explicit exclusions / residuals:** Smart DJ introduces **no schema change** (SQLite schema remains **20**), no database/cloud/sync state, no embeddings, no BPM analysis, no playback-history data and no date misuse; it is a local pure heuristic and does not claim semantic understanding. Saved DJ mixes are ordinary playlists (the query is stored as the description) and follow normal playlist sync/export rules; the live query, parsed filters and transient queue state are session-local and not synced. Heuristic rankings depend on available metadata and degrade neutrally when metadata is missing. Verification: **1120 desktop tests, 0 failures**; Android build/lint pending CI; device validation pending.
