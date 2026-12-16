# MLib — persistence and multi-device synchronisation

**Status:** persistence and sync source audit completed. Encrypted protocol 6 (caption `mlib-sync/6`) and recovery-key pairing are implemented in source. CI/baseline runs; real two-device acceptance remains pending.

## Decision

MLib remains local-first. Android and desktop keep independent SQLite databases and independent TDLib sessions. Telegram is the remote transport and storage for MLib-owned synchronisation records. No central MLib server, Firebase, Supabase or shared SQLite file is introduced.

The synchronisation channel is not a music source, an MCat destination, or the Spotygram CloudSync channel.

## Local persistence

- The library is stored in the local SQLite database named `library.db`, currently schema version 24.
- Tracks, sources, profiles, playlists and playlist membership are represented in the catalogue.
- Playlists carry `created_at`, `updated_at`, a local `position` used for custom ordering and `mix_enabled` (schema 23, default `false`/Normal). Playlist timestamps and display order are local-first; the custom order is not part of CloudSync. The playlist Mix flag is synced separately and exported as `"mix"`; older playlists without the column/record default to `false` (Normal).
- Tracks carry optional Telegram source provenance `origin_chat`/`origin_message` (schema 24, default `0`; `Track.originChatId`/`originMessageId`), separate from the stored destination `chat`/`message`. They are exported and synchronized as optional additive fields; legacy rows without them default to `0`.
- Playback progress has a local `playback_progress` table.
- Android and desktop maintain independent databases.
- TDLib file identifiers are cleared when a client lifetime changes; durable Telegram message/document references remain in the catalogue.
- Local-only radio sidecar stores (`radio_endpoints_v1` fallback endpoints and `radio_diagnostics_v1` bounded diagnostics), the radio discovery history/wishlist tables (`radio_song_history`, `radio_song_wishlist`), the loudness cache tables (`loudness_tracks`/`loudness_links`/`loudness_albums`), the crossfade envelope cache (`crossfade_envelopes`), the beat/mix analysis cache (`mix_analyses`, schema 22, still local-only, MixAnalysis version 2 from 0.2.1) and the automation tables (`automation_rules`, `automation_meta`) are per-device data: they are not exported (including CSV), not part of CloudSync/`LibrarySync`, and are never sent to Telegram. The loudness normalization settings (mode, **-18 LUFS** default target with -14/-16/-18/-20/-23 options, ceiling, preamp), the mood continuation preference (`mood_continuation_mode`) and the Automix preferences (`automix_enabled`, `automix_max_tempo_percent`) are likewise per-device data: they are not exported (including CSV), not part of CloudSync/`LibrarySync`, and are never sent to Telegram. Since 0.1.98 the prefetch lookahead only reads/warms these existing local caches (`loudness_*`, `crossfade_envelopes`, `mix_analyses`) and adds no schema or sync fields. In 0.1.99 the schema 24 Telegram origin columns are library catalogue fields (not local-only caches); the bot chat preference `music_bot_chat_id` stays device-local and is never synced.
- **0.2.0 (published 14-12-2026) has no schema bump:** the library remains **schema 24** and the CloudSync wire format remains **6** (`mlib-sync/6`); no export/sync record changes are introduced. Loudness analysis now uses **`LOUDNESS_ANALYSIS_VERSION = 2`**: at library open (`Library.onOpen`/`LoudnessStore.deleteStale()`) stale analysis-version rows are cleaned locally and old records are reanalyzed on demand; this is local cache state only (not exported or synced) and does not alter `library.db` structure. Normalization settings, caches, queue state and Android Auto transient mode state remain local-only; there are no new synchronized preferences.
- **0.2.1 (published 16-12-2026) beat sync and gapless timeline:** no schema bump (**schema 24**) and no CloudSync wire-format change (format **6**); no export/sync record changes. `MIX_ANALYSIS_VERSION = 2` invalidates the old 60 s/10 ms grid: stale rows in the local-only `mix_analyses` cache are purged at library open (`createMixAnalysisStorage`/`MixAnalysisStore.deleteStale()`) and stale records are rejected/reanalyzed on demand. The gapless trim timeline (MP3 LAME/Xing/CRC, Ogg Opus pre-skip, MP4 iTunSMPB/HE-AAC core-rate metadata), beat analysis and phase-lock execution are runtime/local analysis state only and introduce no synchronized fields or preferences.
- **0.2.2 (published 16-12-2026) manual mix interactions:** no schema bump (**schema 24**) and no CloudSync wire-format change (format **6**); no export/sync record changes. Read-only next-track cue state, manual mix commands and queue blend are runtime/session state only and introduce no synchronized fields or preferences.
- **Queue persistence and Android Auto transient mode (0.2.0):** the queue preferences (`playback_queue` and `playback_position`) keep the saved phone `shuffle`/`order`/`repeat` keys and persist the transient playback path separately as `path_order`/`path_repeat` (plus the transient path snapshot for random position); snapshot `Saved` carries both `mode` (saved phone mode) and `pathMode` (effective/transient path). Restore uses the saved mode for the next phone session and the path fields only to validate/replace the restored path, so an Android Auto/controller transient ordered/repeat-off/shuffle change never overwrites the saved phone repeat/shuffle preference; a saved queue path produced under transient AA shuffle may still reset to the saved mode on restore. `sourcePlaylistId`/`mix_override` and `path_order`/`path_repeat` remain device-local queue state and are not synced. Controller repeat/shuffle changes are applied transiently; native shuffle is forced off and native repeat maps to `ONE` only for repeat-one.
- Local track deletion cleanup removes local downloads/temp files and analysis cache entries as part of the transactional batch; unrelated device caches and other devices' files are not touched. In 0.1.99 `Library.removeLibraryBatch` generalizes this to any library track: permanent `track/<id>` tombstone with `favorite=false`, playlist/album membership and order/member sync cleanup, downloads/progress/crossfade/mix/metadata/loudness/temp cache cleanup, and row removal. Shared `fileKey`/path aliases are retained when any surviving/failed row still references them; only cleaned IDs are excluded. Profile tombstones are honored by `upsertRows`/`profileAudios` and `LibrarySync` materialization so profiles cannot be resurrected. Queue entries, pending downloads and `resolvedFiles` are cleared before deletion, and a remote deletion that succeeds while local file cleanup fails keeps the row with no tombstone (retry is idempotent with already-gone).

## CloudSync protocol

- `LibrarySync` stores account-scoped records in SQLite tables `sync_meta` and `sync_values`.
- Local changes are journalled transactionally. Pending records remain pending until Telegram confirms the send and the matching local revision is acknowledged.
- A stable per-installation writer UUID and logical clock support deterministic conflict resolution.
- `CloudSync` uses the already authenticated TDLib client. It does not create a second Telegram client or copy a TDLib session to another device.
- The remote store is an MLib-owned private broadcast supergroup, identified by `mlib-storage/1` and the `mlib-sync/6` protocol. It is muted, archived and configured without message auto-deletion.
- New snapshots and deltas are gzip-compressed and then encrypted with AES-256-GCM. A fresh 96-bit nonce is generated for each payload and protocol metadata (account, payload kind and snapshot cursor) is authenticated as additional data. Encrypted envelopes start with the magic bytes `MLIB4`. The additional-authenticated-data string still begins with the historical internal literal `mlib-sync/4`; that literal is an AAD constant, not the wire-format version. The wire version is the caption `mlib-sync/6`.
- The encrypted envelope is size-bounded and checked with SHA-256 before decryption. GCM authentication is mandatory; failed decryption is an error and is never treated as an empty library.
- Protocol versions 1–6 remain readable for migration; the parser accepts any format from 1 to the current `LibrarySync.FORMAT` (6). All new writes use encrypted format 6. Once an encrypted snapshot is confirmed, normal snapshot compaction can remove covered legacy messages.
- Payloads are bounded to 32 MiB compressed and 128 MiB after expansion. A library whose complete snapshot exceeds that ceiling needs a future chunked-snapshot protocol revision; MLib reports the failure instead of retrying unbounded data.
- The catalogue (`library.db`) is protected by the application sandbox and is not separately encrypted. The TDLib database key protects the Telegram session; CloudSync encryption protects remote payloads.
- The receiver merges records into its own SQLite database and materialises the resulting library state. It does not copy or replace the sender's database.

## Encryption key and device pairing

- The first trusted device creates a random 256-bit key from a cryptographically secure random generator.
- MLib displays a Base64URL recovery code. The user must transfer it manually to every additional device through a trusted channel. It is not posted to Telegram and is not included in the sync payload.
- Android wraps the key with a dedicated AES key held by Android Keystore. Desktop stores it in the operating-system keyring. The raw shared key is not written to ordinary preferences or the SQLite database.
- A device without a key is held in `key_required` state and does not discover/create a storage channel or upload plaintext/new-format data.
- Importing a recovery code validates its length and refuses to silently replace a different key already installed on that device.
- Losing the recovery code and all devices holding the key means the encrypted remote data cannot be recovered. Export and store the code safely before adding devices or replacing hardware.
- If the private channel is deleted or the device key becomes unavailable, Settings exposes an explicit repair action. It can forget the channel metadata and, optionally, the device key. The local library is preserved, but a new channel/new key does not migrate old remote data and other devices must be re-paired.
- Every device must run a build that understands protocol 6 and import the same recovery code before encrypted sync is enabled. Older MLib builds cannot consume format 6 messages.
- The shared key provides confidentiality and integrity against parties that do not possess it. All paired devices share the same key; this is not per-device sender attribution or protection against a compromised paired device.
- Telegram can still observe channel membership and message metadata such as timing, size, account identifier, payload kind and cursor. The payload contents are encrypted.

## Data synchronised

- Track descriptors and Telegram references needed to identify remote media, including optional additive Telegram source provenance (`origin_chat`/`origin_message`, schema 24) alongside the stored destination chat/message.
- Library source enablement and titles.
- Selected Telegram profile metadata.
- Favourites.
- Playlist identity, name, membership and ordering.
- Playlist transition mode as an independent synchronised Boolean record `playlist/<uuid>/mix` (not part of playlist metadata), seeded/materialised/exported as `"mix"`. A missing record defaults to `false` (Normal). The wire format remains `6` (`mlib-sync/6`); old 0.1.95 peers drop the unknown `playlist/<uuid>/mix` record, so mixed-version sync may omit Mix on a new device.
- The supported shared application settings.

Actual audio files, local filesystem paths and TDLib authorisation/session data are not part of the sync records.

## Data deliberately kept per device

- Playback queue and current playback position/progress.
- The local MCat/bot chat preference (`music_bot_chat_id`) used to protect the bot chat from deletion and source consideration; it is not synced or exported.
- Playback queue source context (`sourcePlaylistId`) and Smart DJ Mix override (`mix_override`), persisted locally with the queue and validated on restore (missing/deleted `sourcePlaylistId` is cleared at start; the override is preserved independently).
- Proactively mood-continued/top-up extended queue tracks (up to the 20-extension/400-track caps) and their existing queue state, saved mode, index and order persist locally through the existing playback queue state and restore validation; they are not written into saved playlist files and are not synced.
- Playback speed, order and repeat mode: the saved phone mode is stored separately from the transient Android Auto/controller path mode (`path_order`/`path_repeat`); saved and transient queue state are local-only.
- Download/cache files and temporary audio.
- Radio discovery history and wishlist (`radio_song_history`/`radio_song_wishlist`), radio fallback endpoints (`radio_endpoints_v1`), radio diagnostics (`radio_diagnostics_v1`), loudness caches (`loudness_tracks`/`loudness_links`/`loudness_albums`, analysis version 2 with stale local cleanup/reanalysis), crossfade envelopes (`crossfade_envelopes`), beat/mix analyses (`mix_analyses`, MixAnalysis version 2 with local stale cleanup/reanalysis) and automation rules/meta (`automation_rules`/`automation_meta`, including Travel Mode presets); these are local-only and never synced. The local loudness/normalization settings (including the -18 LUFS default and target options), Automix preferences (`automix_enabled`, `automix_max_tempo_percent`) and `mood_continuation_mode` are also local-only and not in the sync settings whitelist.
- Android Auto playlist provenance (`sourcePlaylistId`/`EXTRA_SOURCE_PLAYLIST_ID`) and deferred controller state are runtime/queue state only; playlist identity/Mix membership itself continues to sync through the existing playlist records.
- Prefetch lookahead uses the existing local loudness/envelope/mix caches and adds no synchronized or exported data.
- Live Smart DJ description/filter/result/queue state (session-local; not persisted or synced). A Smart DJ mix saved as a playlist is an ordinary synced playlist.
- TDLib client state, local database encryption/key material and device-specific runtime state.

A second device reconstructs the catalogue and can resolve Telegram media references, but it does not inherit the first device's local audio cache or active playback session.

## Conflict behaviour

- Records are keyed by logical identity and merged using logical clock, then writer UUID as a deterministic tie-break.
- Playlist membership is represented as independent per-track boolean records.
- Playlist order is a separate last-writer-wins value. Concurrent reorder operations do not currently have a user-facing conflict resolver.
- Deletion tombstones take precedence over live values. Track tombstones do not delete a locally downloaded file; a local track with a non-empty path is retained.
- Imported track deletion creates the existing permanent cross-device tombstone and removes playlist membership/order sync, local downloads/temp and analysis cache; imported deletion remains irreversible with no undo. Removing a non-imported local copy (profile/downloaded copy) deletes the direct local file after protection/reader checks with best-effort TDLib cleanup, does **not** create a track tombstone and does not remove favourites or playlist membership; alias rows sharing the path/fileKey are cleared and stream-only rows are skipped. The sync policy retains old-device/other-device local copies. No schema change is introduced in 0.1.97 (schema remains **23**); 0.1.98 also keeps schema **23** with no export/sync change (local -18 LUFS default prefs, existing queue persistence for top-up tracks, and local-only prefetch caches).
- **0.2.0 (published 14-12-2026) queue mode separation and local analysis version 2:** no schema (24) or wire-format (6) change. Saved phone playback mode remains in the legacy queue keys while transient Android Auto/controller path mode is written to `path_order`/`path_repeat` and restored without overwriting the saved phone preference. Loudness analysis version 2 cleans stale local cache rows on open and reanalyzes old records on demand; loudness/normalization settings and all analysis caches remain device-local and are not exported or synchronized.
- **0.1.99 library deletion and Telegram source chat:** The unified **Eliminar da biblioteca e do Telegram** action creates the permanent cross-device `track/<id>` tombstone (with `favorite=false`) for **any** track, removes playlist/album membership, order and member sync records, cleans local downloads/temp/caches/progress and removes the row; profile tombstones are respected by library reload and `LibrarySync` materialization to prevent profile resurrection. With **Apagar também no Telegram** ON, confirmed deletion targets the recorded Telegram origin chat/message (when known) and the stored destination/source chat/message, deduped, never the MCat bot chat or CloudSync storage chat; bot chat history is never deleted. Telegram permission/flood/offline failures keep the row and write no tombstone; foreign profile audio cannot be removed remotely; original bot chat/history is never targeted. With the Telegram toggle OFF, only the library/app copy is removed and Telegram/profile messages stay. Peer devices materialize the tombstone and remove their library row but keep their own local copies according to the existing sync policy; shared local file aliases are retained if any surviving/failed row still references them. Schema 24 adds the additive origin columns; legacy schema 23 databases migrate by idempotently adding `origin_chat`/`origin_message` defaulting to `0` without rewriting existing rows. Wire format remains **6**.
- The receiver applies a batch transactionally and reloads the library after material changes.

These rules still require concurrent real-device validation.

## Automated validation

The JVM test suite covers:
- Record validation, canonical encoding, duplicate/unsupported keys, legacy-field exclusion, deterministic tie-breaking and tombstones.
- Populated schema-7 and schema-9 database migrations and preservation of library and sync journal.
- Schema 23→24 migration/repair of `tracks.origin_chat`/`origin_message`, optional additive origin sync/export fields, tombstone/profile and library removal reconciliation/repair behavior.
- 0.2.0 local-only checks: schema remains 24 with no sync/export change; loudness analysis version 2 stale cleanup/reanalysis; saved queue mode vs transient `path_order`/`path_repeat` restore; Android Auto provenance and deferred controller state do not leak into synchronized data.
- 0.2.1 local-only checks: schema remains 24 and wire format remains 6; `mix_analyses` MixAnalysis version 2 stale-row purge at open and on-demand stale handling/reanalysis, with no new synchronized or exported fields for beat analysis, gapless trim or phase-lock state.
- 0.2.2 local-only checks: schema remains 24 and wire format remains 6; manual mix commands, next-track cue state and queue blend add no synchronized or exported fields or preferences.
- AES-GCM round-trip, fresh nonces, wrong-key rejection, ciphertext tampering, AAD mismatch, malformed envelope and invalid key length.

These tests do not replace Telegram integration or physical-device acceptance.

## Two-device acceptance plan

Use the same Telegram user account but separate MLib installations, TDLib sessions and local databases.

1. Update both devices to a protocol-6-capable build (current `LibrarySync.FORMAT` is 6). Do not pair a device running an older protocol.
2. On device A, connect Telegram, open Settings → Chave de cifragem e recuperação, create the first key and securely save the recovery code outside Telegram.
3. On device B, connect Telegram and import the exact same recovery code before sync starts.
4. Confirm both devices discover the same MLib storage and neither discovers or changes Spotygram's channel.
5. Add/enable a source, favourite a track and create a playlist on A; confirm the records appear on B.
6. Rename the playlist, reorder it and change membership on B; confirm the result returns to A without duplicate entries.
7. Make independent changes on both devices while offline; reconnect in both orders and confirm deterministic convergence.
8. Interrupt connectivity during an upload, force-stop the app and restart; confirm pending changes are retried and not duplicated or lost.
9. Restart both devices and confirm library, favourites, playlists and settings remain present.
10. Confirm local queue, playback progress and downloaded files remain local and are not deleted or overwritten by sync.
11. Test sign-out/account switch and verify that one Telegram account's records are not materialised into another account's library.
12. Verify that a device without a recovery key remains blocked and that an incorrect recovery code fails without changing its existing key.

## Release gate

Do not declare multi-device support complete until CI passes, the encrypted protocol has passed review, and the two-device acceptance plan has been completed with recorded evidence. No merge or release is authorised by this implementation work.

## HISTÓRICO — Correcção de baseline documental — 16-11-2026

**Schema SQLite actual no baseline auditado: 11.** A implementação em `shared/src/main/kotlin/app/spotygram/Library.kt` abre `library.db` com versão 11 e contém migrações até essa versão, incluindo metadata de playlists. A referência a schema version 8 no texto histórico acima está desactualizada e não deve ser usada para descrever o HEAD `7231aa08022863a5a3f22138ff881fcf4045c340`.

Esta correcção não altera o protocolo CloudSync. A migração, preservação de dados e aceitação de dois dispositivos continuam sujeitas aos testes da matriz T18/T19 do relatório `PORTABILITY-GAPS-REPORT.md`.

**Nota RC0b (05-12-2026):** a secção de 16-11-2026 é histórica. Na data, o schema era 13 e a fonte de verdade é `Library.kt`; ver a correcção de 05-12-2026 abaixo, também histórica.

## Correcção de baseline documental — 05-12-2026 (histórica)

> **HISTÓRICO:** esta secção registou o estado na 0.1.44. O schema atual é **24**; ver a secção seguinte.

**Schema SQLite na data: 13.** `Library.kt` abria `library.db` com versão 13. As migrações 12 e 13 acrescentam, respetivamente, `created_at`/`updated_at` e `position` à tabela `playlists`, de forma idempotente. A ordem personalizada de playlists é local e não é sincronizada pelo CloudSync. As datas de criação/alteração são gravadas localmente e atualizadas ao renomear, alterar metadados, reordenar faixas, adicionar e remover. O protocolo CloudSync mantém-se inalterado.

## Schema atual — 15-12-2026

**Schema SQLite atual: 24.** `Library.kt` abre `library.db` com versão 24 e contém migrações até essa versão. A evolução desde a correcção de 05-12-2026:

- **Schema 14 (0.1.51, Smart Library):** acrescenta `tracks.year` e `tracks.genre` com índices, e faz backfill a partir dos álbuns; o ano `0` e o género vazio significam “desconhecido”.
- **Schema 15 (0.1.52, Metadata Center M1):** acrescenta a proveniência e os locks de ano/género (`year_source`/`year_locked`, `genre_source`/`genre_locked`) e as tabelas de trabalho/histórico `metadata_jobs` e `metadata_changes`, com backfill `LEGACY` e sync aditivo dos locks.
- **Schema 16 (0.1.60, loudness medida):** acrescenta a cache de análise de loudness `loudness_tracks`, `loudness_links` e `loudness_albums`; é local ao dispositivo, invalidada por tamanho/mtime e `analysis_version`, e não faz parte do CloudSync.
- **Schema 17 (0.1.74, Podcasts Fase 0):** acrescenta `podcast_shows` e `podcast_episodes`, com progresso/estado `played` locais; subscrições e progresso não são sincronizados.
- **Schema 18 (0.1.81, ordem das subscrições):** acrescenta `podcast_shows.sort_order` por migração aditiva e idempotente; a ordem personalizada é local e não é sincronizada.
- **Schema 19 (0.1.89, Rádio → Biblioteca / “Ouvido na rádio”):** acrescenta as tabelas locais `radio_song_history` (chave estação+música, `first_seen_at`/`last_seen_at`, `seen_count`, dedupe de 30 minutos, limite de 500 linhas não guardadas) e `radio_song_wishlist` (`song_key`, guardada; limite 500; as linhas guardadas sobrevivem à limpeza do histórico), com reparo idempotente em `onOpen`. Ambas são apenas locais: não são exportadas nem sincronizadas via CloudSync/`LibrarySync`; a limpeza nas Definições remove ambas. Os endpoints/diagnósticos de rádio da 0.1.88 (`radio_endpoints_v1`/`radio_diagnostics_v1`) são igualmente sidecars locais, não sincronizados.
- **Schema 20 (0.1.90, crossfade adaptativo local):** acrescenta a tabela local `crossfade_envelopes`, indexada por `track_id` (chave única), com `file_key`, `source_size`, `source_mtime`, `analysis_version`, `analyzed_at` e os campos do envelope (`head_silence_ms`, `head_attack_ms`, `tail_silence_ms`, `tail_fade_ms`, `body_rms_dbfs`, `duration_ms`), índices por `analysis_version` e `file_key` e reparo idempotente em `onOpen` (colunas em falta adicionadas, linhas sem chave/duplicadas removidas, índices garantidos; uma tabela sem chave é reconstruída por ser cache local recalculável). A frescura é revalidada por `analysis_version`, `file_key` opcional e tamanho/mtime da fonte; registos antigos ou alterados são reanalisados. É uma cache apenas local: não é exportada nem sincronizada via CloudSync/`LibrarySync` e não faz parte do protocolo de sync.
- **Sem alteração de schema na 0.1.91 (Smart DJ / DJ por descrição):** o Smart DJ é um motor local, puro e determinístico baseado apenas em heurísticas sobre os metadados da biblioteca; **não introduz schema novo** (o schema mantém-se **20**), não cria tabelas nem estado em base de dados, e não usa nuvem, embeddings, análise de BPM, histórico de reprodução nem sincronização própria. A descrição, os filtros interpretados e a fila transitória da mistura são apenas de sessão e não são sincronizados. Guardar uma mistura como lista cria uma **playlist normal** local (a descrição guarda a query), que segue as regras normais de identidade/membros/ordem e de sync/exportação de playlists. A nota do manual de música/privacidade reflete este comportamento local.
- **Schema 21 (0.1.92, automação local e Modo Viagem):** acrescenta as tabelas locais `automation_rules` (id, nome, enabled, posição, gatilho e parâmetros, ação e parâmetros, `preset`, timestamps) e `automation_meta` (chave/valor, incluindo o estado do Modo Viagem), por migração aditiva e reparo idempotente em `onOpen`. O limite é de **50 regras**, com ordenação determinística, ajuste/remoção de linhas inválidas, capacidade por linhas válidas e `replaceRules` a rejeitar excesso. As regras e o Modo Viagem são **apenas locais**: não são exportados (incluindo CSV), não fazem parte do CloudSync/`LibrarySync` e não são sincronizados.

- **Sem alteração de schema na 0.1.93 (guarda de metadados da estação no histórico da rádio e agrupamento):** o schema SQLite **mantém-se 21** (sem migração). A limpeza de metadados da própria estação elimina linhas poluídas existentes apenas nas tabelas locais `radio_song_history` e `radio_song_wishlist` (incluindo todas as linhas, sem limite de 500), é apenas local e não afeta exportação, `LibrarySync` nem CloudSync.
- **Sem alteração de schema na 0.1.94 (continuação na mesma mood):** o schema SQLite **mantém-se 21** (sem novas tabelas, migração, exportação ou sincronização). A preferência `mood_continuation_mode` é **apenas local** e não faz parte da whitelist de sincronização do `LibrarySync`/CloudSync. As faixas acrescentadas à fila persistem através das chaves existentes de fila/posição de reprodução (`playback_progress`/fila) e da validação de restauro existente, tornando-se uma fila normal persistida; não é criada nenhuma tabela nova.
- **Schema 22 (0.1.95, Automix local com batidas emparelhadas):** acrescenta a tabela local `mix_analyses`, indexada por `track_id` (chave única), com `file_key`, `source_size`, `source_mtime`, `analysis_version`, `analyzed_at`, `bpm`, `beat_period_ms`, `first_beat_ms`, `first_downbeat_ms`, `first_audible_ms`, `phrase_beats`, `confidence`, `energy` e `duration_ms`, índices por `analysis_version` e `file_key` e reparo idempotente em `onOpen` (colunas em falta adicionadas, linhas sem chave/duplicadas removidas, índices garantidos; uma tabela sem `track_id` é reconstruída por ser cache local recalculável). A frescura é revalidada por `analysis_version`, `file_key` opcional e tamanho/mtime da fonte, com normalização de versão; registos antigos ou alterados são reanalisados. É uma cache **apenas local**: não é exportada nem sincronizada via CloudSync/`LibrarySync` e não faz parte do protocolo de sync. As preferências de Automix `automix_enabled` (predefinição false) e `automix_max_tempo_percent` (predefinição 6, permitidos 4/6/8%) são igualmente locais e não fazem parte da whitelist de sincronização do `LibrarySync`/CloudSync. Na 0.1.96 estas preferências legadas mantêm-se locais mas já não ativam o Mix; o limite de tempo continua a ser uma preferência local com predefinição 6.
- **Schema 23 (0.1.96, Mix por playlist e DJ Mix):** acrescenta a coluna `playlists.mix_enabled` (booleano, predefinição `false`/Normal) por migração aditiva e idempotente, com reparo na abertura; playlists existentes ficam Normal/false. O estado Mix é sincronizado como um registo booleano independente `playlist/<uuid>/mix` (fora dos metadados da playlist), semeado/materializado/exportado como `"mix"`, e valores em falta assumem `false`. A fila guarda localmente `sourcePlaylistId` e `mix_override`, restaurados com validação de existência (um `sourcePlaylistId` em falta/eliminado é limpo no arranque). A cache `mix_analyses` do schema 22 continua a ser apenas local e não é alterada nem sincronizada. O formato de arame do CloudSync mantém-se **6** (`mlib-sync/6`), mas clientes antigos 0.1.95 descartam o registo desconhecido `playlist/<uuid>/mix`, pelo que a sincronização entre versões mistas pode omitir o Mix num dispositivo novo.
- **Sem alteração de schema na 0.1.97 (eliminação de faixas locais e remoção múltipla):** o schema SQLite **mantém-se 23** (sem migração, tabelas ou exportação nova). A eliminação de faixas importadas usa os tombstones permanentes existentes com semântica de sincronização entre dispositivos inalterada (irreversível, sem undo) e limpa downloads/temp/cache de análise locais; a remoção de cópias locais não importadas não cria tombstone, não remove favoritas/playlists e funciona offline sem rede obrigatória. A política de sincronização continua a reter cópias locais de dispositivos antigos/outros dispositivos; faixas apenas stream não são eliminadas.
- **Sem alteração de schema na 0.1.98 (normalização por faixa, DJ inclusivo e lotes proativos):** o schema SQLite **mantém-se 23** (sem migração, tabelas, exportação ou protocolo novo; wire format **6** inalterado). O alvo por omissão **-18 LUFS** (opções -14/-16/-18/-20/-23) e o modo/teto/preamp são preferências locais não sincronizadas. As faixas acrescentadas pela continuação de humor/top-up proativo persistem através do estado local existente da fila e da validação de restauro, sem as guardar nos ficheiros de playlist. O pré-carregamento de lookahead usa apenas as caches locais existentes de loudness/envelope/Mix, que continuam não sincronizadas; não há alterações de schema, exportação ou sincronização.
- **Schema 24 (0.1.99, encaminhamento MCat confirmado, reparo e proveniência Telegram):** acrescenta as colunas opcionais **`tracks.origin_chat`** e **`tracks.origin_message`** (inteiro, predefinição `0`; `Track.originChatId`/`originMessageId`) por migração aditiva e idempotente (`ensureTrackOriginStorage`), com reparo na abertura, recarga da BD, upsert, exportação e **campos opcionais aditivos** no `LibrarySync` (ausentes em registos antigos equivalem a `0`). O parser `TelegramOrigin` extrai a origem de `forward_origin`/`forward_info`/legado, links internos `t.me/c`, resolução best-effort de username e exclui o chat do bot, guardando `music_bot_chat_id` apenas localmente. O chat do bot nunca é considerado fonte nem alvo de eliminação; o canal CloudSync também é protegido. A migração de BD legada 23→24 apenas adiciona as duas colunas (registos existentes ficam com origem 0 e usam a cópia guardada não-bot como fallback); o formato de arame do CloudSync mantém-se **6** (`mlib-sync/6`).

O wire format do CloudSync mantém-se **6** (`mlib-sync/6`). O schema é local; a migração continua aditiva e nunca reinicia a biblioteca.
