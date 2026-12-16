# MLib project documentation

This directory contains the product specification, architecture, source-project feature matrix, MCat integration assessment, decisions, roadmap and implementation records.

**Release status:** 0.2.6 is in preparation (versionCode 2006; 121 suites / 1641 desktop tests and 7 suites / 52 server tests, 0 failures; Android local compile/assemble/lint passed; device/Android Auto validation pending). 0.2.5 is the latest published release (published 16-12-2026; versionCode 2005; tag v0.2.5 annotated object 65cb1c59a37b7c056a937c32c657950b1fd3db95, release commit a5379ffa6e8af179ddb608be45ada20037cbb926, release run 49893169941, https://github.com/ginjeira/MLib/releases/tag/v0.2.5; 121 suites / 1638 desktop tests and 7 suites / 52 server tests, 0 failures; Android local compile/assemble/lint passed and CI release succeeded; device/Android Auto validation pending). 0.2.4 was published 16-12-2026 (tag v0.2.4 annotated a1d8fbcc, release commit 1d5d0a6, release run 49839575756, https://github.com/ginjeira/MLib/releases/tag/v0.2.4; versionCode 2004; 121 suites / 1631 desktop tests and 7 suites / 52 server tests, 0 failures; Android local compile/assemble/lint passed and CI release succeeded; device/Android Auto validation pending). 0.2.3 was published 16-12-2026 (tag v0.2.3 on/after 57e2be7, release run 49821290198, https://github.com/ginjeira/MLib/releases/tag/v0.2.3; versionCode 2003; 121 suites / 1630 desktop tests, 0 failures). 0.2.2 was published 16-12-2026 (tag v0.2.2 on/after a70e5f2, release run 49801790085, https://github.com/ginjeira/MLib/releases/tag/v0.2.2; versionCode 2002; 121 suites / 1622 desktop tests, 0 failures). 0.2.1 was published 16-12-2026 (tag v0.2.1 on/after b4cd7d7, release run 49690886903, https://github.com/ginjeira/MLib/releases/tag/v0.2.1; versionCode 2001; 1570 desktop tests, 0 failures). 0.2.0 was published 14-12-2026 (tag v0.2.0 on/after a06c1cc, release run 49677937304; versionCode 2000; 1539 desktop tests, 0 failures). Device/Android Auto acceptance for 0.2.6, 0.2.5, 0.2.4, 0.2.3, 0.2.2, 0.2.1 and 0.2.0 remains pending.

**Device validation:** 0.2.6 — in preparation, device validation pending (121 suites / 1641 desktop tests, 0 failures (+3); server unchanged 7 suites / 52 tests, 0 failures; Android local compileDebugKotlin/assembleDebug/lintDebug passed; physical device/Android Auto validation pending). 0.2.5 — published and tested, device validation pending (published 16-12-2026; 121 suites / 1638 desktop tests, 0 failures; server 7 suites / 52 tests, 0 failures; Android local compileDebugKotlin/assembleDebug/lintDebug passed; CI build/publish succeeded in run 49893169941; physical device/Android Auto validation pending). 0.2.4 — published and tested, device validation pending (121 suites / 1631 desktop tests, 0 failures; server 7 suites / 52 tests, 0 failures; Android local compileDebugKotlin/assembleDebug/lintDebug passed; CI build/publish succeeded in run 49839575756; physical device/Android Auto validation pending). 0.2.3 — published and tested, device validation pending (121 suites / 1630 desktop tests, 0 failures; Android local compileDebugKotlin/assembleDebug/lintDebug passed with /opt/android-sdk and env flags; CI build/publish succeeded; physical device/Android Auto/Media Session/keys validation pending). 0.2.2 — published and tested, device validation pending (121 suites / 1622 desktop tests, 0 failures; Android CI build/lint and APK release passed; device/Android Auto validation pending). 0.2.1 — published and tested, device validation pending (1570 desktop tests, 0 failures). 0.2.0 — published and tested, device validation pending (1539 desktop tests, 0 failures). 0.1.99 — published and tested (1456 desktop tests, 0 failures); device validation pending.

| Version | Release status | Validation status |
| --- | --- | --- |
| 0.2.6 | In preparation (versionCode 2006) | Tested — 121 suites / 1641 desktop tests, 0 failures (+3); server unchanged 7 suites / 52 tests, 0 failures; Android local compile/assemble/lint passed; device/Android Auto validation pending |
| 0.2.5 | Published 16-12-2026 (versionCode 2005; tag v0.2.5 annotated object 65cb1c59a37b7c056a937c32c657950b1fd3db95, release commit a5379ffa6e8af179ddb608be45ada20037cbb926, release run 49893169941, https://github.com/ginjeira/MLib/releases/tag/v0.2.5) | Published and tested — 121 suites / 1638 desktop tests, 0 failures; server 7 suites / 52 tests, 0 failures; Android local compile/assemble/lint passed and CI build/publish succeeded; device/Android Auto validation pending |
| 0.2.4 | Published 16-12-2026 (tag v0.2.4 annotated a1d8fbcc, release commit 1d5d0a6, release run 49839575756, https://github.com/ginjeira/MLib/releases/tag/v0.2.4; versionCode 2004) | Published and tested — 121 suites / 1631 desktop tests, 0 failures; server 7 suites / 52 tests, 0 failures; Android local compile/assemble/lint passed and CI build/publish succeeded; device/Android Auto validation pending |
| 0.2.3 | Published 16-12-2026 (tag v0.2.3 on/after 57e2be7, release run 49821290198; versionCode 2003) | Published and tested — 121 suites / 1630 desktop tests, 0 failures; Android local compile/assemble/lint passed and CI build/publish succeeded; physical device/Android Auto/Media Session/keys validation pending |
| 0.2.2 | Published 16-12-2026 (tag v0.2.2 on/after a70e5f2, release run 49801790085; versionCode 2002) | Published and tested — 121 suites / 1622 desktop tests, 0 failures; Android CI build/lint and APK release passed; device/Android Auto validation pending |
| 0.2.1 | Published 16-12-2026 (tag v0.2.1 on/after b4cd7d7, release run 49690886903; versionCode 2001) | Published and tested — 1570 desktop tests, 0 failures; device/Android Auto validation pending |
| 0.2.0 | Published 14-12-2026 (tag v0.2.0 on/after a06c1cc, release run 49677937304; versionCode 2000) | Published and tested — 1539 desktop tests, 0 failures; device/Android Auto validation pending |
| 0.1.99 | Published 14-12-2026 (tag v0.1.99 on 12fa65c, release run 49586342573) | Published and tested — 1456 desktop tests, 0 failures; device/Android Auto validation pending |

| Document | Purpose |
| --- | --- |
| [Product specification](PRODUCT-SPEC.md) | Agreed scope, core user workflows and platform sequence |
| [Architecture](ARCHITECTURE.md) | Target architecture and technical boundaries |
| [Source-project feature matrix](SOURCE-FEATURE-MATRIX.md) | Functional contribution of Spotygram, MCat and MCat Player |
| [MCat integration assessment](MCAT-INTEGRATION.md) | Inspected MCat API, Telegram delivery and integration constraints |
| [Decisions](DECISIONS.md) | Accepted decisions and open questions |
| [Roadmap](ROADMAP.md) | Phased implementation and acceptance criteria |
| [Podcasts plan](PODCASTS-PLAN.md) | Phase 0 published in 0.1.74 (feed import/subscriptions/playback/progress); Phase 1 complete in 0.1.76 (Discover top charts/search + AA 3-tab/browse/play + auto-played), with Discover hotfixes through 0.1.85 (PT chart host fallback + `notícias` fallback term); Phase 2 pending |
| [News/traffic plan](NEWS-TRAFFIC-PLAN.md) | Proposed/backlog RDS-TA-like automatic news/traffic interruption for IP radio; not implemented |
| [Implementation audit](IMPLEMENTATION-AUDIT.md) | Current source state, identity changes and validation evidence |
| [Crossfade and normalization audit](CROSSFADE-NORMALIZATION-AUDIT.md) | Crossfade gain/timing findings, P0 status, P1 track-level loudness status and remaining album/device validation |
| [Loudness normalization](LOUDNESS-NORMALIZATION.md) | 0.2.0 normalization architecture plus 0.2.1 Mix beat analysis, gapless timeline and phase-lock: measurement, unified DSP/EQ/true-peak limiter, ReplayGain/fallback policy, retries, cache, CTA-2075 disabled and limitations |
| [Audio gaps](AUDIO-GAPS.md) | Current audio state, open product gaps (gapless, custom EQ, per-surface EQ) and evidence |
| [Audio quality plan](AUDIO-QUALITY-PLAN.md) | Equalizer presets, normalization/ReplayGain, measured loudness, crossfade implementation detail, custom EQ MVP implemented and per-surface backlog |
| [Crossfade visibility](CROSSFADE-VISIBILITY.md) | Crossfade UI state, per-surface presentation and configuration |
| [Device validation](DEVICE-VALIDATION.md) | Pending 0.2.6/0.2.5/0.2.4/0.2.3 device/Android Auto acceptance checklist and status (0.2.6 in preparation; 0.2.5 published 16-12-2026; 0.2.4 published 16-12-2026; 0.2.3 published 16-12-2026; 0.2.2 published 16-12-2026; device acceptance still pending) |
| [Independent identity](INDEPENDENT-IDENTITY.md) | Separate installation, storage, signing and release identity |
| [Persistence and sync](PERSISTENCE-AND-SYNC.md) | Local schema, CloudSync protocol and recovery-key model |
| [MCat Player port status](MCAT-PLAYER-PORT-STATUS.md) | Current parity matrix, remaining port work and release impact |
| [Web programme waves](WEB-WAVES.md) | MLib Web reference/tracking document: programme decisions, wave states, boundaries and parity governance |
| [Web wave 1 audit](web/wave-1-audit.md) | Static evaluation of MCat-Player capabilities vs MLib, classifications and questions for Wave 2 |
| [Web wave 2 spec](web/wave-2-spec.md) | Proposed Wave 2 specifications/decisions for manual mix, next quick mix, cue state, mix-queue blend and Web scope |
| [Web wave 3 impl](web/wave-3-impl.md) | Wave 3 kickoff/implementation record: Kotlin shared and Android wiring for MIX-01..04 |
| [Product and UX proposal](PRODUCT-UX-PROPOSAL.md) | What to keep/change/reject, new features and Spotify-inspired UI direction |
| [Playlist tree plan](PLAYLIST-TREE-PLAN.md) | Proposed nested playlist folders, recursive playback and Android Auto semantics |
| [Metadata bulk update](METADATA-BULK-UPDATE.md) | Metadata provenance, locks, M1 local fill and M2 online lookup |
| [Execution roadmap by waves](../../roadmap.md) | Ordered implementation plan for Android |
| [Waves closure](WAVES-CLOSURE.md) | What is admissible to close now and what stays open |
| [Independent audit remediation](INDEPENDENT-AUDIT-REMEDIATION.md) | Audit findings, source fixes and remaining validation |
| [Telegram and MCat onboarding](TELEGRAM-ONBOARDING.md) | Proposed guided setup reusing the local TDLib session |

The product specification and feature matrix define the functional target. The implementation audit and CI records define what is actually implemented and validated. A planned feature must not be described as complete until its acceptance criteria have evidence.

MLib is an independent product. Spotygram is the third-party technical starting point; MCat is the acquisition service; MCat Player is a functional reference only. They remain distinct systems.
