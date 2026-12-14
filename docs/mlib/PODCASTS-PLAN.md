# MLib — Podcasts plan

**Date:** 12-12-2026
**Status:** Phase 0 published in 0.1.74; Phase 1 complete in 0.1.76 with Discover hotfixes in 0.1.77 (fallback/retry), 0.1.78 (region by locale) and 0.1.79 (PT same-country fallback), a 0.1.80 region default from the device/system locale, a 0.1.81 hotfix adding a persisted custom subscription order (schema 18) and fixing Podcasts Definições, and a 0.1.85 hotfix for the PT chart host fallback and `notícias` fallback term; Phase 2 pending

This document records the approved direction for adding Podcasts to MLib (LMGL point 13, Lote 5b), with the Phase 0 and Phase 1 implementation status summarized below. It remains the reference for the approved decisions and later phases; a feature described here must not be described as implemented until its acceptance criteria have evidence.

## Implementation status (Phase 0 and Phase 1)

### Phase 0 — published in 0.1.74 (12-12-2026)

- **Implemented:** RSS/Atom/iTunes feed parser with secure XML (DTD/external entities disabled, 5 MiB/500-episode caps); conditional GET (`ETag`/`Last-Modified`); additive SQLite schema 17 (`podcast_shows`/`podcast_episodes`); local-only subscriptions, show/episode storage and progress; phone Podcasts with Continue/Subscriptions/Add feed/Settings; on-demand episode playback (`isLive=false`) with seek/resume, 5 s progress persistence, 95% played, and mini/full player. HTTPS audio only, with a clear error for HTTP-only enclosures.
- **Verification:** 897 desktop tests, 0 failures; live RSS smoke test passed (Planet Money, 355 episodes, HTTPS audio). Published in 0.1.74; device/Android Auto validation pending.

### Phase 1 — complete in 0.1.76 (12-12-2026)

- **Discover:** keyless iTunes Search API on the phone (`itunes.apple.com/search`), carrying query terms only, with caching, rate limiting and “Data from Apple Podcasts” attribution; subscribing from a result resolves the public feed URL, and Add feed remains available.
- **Top charts and categories:** Discover now opens with the Apple Top Podcasts chart for the device region plus category shortcuts (Notícias/Comédia/Tecnologia/Desporto/Cultura/História/Ciência/Portugal), using keyless batch lookups that are cached, rate-limited and attributed; free-text search stays available.
- **Region (0.1.78–0.1.80):** the Discover region defaults from the **device/system locale** (`Platform.deviceLocale`) — independent of the app UI language and with no location permission — so a Portuguese phone opens **Portugal** regardless of the app language; the user can switch with **PT/BR/US/GB** region chips or the **“Telemóvel/Automático”** option, which clears the manual preference and follows the device again. Both the Top chart and category searches run against the selected country storefront. The **selected region is persisted per user** (key `podcast_region`) so it survives an app restart, while the device locale remains the default until a manual choice is made. **Portugal is a region, not a text keyword**, so it is no longer sent as a search term. When the PT/selected chart fails or returns no entries, the fallback performs a **same-country search in the selected store** (for PT, the PT store) rather than the US chart; **the US is used only as the last-resort default for a locale without a country, or when explicitly selected**, and the PT fallback remains same-country and never US. No US fallback is cached.
- **Android Auto:** the root now mirrors the phone's three sections as **Música/Rádio/Podcasts**; Home (“Para si”) and Library (“Biblioteca”) moved under Música, and Podcasts is the third root tab. Podcast browse exposes Continue/Subscriptions/Recent plus show → episode lists, and single episodes play on demand with `MEDIA_TYPE_PODCAST_EPISODE`.
- **Played and Continue:** episodes are auto-marked played at 95%; the Android Auto resumption/native podcast path now also starts the podcast progress watcher (phone and normal AA already did), so resumed episodes are saved/marked and leave Continue; manual mark/unmark remains.
- **Last-kind and resume:** podcast playback records `LastMediaKind.PODCAST`; the restored music queue is only applied when the last kind was MUSIC; when the last kind was radio or podcast, `onPlaybackResumption` rebuilds the corresponding radio/podcast playback instead of restoring stale music.
- **Verification:** 938 desktop tests, 0 failures. Phase 1 is complete in 0.1.76; device/Android Auto validation pending.

**0.1.77 note (12-12-2026):** if the device-region Top Podcasts chart fails or returns no entries, Discover now falls back to the **US** chart; only successful results are cached (failures are not), and the error/empty states offer **Retry**. Free-text search and **Add feed** behaviour is unchanged. This is a Phase 1 hotfix, not a new phase (942 desktop tests, 0 failures; device validation pending). This US-only fallback was revised in 0.1.79 so a Portuguese locale falls back within the PT store instead.

**0.1.79 note (12-12-2026):** the Portuguese fallback is now a **same-country search in the PT store** (`term=podcast&country=PT`) when the PT chart fails or is empty; the PT fallback never uses the US chart, and the US is only the last-resort default for locales without a country or when explicitly selected, with no US fallback cached. The **selected region is persisted per user** (key `podcast_region`), Portuguese app locales default to **Portugal (PT)**, and the PT/BR/US/GB region chips remain. This is a Phase 1 hotfix (949 desktop tests, 0 failures; device validation pending).

**0.1.80 note (12-12-2026):** the region default now comes from the **device/system locale** (`Platform.deviceLocale`) instead of the app UI language, without any location permission, so a Portuguese phone opens **Portugal** even with a different app language. A **“Telemóvel/Automático”** option clears the manual preference and follows the device again, alongside PT/BR/US/GB, and a manual override is **persisted per user** (key `podcast_region`) across restarts. The Portuguese Top stays Portuguese and the PT fallback remains a same-country search in the PT store (the PT fallback is never US; the US is only the last-resort default for locales without a country or when explicitly selected). This is a Phase 1 hotfix (949 desktop tests, 0 failures; device validation pending).

**0.1.85 note (14-12-2026):** the Portuguese Discover regression is fixed. The Top chart now tries the chart hosts **in order** — `rss.applemarketingtools.com` first, then `rss.marketingtools.apple.com` — and keeps the **first non-empty chart**; a host that fails or returns an invalid/empty chart is **not** used for the iTunes lookup. When no host yields a chart, the fallback is a **same-country search** with `notícias` for **PT/BR** and `podcast` for other countries, and it still **never uses the US chart**. Selecting **Portugal** (or **Telemóvel/Automático** on a PT device) restores Portuguese store content. This is a Phase 1 hotfix (976 desktop tests, 0 failures; device validation pending).

**0.1.81 note (12-12-2026):** subscriptions now have a **persisted custom order**. SQLite **schema 18** adds `podcast_shows.sort_order` through an idempotent additive migration; `PodcastStore.shows()` orders by `sort_order, title`, `PodcastStore.reorderShows(ids)` rewrites contiguous positions (ignoring unknown/not-subscribed IDs and keeping omitted shows in relative order at the end), and `PodcastRepository.reorderShows` reloads the flow. The Subscriptions tab gains a **Reorder mode with up/down arrows** (no drag), brand-new subscriptions append at `MAX(sort_order)+1`, and refresh/rename preserve the stored order. **Android Auto** lists shows in the same stored order; there is **no reorder UI in the car**. The Podcasts **Definições** entry in the section menu now opens the **global Settings sheet** instead of the empty `podcastTab=3`. This is a Phase 1 hotfix (955 desktop tests, 0 failures; device validation pending). Radio cache is not part of this change.

### Residuals (not in Phase 1)

- **Android Auto podcast queue:** playback/next is single-episode (no multi-episode podcast queue yet).
- **No Android Auto podcast search** in v1.
- **iTunes:** external keyless dependency subject to Apple's ToS and rate limits.
- **Phase 2 and device validation:** downloads/OPML/sync remain pending, as does device/Android Auto validation.

## Goals

- Add **audio-only** podcasts as a first-class surface on **Android**, reusing the existing playback, queue, equalizer, sleep-timer and Android Auto infrastructure instead of a second player.
- Let a user **subscribe** to publisher RSS/Atom feeds, browse shows and episodes, and play episodes on demand with seek/resume and progress.
- Provide **keyless discovery** through the iTunes Search API plus direct **feed URL** entry.
- Keep subscriptions and progress **local-only** in v1, with a clean path to full sync later.
- Enable the **Podcasts** section that the UI already shows as disabled ("Em breve").
- Keep the product **Android-first**; desktop playback is unsupported, while desktop browsing/import may remain.

## Non-goals (v1)

- No video podcasts; no video playback or video enclosures.
- No downloads/offline (phase 2).
- No cloud sync, CloudSync protocol change or cross-device progress (later phase).
- No Podcast Index integration (later; optional, user-provided key).
- No OPML import/export (later phase).
- No Android Auto podcast search.
- No paid or keyed services, no scraping, no analytics/advertising.
- No desktop podcast playback (browsing/import may remain).
- No per-episode transcripts/chapters (later phase).

## Product scope and UI

### Enabling the section

The first-level section selector already lists **Música / Rádio / Podcasts** with Podcasts disabled ("Em breve"). This plan enables it. The section keeps the existing first-level shell and global player dock; Podcasts only adds its own destinations and screens.

### Phone tabs and screens

Podcasts is a phone section with up to **four** bottom-nav destinations (same limit pattern as the other sections):

1. **Continue / Start** — the default landing surface: in-progress episodes, next-up, and recently played shows.
2. **Subscriptions** — subscribed shows, ordered by recency, with manual refresh.
3. **Discover / Search** — iTunes Search API discovery plus "add by feed URL".
4. **Downloads** — *phase 2 only*; the destination is absent or disabled in v1.

Additional screens:

- **Show page** — artwork, title, publisher, description, subscribe/unsubscribe, episode list (newest first), manual refresh, per-show playback speed.
- **Episode list** — title, date, duration, played/progress state, download state (phase 2).
- **Add feed** — paste/enter an RSS/Atom URL, validate over HTTPS and confirm the detected show before subscribing.
- **Episode player** — full player reusing the existing playback UI: seek, resume, skip ±15/30 s, speed, sleep timer, mark played. No live-stream behaviour.

## Sources

- **RSS/Atom publisher feeds are the source of truth** for shows and episodes. Subscriptions point at feed URLs; the app parses the feed directly.
- **iTunes Search API** (keyless) is used for **discovery/search**: finding show names and already-public feed URLs. It is not bundled with any API key.
- **Later: Podcast Index** as an optional second discovery source, enabled only with a **user-provided key**. Not in v1.
- **Later: OPML** import/export of subscriptions.
- **No scraping** of web pages or directories.

The long-term discovery direction is **both iTunes and Podcast Index**, with Podcast Index optional and key-gated.

## Data model and schema

Podcasts get their own additive tables rather than forcing episodes into `tracks`. The current library schema is **16**; Podcasts add **schema 17** (additive migration, no destructive rewrite). Episode data needs search, sort and per-episode progress, which the `tracks` model does not represent cleanly.

### Tables (or equivalent)

- **`podcast_shows`**
  - `id` — stable show ID derived from the feed URL.
  - `feed_url`, `title`, `author`/`publisher`, `description`, `image_url`, `link`, `language`, `explicit`, `last_fetched_at`, `etag`, `last_modified`, `subscribed`, `date_added`.
- **`podcast_episodes`**
  - `id` — stable episode ID (see below).
  - `show_id` — foreign key to `podcast_shows`.
  - `guid`, `title`, `description` (sanitized), `pub_date`, `duration`, `enclosure_url`, `enclosure_type`, `enclosure_length`, `image_url`, `season`, `episode`, `played`, `position`, `duration_played`, `download_state` (phase 2).
  - Unique key on `(show_id, guid)` where a GUID exists.
- **`podcast_progress`** (or equivalent columns on `podcast_episodes` for v1)
  - `episode_id`, `position_ms`, `duration_ms`, `played`, `updated_at`.
  - Progress may live in a dedicated `podcast_progress` table to keep playback state separate from feed metadata and to leave room for later sync.

### Stable IDs

- **Episode ID:** `feed URL + GUID` when the feed provides a GUID.
- **Fallback:** a hash of the **enclosure URL** when no GUID exists.
- Show IDs derive from the normalized feed URL so re-subscribing does not duplicate a show.

### Media namespace

Podcast media items use a distinct **`podcast:`** namespace (e.g. `podcast:<showId>:<episodeId>`), separate from `spotygram://` (Telegram) and `radio:` (Radio). This keeps routing, restore and Android Auto IDs unambiguous.

### Limits and locality

- Feeds are capped by size and entry count (see pipeline).
- Subscriptions and progress are **local-only** in v1; no sync payload is written.
- No episode is stored in `tracks`; podcasts never enter the music queue or library totals.

## Feed pipeline

- **Secure XML parsing:** DTD processing and external entity resolution are **disabled** to block XXE and entity-expansion ("billion laughs") attacks. Parsing is bounded and fails safe.
- **Size and entry caps:** enforce a maximum response size and a maximum number of entries per feed; drop excess entries deterministically.
- **Formats:** support **RSS 2.0**, **Atom** and the **iTunes namespace** extensions.
- **Enclosures:** read `<enclosure>` and `media:content`; accept **HTTPS-first** audio enclosures only.
- **Field parsing:** duration (`itunes:duration`, `media:content` duration, or numeric), publication date (RFC 822/RFC 3339), images (`itunes:image`, `image`, Atom `logo`/`icon`) and show/episode descriptions.
- **Conditional GET:** send and honour `ETag` and `Last-Modified`; skip parsing when unchanged.
- **Refresh policy:** **6 h TTL** for subscribed shows, plus **manual refresh** in the show page and subscriptions list.
- **Backoff:** exponential backoff on repeated failures; never tight-loop a broken host.
- **Malformed feeds:** isolated and surfaced as a clear error; a malformed feed must not crash the app or corrupt stored shows.
- **Sanitized descriptions:** strip/neutralize HTML and script content before displaying; plain text only in the episode list, limited rich text on the show page if needed.

## Playback

- Episodes play **on demand** as **external** media with **`isLive=false`** so seek, pause and resume are available (unlike Radio).
- **Seek and resume:** restore position per episode; resume where the user left off.
- **Progress persistence:** write progress locally during playback and on pause/stop/seek.
- **Mark played:** automatically mark played at roughly **95%** completion, with a manual mark/unmark.
- **Skip:** ±15 s and ±30 s forward/back.
- **Speed:** playback speed **per show**, with a **global default**.
- **Sleep timer:** reuse the existing sleep-timer behaviour.
- **Queue by show:** queue episodes within a show; podcasts do not mix into the music queue.
- **Android-only:** playback surface is Android; desktop is disabled, matching Radio.

## Phone vs Android Auto

### Phone

The phone app has **three first-level sections** — **Música, Rádio, Podcasts** — and each section has **up to four bottom-nav destinations**. Podcasts uses Continue/Start, Subscriptions, Discover/Search and (phase 2) Downloads.

### Android Auto today

Android Auto currently exposes **three root tabs**:

- **Home** ("Para si") — recommendations.
- **Library** ("Biblioteca") — the music library browse tree.
- **Radio** ("Rádio") — radio favourites/recents.

**Decision (12-12-2026):** The Android Auto root will mirror the phone's three first-level sections: **Música / Rádio / Podcasts**.

- **Home** ("Para si") and **Library** ("Biblioteca") become children of **Música** (e.g. Música → Para si, Biblioteca, Playlists/Álbuns/Artistas).
- **Podcasts** is the **third** root tab, not the fourth; the fourth Android Auto slot remains free.
- The current **Radio** tab/children stay unchanged.

### Mapping

| Phone section | Phone destinations (≤ 4) | Android Auto root tab | Note |
| --- | --- | --- | --- |
| Música | Home, Biblioteca, Pesquisa/Explorar, Definições | **Música** | AA Música contains Para si + Biblioteca (and the music browse children); phones have 3 top-level sections, while each section has up to 4 bottom-nav destinations. |
| Rádio | Explorar, Favoritas, Recentes, Personalizadas | **Rádio** | Live/not-seekable; favourites/recents unchanged. |
| Podcasts | Continue/Start, Subscriptions, Discover/Search, Downloads (phase 2) | **Podcasts** (3rd root tab) | No AA podcast search in v1; the 4th AA slot remains free. |

### Android Auto podcast children

These children live under the **Podcasts** third root tab:

- **Continue** — in-progress / next-up episodes.
- **Subscriptions** — subscribed shows.
- **Recent / New episodes** — recently published or recently played.
- **Show and episode browse** — show → episode lists.
- Episode media items use **`MEDIA_TYPE_PODCAST_EPISODE`**.
- Seek and speed **commands** are exposed for on-demand episodes.
- **No Android Auto podcast search in v1.**

## Downloads and offline (phase 2)

Deferred to phase 2. When implemented:

- A **generic HTTPS downloader** (audio enclosures only).
- **Queue, progress, retry** and **Wi-Fi-only** option.
- **Storage caps** and per-episode/delete controls.
- **Local playback** of downloaded episodes using the same progress/resume model.

## Sync

- **v1 is local-only** for subscriptions and progress; nothing is uploaded.
- Later, **full sync** of subscriptions **and** progress via a **new CloudSync protocol version** (not a silent change to the existing wire format).

## Privacy and third-party

- **iTunes Search API** is an external, **keyless** dependency used only for discovery/search; it carries the search terms, no account, library contents, file paths or device identifiers.
- **RSS/Atom feeds** are fetched directly from publishers.
- **No API keys bundled** in the app for v1; Podcast Index is later and optional with a **user-provided key**.
- **No analytics or advertising SDK** is added.
- Document the iTunes Search API and any later Podcast Index usage in **`docs/third-party.md`** when implemented.

## Testing

- **Parser fixtures:** RSS 2.0, Atom and iTunes-namespace feeds; duration variants; enclosure and `media:content`; images/dates; malformed feeds; **XXE and billion-laughs** payloads rejected.
- **Stores/repository:** show/episode/progress persistence, dedupe on re-fetch, ID stability (GUID and enclosure-hash fallback).
- **Conditional GET and dedupe:** `ETag`/`Last-Modified` short-circuits; no duplicate episodes on refresh.
- **Progress and resume:** position persistence, resume, 95% played rule.
- **Android Auto nodes and media IDs:** three-tab root aligned with the phone (Música/Rádio/Podcasts), podcast children, `MEDIA_TYPE_PODCAST_EPISODE`, seek/speed commands, no AA search.
- **Formatting and accessibility:** duration/date formatting, PT/EN strings, accessible labels for controls.

## Phases and acceptance criteria

### Phase 0 — MVP

Domain model + SQLite schema 17 + feed parser + feed import + subscriptions + episode playback + progress + **phone UI**.

Acceptance:
- A valid RSS/Atom feed subscribes, stores a show and its episodes (schema 17).
- Episodes play on demand with seek, resume and persisted progress; ~95% marks played.
- Malformed/XXE/oversized feeds fail safely.
- Phone Continue/Start, Subscriptions and show/episode screens work; Podcasts section is enabled.
- No sync, no downloads, no video.

### Phase 1 — Discovery and Android Auto

iTunes discovery/search, show pages with artwork, **Android Auto root aligned with the phone: Música/Rádio/Podcasts (Podcasts 3rd tab)**, continue-listening.

Acceptance:
- Keyless iTunes search finds shows and subscribes to their feed URLs.
- Show pages render artwork and episode lists.
- Android Auto shows Podcasts as the third root tab under the Música/Rádio/Podcasts root, with Continue/Subscriptions/Recent and episode playback using `MEDIA_TYPE_PODCAST_EPISODE` and seek/speed commands; no AA search.
- Continue-listening reflects local progress.

### Phase 2 — Offline, OPML, richer playback, sync

Downloads/offline, OPML, per-show speed polish, chapters/transcripts, **full sync** (new CloudSync protocol version).

Acceptance:
- HTTPS episode downloads work with queue/progress/retry/Wi-Fi-only/storage caps/delete and local playback.
- OPML import/export round-trips subscriptions.
- Chapters/transcripts display when a feed provides them.
- Subscriptions and progress sync across devices through a versioned CloudSync protocol.

## Risks and open points

- **HTTP-only enclosures:** rejected by default with a clear "not supported" error; revisit if real-world coverage is poor.
- **Feed variability:** RSS/Atom dialects, missing GUIDs, odd durations and non-standard namespaces will vary widely; fixtures must cover real feeds.
- **External progress plumbing:** reusing the external/on-demand playback path (as Radio does) needs careful progress/seek handling so podcast state never overwrites the music queue.
- **Android Auto command limits:** seek/speed availability depends on host capabilities; the AA root stays at three tabs (Música/Rádio/Podcasts); the fourth slot stays free.
- **Desktop parity:** Podcast playback stays Android-only; desktop browsing/import may remain, with playback unsupported.
- **Sync migration:** adding a new CloudSync protocol version must not break existing music/library sync.

## References

Relevant existing code and docs that the implementation should reuse or mirror:

- [`RadioStation.kt`](../../shared/src/main/kotlin/app/spotygram/RadioStation.kt) — domain-model pattern separate from `Track`.
- [`RadioStore.kt`](../../shared/src/main/kotlin/app/spotygram/RadioStore.kt) — local favourites/recents persistence pattern.
- [`RadioBrowserClient.kt`](../../shared/src/main/kotlin/app/spotygram/RadioBrowserClient.kt) — HTTP client/transport and directory-search pattern.
- [`RadioTuneIn.kt`](../../shared/src/main/kotlin/app/spotygram/RadioTuneIn.kt) — second-source client with failure handling.
- [`RadioHealth.kt`](../../shared/src/main/kotlin/app/spotygram/RadioHealth.kt) — `RadioProbe` stream health/probe pattern.
- [`RadioLogoResolver.kt`](../../shared/src/main/kotlin/app/spotygram/RadioLogoResolver.kt) — artwork/logo resolution and caching.
- [`PlaybackService.kt`](../../app/src/main/java/app/spotygram/PlaybackService.kt) — MediaSession, Android Auto and external media handling.
- [`AutoLibrary.kt`](../../shared/src/main/kotlin/app/spotygram/AutoLibrary.kt) — Android Auto root tabs and browse tree.
- [`PlaybackQueue.kt`](../../shared/src/main/kotlin/app/spotygram/PlaybackQueue.kt) — queue, restore and external-mode guards.
- [`Library.kt`](../../shared/src/main/kotlin/app/spotygram/Library.kt) — SQLite schema and additive migrations (currently schema 16).
- [`DECISIONS.md`](DECISIONS.md) — D-030 Podcasts.
- [`PERSISTENCE-AND-SYNC.md`](PERSISTENCE-AND-SYNC.md) — local schema and CloudSync protocol.
- `LMGL.md` — local tracker, intentionally not versioned; point 13 and Lote 5b status.
