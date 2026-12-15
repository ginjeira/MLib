# MLib — Normalização de loudness medida (P1)

**Data:** 15-12-2026 (atualizado na 0.1.99: estabilidade do ganho no handoff Mix; 0.1.98: normalização medida por faixa, alvo -18 LUFS e lookahead)
**Versão:** 0.1.99 (publicada em 14-12-2026; 0.1.98 publicada em 14-12-2026); v2 publicada em 11-12-2026 (0.1.65) — normalização automática
**Âmbito:** normalização de loudness medida por faixa no Android, para ficheiros locais e
para ficheiros em cache TDLib **completos**, com tags ReplayGain como fallback. A Fase 1a
acrescenta tags de álbum (ID3v2/FLAC) e modo álbum automático; a Fase 1c acrescenta o **álbum
medido** (agregado energy-weighted + fingerprint); a Fase 2 acrescenta a **rampa de ganho**
(250 ms lineares em dB); a Fase 3 acrescenta um **limiter de segurança** inter-sample
(`DynamicsProcessing`, API 28+); a Fase 4 documenta o **CTA-2075 automático** no Android 15
(via Media3 1.8.0), **sem alteração de código**. Desde a **0.1.98**, o modo `MEASURED` é
**sempre por faixa e independente**, mesmo em filas de álbum (registos/LUFS/peak de álbum e tags
de álbum ReplayGain são ignorados em `MEASURED`); apenas o modo legado `REPLAYGAIN` pode usar
tags de álbum. O alvo por omissão é **-18 LUFS** (opções -14/-16/-18/-20/-23) e as faixas
seguintes são pré-analisadas em lookahead (ver §18). Não cobre um limiter true-peak
sample-accurate, ganho medido no desktop, análise remota no servidor nem validação em dispositivo.

> **Natureza:** este documento descreve o comportamento atual (0.1.99 publicada em 14-12-2026; 0.1.98 publicada em 14-12-2026),
> mantendo o histórico da 0.1.65/0.1.64/0.1.60. O que não está implementado está listado
> explicitamente em [Limitações](#9-limitações-e-follow-ups) e na secção
> [10](#10-normalização-de-streams-e-cache-0164). O histórico da auditoria e os achados
> NR-01..NR-08 permanecem em [`CROSSFADE-NORMALIZATION-AUDIT.md`](CROSSFADE-NORMALIZATION-AUDIT.md).

---

## 1. Modos e definições

A secção **Definições → Qualidade de reprodução** expõe um modo de normalização. É uma
definição **local por dispositivo** (fora de `LibrarySync.settings`) e não é sincronizada.

| Modo | Comportamento |
|---|---|
| **Desligado** | Ganho neutro (0 dB). O caminho Legacy/ReplayGain também fica inativo. |
| **Automático** (omissão em Android novo) | `MEASURED`: medição por faixa on-demand do ficheiro completo; tags ReplayGain **por faixa** como fallback quando falta a medição. |
| **Tags ReplayGain** | Usa apenas as tags ReplayGain locais (MP3/FLAC) e a pré-amplificação; em filas de álbum sequenciais pode usar tags de álbum legadas. |
| **Loudness medida** | Usa a medição por faixa em cache; se faltar, recua para as tags ReplayGain **por faixa** (ignora tags/registos de álbum); se também faltar, ganho neutro/pending. |

| Definição | Omissão | Opções / intervalo |
|---|---|---|
| Alvo de loudness | **-18 LUFS** | -14 / -16 / -18 / -20 / -23 LUFS |
| Teto de true peak | **-1 dBTP** | -1 / -2 / -3 / -4 / -6 dBTP |
| Pré-amplificação | **0 dB** | -12 a +12 dB, passos de 0,5 dB |
| Análise de loudness | — | Automática (Android), sem tarefa manual |

O modo medido só aparece no Android; no desktop a linha mostra o modo efetivo como ReplayGain
("Android only"). A normalização é **automática** quando ligada: em Android o modo efetivo é
`MEASURED`, que mede ficheiros locais/cache completos por faixa on-demand em segundo plano e
usa tags ReplayGain por faixa como fallback; não é necessário correr uma tarefa de análise para
toda a biblioteca. Em `MEASURED`, mesmo em filas de álbum, cada faixa é normalizada de forma
independente: o modo álbum só se aplica a tags ReplayGain no modo legado `REPLAYGAIN`.

**Default-on (0.1.65, publicada):** numa **instalação Android nova**, sem `loudness_mode`
gravado e sem escolha `normalize_volume`, o modo efetivo é `MEASURED`/Automático —
tags ReplayGain quando presentes e medição on-demand da cache completa caso contrário. Não é
pedida nenhuma tarefa de análise manual. Um `loudness_mode=OFF` explícito ou
`normalize_volume=false` é respeitado; um `normalize_volume=true` legacy migra para Automático
no Android; `REPLAYGAIN` continua tags-only no desktop. O desktop (sem análise medida) não
liga a normalização por omissão.

**Migração de modo:** `REPLAYGAIN` é um modo legacy/desktop. Em hosts com análise medida
(Android) migra para `MEASURED`; o desktop mantém tags-only. `changeNormalizeVolume(true)`
seleciona `MEASURED` no Android e `REPLAYGAIN` no desktop. Sem `loudness_mode` gravado, a
definição antiga `normalize_volume` ligada resolve para o modo automático efetivo
(`MEASURED` no Android, `REPLAYGAIN` no desktop). `changeLoudnessMode` mantém também o flag
legacy `normalize_volume` sincronizado (`true` para qualquer modo diferente de `OFF`) para que
o fluxo antigo não divirja do modo novo.

---

## 2. Pipeline

```
ficheiro local ou cache TDLib COMPLETA (nunca parcial)
  └─ Android: MediaExtractor + MediaCodec (ou raw PCM para WAV)
       └─ LoudnessMeter (BS.1770 LUFS + true peak 4x)
            └─ LoudnessStore (cache SQLite, schema 16, chave fk:/sha256:)
                 └─ PlaybackGainResolver (medido → ReplayGain → fallback → neutro)
                      └─ PlaybackQueue (pré-carga/ganho por motor, on-demand)
                           └─ AudioEffects / motores (LoudnessEnhancer + volume)
```

### 2.1 Análise

- **`AndroidLoudnessAnalyzer`** (`AndroidLoudness.kt`) abre o ficheiro com `MediaExtractor`.
  Tracks já `audio/raw` (WAV/PCM) são lidas diretamente; os restantes são descodificados com
  `MediaCodec`. Nunca carrega o ficheiro inteiro: alimenta o medidor em blocos.
- **`LoudnessMeter`** (`Loudness.kt`) aplica K-weighting (dois biquads de BS.1770-4) e calcula
  LUFS integrado em blocos de 400 ms com hops de 100 ms. O gating é absoluto (-70 LUFS) e
  relativo (-10 LU abaixo da média com gating absoluto). O **true peak** é medido sobre o
  sinal de entrada com um FIR sinc de 129 taps (janela Blackman) a 4x.
- O resultado é um `LoudnessAnalysis` com `lufs`, `truePeakDbtp`, `samplePeakDbfs`,
  `blockCount`, `sampleRate`, `channels` e `analysisVersion`.

### 2.2 Cache

`LoudnessStore` guarda o resultado em SQLite (schema 16) e liga-o à faixa:

- `loudness_tracks` — resultado por payload (`content_key`, LUFS, true peak, sample peak,
  `analysis_version`, `analyzed_at`, `status`, `error`, tamanho/mtime da origem).
- `loudness_links` — `track_id → content_key`.
- `loudness_albums` — álbum **medido** (Fase 1c): agregado energy-weighted, true peak máximo,
  fingerprint de membros e `analyzed_at`; escrita por `refreshAlbumLoudness` (ver §14).

A identidade do payload (`loudnessContentKey`) é `fk:<fileKey>` quando existe uma chave de
ficheiro Telegram, senão `sha256:<hash>` do conteúdo.

### 2.3 Resolução do ganho na reprodução

`PlaybackGainResolver.load(trackId)` é **read-only** e **independente do caminho**. Procura o
registo medido pela ligação da faixa e, em seguida, diretamente por `fk:<fileKey>`
(`Library.loudnessForFileKey`), pelo que uma faixa em streaming sem `Track.path` também
resolve. Só usa uma medição quando:

- o estado é `READY`;
- `analysisVersion` é a versão atual do contrato (`LOUDNESS_ANALYSIS_VERSION = 1`);
- com ficheiro local, o tamanho coincide e o mtime coincide **ou** o registo é keyed por
  payload (`fk:`/`sha256:`, que sobrevive a um re-download com novo mtime);
- sem ficheiro, o tamanho do catálogo é desconhecido ou coincide com o `sourceSize`.

Caso contrário recua para as tags ReplayGain e, por fim, para `fallbackGainTarget` — um alvo
resolvido, **não positivo** (só pré-amplificação ≤ 0 dB), com `pending = true` quando a
medição ainda pode chegar. Assim uma faixa conhecida nunca fica `NotReady` nem bloqueia o
crossfade; só uma faixa sem identidade utilizável (nem ficheiro, nem `fileKey`, nem
disponibilidade) devolve `NotReady`. O `PlaybackQueue` usa este resolver para o ganho da
faixa ativa e da pré-carga seguinte (contrato de ganho/timing da 0.1.58, mantido).

---

## 3. Matemática do ganho

Em modo medido, para uma faixa com `lufs` e `truePeakDbtp` válidos:

```
gainDb = min(targetLufs + preampDb - lufs, ceilingDbtp - truePeakDbtp)
gainDb = clamp(gainDb, -30, +12)
```

Regras de segurança:

- Sem `truePeakDbtp` finito, **não há boost**: o resultado é limitado a `<= 0 dB`.
- Sem `lufs` finito (silêncio, entrada curta ou NaN), a medição fica **não resolvida** e o
  modo medido recua para ReplayGain.
- `ceilingDbtp`/`preampDb` não finitos são substituídos por -1 dBTP / 0 dB.

No fallback ReplayGain, `gain = trackGain + preamp`, limitado por
`ceiling - 20*log10(peak)`; sem peak válido não há boost. O resultado também é limitado a
`[-30, +12]` dB.

### 3.1 Aplicação (positivo vs negativo)

- **Ganho positivo (> 0 dB):** aplicado com `LoudnessEnhancer.setTargetGain(gain * 100 mB)` no
  motor correspondente; o volume do motor fica em 1,0.
- **Ganho negativo (< 0 dB):** aplicado pelo **volume do motor** (`volumeFactor = 10^(gain/20)`),
  para não depender do suporte a boost negativo do OEM. O `LoudnessEnhancer` é desativado.
- **Ganho neutro:** volume 1,0 e sem enhancer.

O `AudioEffects` mantém este caminho separado do caminho Legacy (`setNormalization` /
`setTrackReplayGain`); quando o ganho medido está ativo, o caminho Legacy é ignorado, evitando
ganho duplo. O desktop continua a usar `replaygain` do mpv e não recebe ganho medido.

---

## 4. Formatos, taxas e canais

| Aspeto | Suportado |
|---|---|
| Contentores/codecs | MP3, FLAC, M4A, MP4, OGG Vorbis, Opus, WAV não comprimido (raw PCM) |
| Taxas de amostragem | 44 100 Hz e 48 000 Hz |
| Canais | mono (1), estéreo (2), 5.1 (6: L, R, C, LFE, Ls, Rs em ordem WAVE) |
| PCM de entrada | 16/24/32-bit inteiro e float32 |

Regras de fallback:

- Taxa/canais fora desta lista → `LoudnessMeter` recusa; o analisador devolve `null` e o
  registo fica `UNSUPPORTED`. Não há reamostragem silenciosa.
- Codec/container que o `MediaCodec` do dispositivo não descodifique → `null` → `UNSUPPORTED`.
- Sem medição (`UNSUPPORTED`/`ERROR`/`PENDING`) → fallback ReplayGain → neutro.
- O parser de tags ReplayGain cobre ID3v2 (MP3), Vorbis comment (FLAC e Ogg/Vorbis), Opus
  (`OpusTags`, incluindo `R128_TRACK_GAIN`/`R128_ALBUM_GAIN` em Q7.8) e MP4/M4A (freeform
  `com.apple.iTunes:replaygain_*`); para o modo medido, M4A/MP4/OGG/Opus/WAV são analisados
  diretamente.

O true peak tem transitórios nas fronteiras (zero-padding), pelo que inícios/fins abruptos
podem mostrar o impulso habitual do filtro.

---

## 5. Cache, invalidação e não-mutação

- **Schema 16** acrescenta `loudness_tracks`, `loudness_links` e `loudness_albums`
  (`Library.kt`, `createLoudnessStorage`).
- A cache é invalidada quando o tamanho ou o mtime do ficheiro mudam, ou quando
  `analysis_version` não é a atual. `LoudnessStore.deleteStale()` remove linhas de versões
  antigas do contrato.
- Uma seleção de análise em massa só faz skip de um registo `READY` com a versão atual e
  tamanho/mtime coincidentes; `PENDING`, desatualizados e `ERROR`/`UNSUPPORTED` são novamente
  tentados numa execução manual. Na análise on-demand, um `UNSUPPORTED`/`ERROR` **atual**
  (mesmo payload, tamanho/mtime e `analysis_version`) é **terminal** e não volta a ser medido
  até o payload/versão mudar; um `READY` atual é apenas reutilizado/ligado.
- **A análise nunca escreve no ficheiro de media.** Lê bytes/descodifica para PCM em memória e
  grava apenas o resultado na base de dados local. Não altera tags, caminho, tamanho nem hash.
- A cache é local ao dispositivo e não faz parte do CloudSync.

---

## 6. Análise automática em segundo plano

- A normalização corre **automaticamente** quando ligada; não há tarefa de análise manual na
  UI de Definições. O serviço em foreground abaixo é manutenção opcional, não um passo exigido
  ao utilizador.
- **`LoudnessService`** (`LoudnessService.kt`) é um serviço em foreground do tipo `dataSync`,
  com notificação de progresso, **cancelar** e notificação de conclusão (ou de falha). Na
  0.1.65 a UI deixa de o arrancar pelo botão de análise em massa.
- **`SpotygramApp.requestTrackLoudness`/`ensureTrackLoudness`** medem on-demand, em
  `Dispatchers.IO`, o ficheiro local ou a cache TDLib **completa** de uma faixa em reprodução
  ou pré-carga, colapsando pedidos repetidos. Desde a **0.1.98**, o `PlaybackQueue` também
  pré-quece a faixa atual e as 5 seguintes (loudness), 2 seguintes (envelopes) e atual + 3
  seguintes (Mix, quando ativa), com pedidos idempotentes e retry limitado de envelope (ver §18).
- **`LoudnessJob.selectLoudnessCandidates`** continua a escolher faixas com caminho não vazio
  cujo ficheiro existe, deduplicando por payload (`fk:<fileKey>` ou caminho canónico) e
  ignorando medições `READY` atuais e correspondentes ao ficheiro; é manutenção opcional.
- A conclusão não altera o modo de reprodução nem liga a normalização — a análise e a aplicação
  de ganho são passos separados.

---

## 7. Testes

| Teste | Cobertura |
|---|---|
| `LoudnessMeterTest` | K-weighting, LUFS com gating, true peak, taxas/canais suportados. |
| `LoudnessPolicyTest` | Fórmula de ganho, teto, preamp, clamps, fallback, modo Off. |
| `LoudnessStoreTest` | Upsert/leitura, links por faixa, contagem por estado, invalidação por versão. |
| `LoudnessJobSelectionTest` | Seleção/deduplicação de candidatos e skip de registos atuais. |
| `PlaybackGainResolverTest` | Medido → ReplayGain → neutro, validação de tamanho/mtime/versão; modo medido por faixa ignora álbum. |
| `PlaybackQueuePrefetchTest` | Lookahead atual+5 loudness, 2 envelopes, atual+3 Mix, modo/fade/repeat-one, retry de envelope e exclusões. |
| `ReplayGainReadinessTest` | Contrato de prontidão de ganho no crossfade com o novo resolver. |
| `LimiterConfigTest` | `limiterConfig(ceilingDbtp)`: validação, clamp e relação limite/threshold. |

Contagem local no branch da 0.1.65 (publicada): **52 testes de servidor + 604 de desktop, 0 falhas**. O
baseline Android (assemble/lint) corre em CI; a validação de áudio em dispositivo não é feita
por estes testes. A lista de suites da normalização está na secção
[10.4](#104-testes).

---

## 8. Segurança e privacidade

- A análise é local; não envia áudio, hashes, caminhos nem medições para a rede.
- As definições de loudness são locais por dispositivo e não entram em `LibrarySync.settings`.
- Não há escrita silenciosa em ficheiros nem em metadados da biblioteca durante a análise.

---

## 9. Limitações e follow-ups

**Implementado na 0.1.60 (com honestidade sobre o âmbito):**

- Loudness medida **ao nível da faixa** no **Android**, para **ficheiros locais/offline**.
- LUFS EBU R128/BS.1770, true peak 4x, alvo/teto/preamp, modos e fallback ReplayGain.
- Cache schema 16, job em segundo plano com progresso/cancelamento e sem mutação de ficheiros.

**Ainda por fazer (não incluído):**

1. **Limiter true-peak sample-accurate** — o **teto estático** de true peak mantém-se e a Fase 3
   (§16) acrescenta um limiter de segurança `DynamicsProcessing`; não há limiter true-peak
   sample-accurate nem validação do effect chain em dispositivo.
2. **Ganho medido no desktop** — o desktop continua a depender das tags via mpv; não há
   medição nem aplicação de ganho medido no desktop.
3. **Análise remota no servidor** — não há análise no servidor. Desde a 0.1.64 a análise
   on-demand mede ficheiros locais **e** ficheiros em cache TDLib **completos**; uma faixa em
   streaming sem bytes locais/cache completos usa o fallback `pending` até o ficheiro
   terminar. Ficheiros parciais nunca são medidos.
4. **Validação em dispositivo/Android Auto** — falta validar LUFS/true peak medidos, ganho
   aplicado por OEM, Bluetooth e Android Auto/DHU. Checklist: [`DEVICE-VALIDATION.md`](DEVICE-VALIDATION.md).
5. **Instrumentation Android** (NR-06) continua pendente.

O **ganho de álbum medido** foi implementado na Fase 1c (§14), mas desde a **0.1.98** deixou de
ser aplicado no modo `MEASURED` (o modo medido é sempre por faixa); o agregado/cache mantém-se
para compatibilidade e o residual de staleness de membership só relevante ao legado permanece.

**Limitações da 0.1.98 (normalização por faixa e lookahead):**

- A normalização por faixa não elimina grandes diferenças dinâmicas/crest entre faixas sem
  compressão/limitação; faixas dinâmicas ou limitadas em pico podem ficar mais baixas que o alvo.
- O alvo -18 LUFS reduz o nível de faixas limitadas em pico face ao anterior -16 em alguns
  casos; -14/-16/-20/-23 continuam disponíveis nas Definições.
- O pré-carregamento de loudness/envelope/Mix é **best-effort** e só aquece ficheiros locais ou
  caches TDLib completas/prontas; uma primeira faixa nunca analisada ou um salto rápido pode
  usar brevemente o fallback não positivo até a análise chegar e a rampa de 250 ms atuar.
- O pré-carregamento não bloqueia a reprodução nem corre na thread principal; os caches
  (`loudness_*`, `crossfade_envelopes`, `mix_analyses`) permanecem apenas locais e não
  sincronizados (schema 23 sem alteração).

Estas limitações devem ser refletidas no changelog e na documentação de estado até serem
fechadas.

---

## 10. Normalização de streams e cache (0.1.64)

A 0.1.60 só media ficheiros locais/offline e o resolver exigia `Track.path`; faixas em
streaming ficavam `NotReady` e o crossfade era saltado. A 0.1.64 separa a **resolução do
ganho** (path-independent) da **medição** (on-demand, só ficheiros completos).

### 10.1 P0 — resolução path-independent e timing

- **Resolução por fileKey:** `PlaybackGainResolver.load/resolve` deixa de exigir ficheiro
  local. Procura a medição pela ligação da faixa e por `fk:<fileKey>`
  (`Library.loudnessForFileKey`); sem ficheiro usa o tamanho do catálogo quando conhecido.
- **Fallback resolvido, não `NotReady`:** uma faixa conhecida (disponível, ficheiro ou
  `fileKey`) com dados em falta devolve `Ready(fallbackGainTarget, pending = true)` em vez de
  `NotReady`. `fallbackGainTarget` (`LoudnessPolicy.kt`) só aplica pré-amplificação ≤ 0 dB,
  nunca boost. Só faixas sem identidade utilizável ficam `NotReady`.
- **Fallback antes do primeiro play:** `PlaybackQueue.start` aplica
  `applyFallbackTrackGain()` e pede a análise on-demand antes de `exo.play()`.
- **AUTO não trava em neutro:** `applyReplayGain` numa transição `AUTO` sem alvo resolvido
  aplica o fallback e continua a lookup assíncrono, em vez de `clearTrackGain()` e retorno.
- **Conclusão de ficheiro re-resolve:** na conclusão de download TDLib, `SpotygramApp` chama
  `playback.onFileReady(id)` e `requestTrackLoudness`; `PlaybackQueue.onFileReady` invalida o
  resolver e re-resolve a faixa atual e a seguinte.
- **Ganho de motor estale limpo:** `CrossfadePlayer.setMediaItems`/`setNextMediaItem` chamam
  `clearEngineGain(target)` quando o engine recebe outro item, evitando reutilizar o alvo
  anterior.
- **Crossfade não desativado para todos os streams:** com um alvo fallback resolvido, a
  sobreposição já pode avançar; deixa de haver `NotReady` para toda a faixa em streaming.
- **Refresh diferido durante fade:** `PlaybackQueue` marca `deferredGainRefresh` quando uma
  mudança de definições/dados/ficheiro chega com `crossfadeActive()`; o refresh é aplicado
  **após o handoff** (`applyReplayGain`) ou no cancelamento (`cancelCrossfadeTransition`),
  nunca a meio do fade.

### 10.2 P1 — análise on-demand de ficheiros completos

- **Fonte completa:** `LoudnessSource.kt` (`loudnessSourceFile`) escolhe o `Track.path` local
  válido ou um `FileState` TDLib **completo**; um ficheiro parcial/crescente nunca é medido.
- **Chave por payload:** a medição é keyed por `fk:<fileKey>` ou `sha256:<hash>`
  (`loudnessContentKey`, `LoudnessTrackRecord.isPayloadKeyed`); um registo `READY` por payload
  é reutilizado e apenas a ligação da faixa é atualizada (`store.linkTrack`).
- **Gatilhos:** `SpotygramApp.requestTrackLoudness`/`ensureTrackLoudness` correm apenas em
  `LoudnessMode.MEASURED`, com `supportsLoudnessAnalysis`, em playback/preload e na conclusão
  de ficheiro. `ConcurrentHashMap` + `Mutex` (`loudnessInFlight`, `loudnessAnalysis`)
  colapsam pedidos repetidos e impedem duas descodificações concorrentes; o job em massa
  partilha o mesmo `Mutex` (`measureLoudness`).
- **Bulk deixou de ser UI:** `LoudnessJob.selectLoudnessCandidates` continua a escolher só
  ficheiros locais, mas a UI de Definições já não expõe a ação "Analisar loudness"; resta uma
  nota curta de que a normalização "corre automaticamente". O bulk é manutenção opcional e
  não é necessário para medir streams.
- **Capacidade por plataforma:** `Platform.supportsLoudnessAnalysis` (default `false`);
  `AndroidPlatform` devolve `true`. Desktop/servidor não criam linhas on-demand.

### 10.3 Residual

- **Rampa de ganho:** a Fase 2 (§15) substituiu o degrau por uma rampa linear de 250 ms em dB,
  pelo que o upgrade do fallback para a medição e o ganho pós-handoff deixam de mudar em degrau.
- **Álbum medido:** implementado na Fase 1c (agregado energy-weighted + fingerprint); residual
  de staleness de membership até ao refresh (§14.5).
- **ReplayGain:** o parser cobre ID3v2 TXXX (MP3), Vorbis comment (FLAC e Ogg/Vorbis), Opus
  (`OpusTags` com `R128_*`) e MP4/M4A (freeform ReplayGain); WAV depende da medição.
- **Limiter de segurança (Fase 3):** o teto estático mantém-se e a Fase 3 (§16) acrescenta um
  limiter `DynamicsProcessing`; continua a não haver limiter true-peak sample-accurate.
- **Validação em dispositivo pendente:** Android e Android Auto/DHU por validar.

### 10.4 Testes

544 testes de desktop, **0 falhas**. Suites relevantes:

| Suite | Testes |
|---|---|
| `PlaybackGainResolverTest` | 16 |
| `LoudnessOnDemandTest` | 7 |
| `LoudnessJobSelectionTest` | 7 |
| `LoudnessPolicyTest` | 13 |
| `LoudnessStoreTest` | 8 |
| `LoudnessSourceTest` | 4 |
| `LoudnessModeMigrationTest` | 11 |

`LoudnessOnDemandTest` cobre cache completa analisada/ligada/deduplicada, cache parcial
rejeitada, reutilização de `READY`, `fk:` sem mtime, modo ReplayGain sem análise, bulk sem
starvation de stream e plataforma sem capacidade. `LoudnessSourceTest` cobre a escolha local vs
cache completa vs parcial.

---

## 11. Normalização automática (0.1.65, publicada)

A 0.1.65 torna a normalização automática **e ligada por omissão** numa instalação Android nova,
sem pedir ao utilizador que corra uma análise em massa. Não houve alteração à fórmula de ganho,
ao medidor BS.1770 nem à cache.

### 11.1 Modo efetivo, default-on e migração

- Numa **instalação Android nova** (sem `loudness_mode` e sem escolha `normalize_volume`), o
  modo efetivo é `MEASURED`/Automático: usa as tags ReplayGain quando presentes e mede
  ficheiros locais/cache completos on-demand em segundo plano caso contrário. Não há tarefa de
  análise manual nem ação do utilizador.
- Um `loudness_mode=OFF` explícito ou `normalize_volume=false` é **respeitado** (não há
  relighting por omissão). Um `normalize_volume=true` legacy migra para Automático no Android.
- `REPLAYGAIN` é legacy/desktop. Em hosts com análise medida (`supportsLoudnessAnalysis`,
  Android) migra para `MEASURED`; o desktop mantém tags-only e não liga por omissão.
- `SpotygramApp.changeNormalizeVolume(true)` seleciona `MEASURED` no Android e `REPLAYGAIN` no
  desktop (`migrateLoudnessMode` em `LoudnessPolicy.kt`). `changeLoudnessMode` mantém também o
  flag legacy `normalize_volume` sincronizado (`true` para qualquer modo ≠ `OFF`) e atualiza o
  fluxo antigo, para que não divirja do modo novo.
- O default-on só se aplica quando a plataforma suporta medição
  (`defaultLoudnessEnabled` em `LoudnessPolicy.kt`); sem `loudness_mode` gravado e sem escolha
  legacy, `SpotygramApp.storedLoudnessMode` resolve para o modo automático efetivo.

### 11.2 UI de Definições

- A UI já **não** expõe a ação em massa "Analisar loudness" (progresso/cancelamento/contagens).
  Permanece uma nota curta de que a normalização "corre automaticamente durante a reprodução".
- O diálogo de modo no Android oferece `MEASURED` (apresentado como automático) e Desligado;
  no desktop, Desligado e Tags ReplayGain.

### 11.3 Reprodução e upgrade

- A primeira reprodução de uma faixa em streaming ainda não analisada começa no fallback
  **não positivo** (`fallbackGainTarget`, só pré-amplificação ≤ 0 dB), sem bloqueio.
- Quando a cache TDLib fica completa e é medida, o ganho é re-resolvido e **atualizado** para o
  alvo medido, sem ação do utilizador.
- O crossfade **não** é desativado: o fallback resolvido permite a sobreposição enquanto a
  medição decorre.

### 11.4 Testes

544 testes de desktop, **0 falhas**; `LoudnessModeMigrationTest` cobre os 11 casos de migração
(replaygain→measured com/sem suporte, off/measured preservados, modo em falta com/sem
normalização e default-on: Android novo liga `MEASURED`, escolha explícita/desktop não).

### 11.5 Residual (inalterado)

Rampa de ganho implementada na Fase 2 (§15); álbum medido implementado na Fase 1c (residual de
staleness de membership); parser ReplayGain cobre ID3v2, FLAC, Ogg/Vorbis, Opus (R128) e
MP4/M4A; limiter de segurança na Fase 3 (§16), sem limiter true-peak sample-accurate; validação
em dispositivo/Android Auto continua pendente.

---

## 12. Fase 1a — tags de álbum e modo álbum automático (publicada)

A Fase 1a acrescenta ganho de **álbum** a partir de tags e um modo álbum **automático** na
reprodução. Não altera o medidor BS.1770, a fórmula de ganho medida nem a cache; o álbum
**medido** (agregação de `loudness_albums`) é acrescentado na Fase 1c (§14).

### 12.1 Tags de álbum

- `ReplayGainInfo` passa a transportar `albumGainDb`/`albumPeak` além de `gainDb`/`peak`.
- O parser lê `REPLAYGAIN_ALBUM_GAIN`/`REPLAYGAIN_ALBUM_PEAK` para ID3v2 TXXX (MP3) e Vorbis
  comment (FLAC), a par das tags de faixa já existentes. Valores de álbum são usados apenas
  quando presentes; caso contrário recorre-se às tags de faixa.
- Só a presença de tags de **álbum** (sem tags de faixa) continua a resolver: o ganho efetivo
  de faixa cai para o ganho de álbum (`gainDb = albumGain`). Um ficheiro sem qualquer
  ReplayGain continua `null`/neutro.

### 12.2 Modo álbum automático

- `isAlbumPlayback` (`AlbumGain.kt`) considera modo álbum apenas quando a fila é **sequencial**
  e homogénea: mesma `Album.id` (via `LibraryState.albumIdByTrack`), **sem** shuffle, **sem**
  reverse, **sem** repeat-one, e com **≥2** faixas com álbum não vazio.
- Em modo álbum, `replayGainTarget` usa o par `albumGainDb`/`albumPeak`; caso contrário usa o
  par de faixa. A medição continua **track-level** e tem prioridade sobre as tags.
- Edições e mudanças de modo da fila (adicionar/remover/mover, shuffle/reverse/repeat)
  recalculam o modo e **reaplicam** o ganho atual. Durante um crossfade o refresh continua
  **diferido** (`deferredGainRefresh`) até ao handoff/cancelamento, como na 0.1.64.
- O resultado entra na chave de memoização do `PlaybackGainResolver` (`albumMode`), pelo que
  alternar entre modo álbum e faixa não devolve um alvo estale.
- **Atualização 0.1.98:** esta seleção de ganho de álbum aplica-se apenas ao modo legado
  `REPLAYGAIN` em filas de álbum sequenciais; em `MEASURED`, `albumMode` é efetivamente
  ignorado e cada faixa usa a sua medição/tags por faixa (ver §18).

### 12.3 Motores

- **Desktop (mpv):** `Player.setReplayGainAlbum` seleciona `replaygain=album` vs `track`
  (respeitando `replaygain=no` quando a normalização está desligada); a pré-amplificação e o
  clipping do mpv mantêm-se.
- **Android:** aplica o **alvo resolvido** (álbum ou faixa) pelo caminho medido/Effects já
  existente; não lê tags de álbum diretamente no motor.

### 12.4 Testes

559 testes de desktop, **0 falhas**. Suites relevantes: `AlbumGainTest` (5),
`ReplayGainTest` (13), `PlaybackGainResolverTest` (17), `LoudnessPolicyTest` (17).

### 12.5 Residual

- Tags de álbum também em Ogg/Vorbis, Opus (ReplayGain/R128) e MP4/M4A desde a Fase 1b (§13);
  esta secção descreve apenas o estado da Fase 1a.
- Álbum **medido** (agregação por álbum) é tratado na Fase 1c (§14).
- Rampa de ganho implementada na Fase 2 (§15); limiter de segurança na Fase 3 (§16), sem
  limiter sample-accurate; validação em dispositivo/Android Auto pendente.

## 13. Fase 1b — tags Ogg/Opus e MP4 (publicada)

A Fase 1b alarga o leitor de tags ReplayGain a Ogg/Vorbis, Opus e MP4/M4A, sem alterar o
medidor BS.1770, a fórmula de ganho medida, a cache nem a resolução de reprodução. A medição
on-demand continua a ter prioridade sobre as tags.

### 13.1 Ogg/Vorbis e Opus

- Percorre páginas Ogg do mesmo stream lógico até ao comentário: `OpusTags` para Opus e o
  `vorbis` comment header (tipo 3) para Vorbis.
- Lê `REPLAYGAIN_TRACK_GAIN`/`REPLAYGAIN_TRACK_PEAK` e `REPLAYGAIN_ALBUM_GAIN`/
  `REPLAYGAIN_ALBUM_PEAK` dos Vorbis comments.
- `R128_TRACK_GAIN`/`R128_ALBUM_GAIN` (Q7.8) são convertidos como `raw/256 + 5.0 dB`.
- ReplayGain **explícito** tem prioridade sobre R128: se existir `REPLAYGAIN_*_GAIN` para a
  faixa ou álbum, o valor R128 correspondente é ignorado. Só o ganho de álbum presente faz cair
  o ganho efetivo de faixa para o de álbum.

### 13.2 MP4/M4A

- Navega `moov/udta/meta/ilst` e lê itens freeform (`----`) cujo `mean`/`name` identificam
  `com.apple.iTunes:replaygain_track_gain`, `replaygain_track_peak`, `replaygain_album_gain`
  ou `replaygain_album_peak` (comparação case-insensitive e por sufixo `:chave`).
- Tal como em Ogg/FLAC, um ficheiro **só com tags de álbum** espelha o ganho de álbum no ganho
  efetivo de faixa (`gainDb = albumGain`).

### 13.3 Limites e robustez

- Ogg: pré-leitura limitada a **2 MB**; máximo de **4096** Vorbis comments; páginas/pacotes
  truncados ou com segmentos inválidos devolvem `null` (o CRC não é validado).
- MP4: pré-leitura limitada a **8 MB**; máximo de **8192** átomos; texto freeform limitado a
  **4096 bytes** por `mean`/`name`/`data`.
- Qualquer estrutura malformada (tamanho de átomo inválido, header em falta, offset fora dos
  limites) devolve **sem tags** em vez de lançar ou esgotar memória.

### 13.4 iTunNORM

- `iTunNORM` é **intencionalmente não aplicado**: não há conversão padrão validada por fixture,
  pelo que não se inventa escala. A medição on-demand no Android continua autoritativa e um
  M4A de desktop sem tags ReplayGain fica **sem normalização**.

### 13.5 Testes

576 testes de desktop, **0 falhas**. Suites relevantes: `ReplayGainTest` (13),
`ReplayGainOggTest` (8), `ReplayGainMp4Test` (9).

### 13.6 Residual

- `iTunNORM` por converter (sem fixture/standard fiável).
- MP4 com `moov` além dos 8 MiB não é lido.
- `meta` QuickTime legacy não-full-box não é suportado.
- Álbum **medido** é tratado na Fase 1c (§14).
- Rampa de ganho implementada na Fase 2 (§15); limiter de segurança na Fase 3 (§16), sem
  limiter sample-accurate; validação em dispositivo/Android 15 pendente.

---

## 14. Fase 1c — álbum medido (publicada)

A Fase 1c agrega a loudness medida das faixas num valor **de álbum** e passa a usá-lo no
resolver quando o modo álbum está ativo. Não altera o medidor BS.1770, a fórmula de ganho por
faixa nem a cache de faixas; escreve apenas em `loudness_albums`.

### 14.1 Agregação medida

- **Agregado energy-weighted:** `AlbumLoudness.kt` (`aggregateAlbumLoudness`) calcula
  `10*log10(Σ 10^(lufs/10)*duration / Σ duration)`, com `duration` em segundos e mínimo de 1 s
  por faixa (uma faixa longa pesa proporcionalmente mais do que um interlúdio curto).
- **True peak do álbum:** o **máximo** dos `truePeakDbtp` finitos dos membros (`null` se nenhum
  membro tiver peak finito).
- **Fingerprint de membros:** SHA-256 sobre as linhas ordenadas
  `trackId:contentKey:sourceSize:analysisVersion`, pelo que uma alteração de membership ou de
  payload invalida o registo em cache.
- **Só álbuns completos:** o agregado só é devolvido quando **todas** as faixas têm um registo
  `READY`, `analysisVersion` atual e `lufs` finito; caso contrário é `null` e nada é gravado
  (nunca há agregação parcial).

### 14.2 Persistência e refresh

- `Library.loudnessAlbum(albumId)`/`saveLoudnessAlbum(record)` leem/escrevem `loudness_albums`
  via `LoudnessStore.album`/`upsertAlbum`.
- **`SpotygramApp.refreshAlbumLoudness(albumId)`** (e o helper `refreshAlbumLoudnessIfPossible`)
  recalcula a partir das medições `READY` atuais, grava `account = 0` e chama
  `onGainDataChanged()` no playback (o queue difere durante um crossfade). Se faltar qualquer
  membro, não grava.
- **Gatilhos:** depois de uma análise on-demand ficar `READY`, o álbum da faixa é refrescado e,
  se gravado, o ganho é reaplicado; e, no fim de uma análise em massa, para **todos** os álbuns
  tocados por faixas medidas `READY` (sem notificar por álbum — o refresh de ganho do bulk é
  feito uma vez no fim).

### 14.3 Prioridade no resolver

`PlaybackGainResolver` em modo álbum resolve por esta ordem **no comportamento 0.1.65
(histórico, substituído na 0.1.98 para `MEASURED`)**:

1. **Tags de álbum** (`REPLAYGAIN_ALBUM_*`) — vencem qualquer medição.
2. **Álbum medido** (`loudness_albums`, `READY`/versão atual) — só quando não há tags de álbum.
3. **Faixa** — medição da faixa, tags de faixa e, por fim, fallback não positivo.

A chave de memoização inclui `albumMode`, `albumId`, `albumAnalyzedAt` e `memberFingerprint`,
pelo que um novo registo de álbum (ou mudança de membros) invalida o alvo em cache. Fora do modo
álbum o registo de álbum é ignorado e resolve-se pela faixa.

**Atualização 0.1.98:** em `MEASURED` o resolver **não usa** tags de álbum nem registos
`loudness_albums`; resolve por ordem: medição `READY` atual por faixa → tags ReplayGain por faixa
→ fallback não positivo/pending. Apenas o modo legado `REPLAYGAIN` mantém a prioridade de tags
de álbum em filas de álbum sequenciais.

### 14.4 Testes

**592 testes de desktop, 0 falhas.** `AlbumLoudnessTest` (10) cobre energia ponderada pela
duração, duração zero como 1 s, máximo de true peak, recusa de membros não-`READY`/versão
antiga/LUFS não-finito e fingerprint determinística e sensível à membership;
`PlaybackGainResolverTest` (23) cobre a prioridade tags→medido→faixa, fallback `pending` e
invalidação da memoização por `analyzedAt`/fingerprint.

### 14.5 Residual

- **Membership/fingerprint estale:** a agregação só é recalculada quando um gatilho a pede
  (on-demand `READY`/bulk). Se a membership de um álbum mudar sem uma nova medição, o registo e
  o fingerprint ficam estale até ao próximo `refreshAlbumLoudness`; o resolver não deteta a
  mudança por si.
- `iTunNORM` continua por converter.
- Rampa de ganho implementada na Fase 2 (§15); limiter de segurança na Fase 3 (§16), sem
  limiter true-peak sample-accurate; validação em dispositivo/Android 15 pendente.

---

## 15. Fase 2 — rampa de ganho (publicada)

A Fase 2 elimina os degraus audíveis na aplicação do ganho medido/ReplayGain. Não altera a
fórmula de ganho, o medidor BS.1770, a cache nem a resolução: o alvo resolvido passa a ser
alcançado por uma rampa em vez de aplicado de uma vez.

### 15.1 Rampa

- **Duração e passo:** rampa **linear em dB** de **250 ms** (`GAIN_RAMP_MS`), atualizada a cada
  **20 ms** (`GAIN_RAMP_STEP_MS`). O ganho aplicado nunca ultrapassa os extremos
  (`rampGainDb` faz clamp) e um endpoint não finito é tratado como neutro (0 dB).
- **Helpers puros:** `GainRamp.kt` expõe `rampGainDb(startDb, targetDb, elapsedMs)` e
  `dbToVolumeFactor(db)` (atenuação `10^(db/20)`, sem boost; positivo devolve 1,0). São testáveis
  sem Android/engine.
- **Cancelamento:** `AudioEffects` corre a rampa no looper do `ExoPlayer` com um `generation`
  incremental e callbacks (`Handler.postDelayed` + `removeCallbacks`). Um novo alvo, o disable ou
  o release incrementam a geração e removem o tick pendente, pelo que um tick antigo nunca
  escreve depois de cancelado.

### 15.2 Positivo vs negativo

- **Ganho negativo (≤ 0 dB):** atenuado pelo **volume do motor** (`volumeFactor = 10^(db/20)`,
  `dbToVolumeFactor`), sem depender do boost negativo do OEM.
- **Ganho positivo (> 0 dB):** aplicado pelo **`LoudnessEnhancer`**
  (`setTargetGain(db*100 mB)`); o `volumeFactor` fica em 1,0. Cada passo positivo/negativo é
  composto sem duplicar ganho.
- `onVolumeFactorChanged` é chamado a cada passo. `CrossfadePlayer` reaplica
  `userVolume * crossfadeGain * volumeFactor` por motor (`applyVolumes`); `AndroidPlayer`
  reaplica `baseVolume * volumeFactor` (`applyVolume`). O **envelope de crossfade não muda**:
  a rampa só multiplica o fator de normalização por cima do ganho de fade existente.

### 15.3 Ciclo de vida

- **Reattach de sessão:** ao reattachar (mudança de `audioSessionId`, novo equalizador/enhancer),
  a rampa é retomada a partir do **ganho já aplicado** (`appliedGainDb`) até ao alvo guardado,
  em vez de saltar ou reiniciar de zero.
- **Release:** `AudioEffects.release()` cancela a rampa e remove todos os callbacks do handler;
  nenhum tick tenta escrever num efeito/sessão já libertado.
- **Disable/neutro:** desligar o modo medido cancela a rampa, limpa o alvo, repõe
  `volumeFactor = 1` e notifica o motor para recompor o volume.

### 15.4 Testes

**599 testes de desktop, 0 falhas.** `GainRampTest` (7) cobre endpoints exatos, interpolação
linear em dB, não-overshoot, slope simétrico positivo/negativo, sanitização de `NaN`/infinito e
`dbToVolumeFactor` (atenuação, sem boost).

### 15.5 Residual

- **Limiter de segurança na Fase 3 (§16):** mantém-se o teto estático e acrescenta-se um limiter
  `DynamicsProcessing`; não há limiter true-peak sample-accurate.
- **Boost positivo depende do OEM:** o ganho positivo usa o `LoudnessEnhancer` do dispositivo;
  um OEM sem boost fiável degrada o ganho positivo (o negativo continua pelo volume).
- **Validação em dispositivo pendente:** falta validar a rampa, o boost OEM, Bluetooth e Android
  Auto/Android 15 em hardware real.

---

## 16. Fase 3 — limiter de segurança (publicada)

A Fase 3 acrescenta um **estágio de segurança** contra picos inter-sample quando a normalização
está ligada. Não altera a fórmula de ganho, o medidor BS.1770, a cache nem a rampa: é um efeito
adicional aplicado depois do ganho, por motor/sessão. Não substitui o **teto estático** de true
peak, que continua a limitar o ganho calculado.

### 16.1 Configuração (`LimiterConfig`)

- **`LimiterConfig`** (`LimiterConfig.kt`) transporta `limitDbtp`, `thresholdDbtp`,
  `attackSeconds`, `releaseSeconds` e `ratio`. Os tempos são guardados em **segundos**.
- **`limiterConfig(ceilingDbtp)`** devolve `null` quando o teto é `null` ou não finito (sem
  limiter, mantendo apenas o teto estático). Caso contrário:
  - `limitDbtp = ceilingDbtp.coerceIn(-6, 0)` — teto fora do intervalo é **clampado**;
  - `thresholdDbtp = limitDbtp - 2 dB` — o limiter começa a atuar **abaixo** do teto, para que o
    ratio finito ainda proteja o limite;
  - `attackSeconds` em `[0.001, 0.01]` (omissão 0.005 s), `releaseSeconds` em `[0.05, 0.2]`
    (omissão 0.1 s) e `ratio` em `[10, 40]` (omissão 20).
- As opções de teto da UI (-1/-2/-3/-4/-6 dBTP) caem todas dentro do intervalo válido; o clamp
  só atua em valores fora dele.

### 16.2 Limiter Android (`DynamicsProcessing`, API 28+)

- `AudioEffects` anexa um `DynamicsProcessing` com um `DynamicsProcessing.Limiter` por
  **motor/sessão** quando a normalização está ligada. A API nativa recebe `threshold`, `ratio`,
  `attackMs` e `releaseMs`; o config em segundos é convertido para **milissegundos** na anexação
  (`attackSeconds * 1000`, `releaseSeconds * 1000`).
- O limiter é aplicado a **todos os canais** com `setLimiterAllChannelsTo(stage)` (config
  `VARIANT_FAVOR_FREQUENCY_RESOLUTION`, estágio de limiter ativo).
- Em **API < 28**, sessão inválida (`<= 0`) ou **exceção** na criação do efeito, a anexação é
  abortada e registada (`Log.w`) — o áudio continua a usar o **teto estático** como única guarda.
  Nunca há crash por falta de suporte.
- O ciclo de vida acompanha o resto dos efeitos: `release()`/`releaseLimiter()` desativam e
  libertam o efeito; mudar de configuração reanexa; `setNormalizationLimiter(null)` liberta o
  limiter. O reattach de sessão (novo `audioSessionId`) volta a anexar.
- **Ordem dos efeitos:** o limiter coexiste com `LoudnessEnhancer` e `Equalizer` na mesma sessão;
  a **ordem relativa é definida pelo dispositivo**, não pelo MLib.

### 16.3 Plumbing

- **`Player.setNormalizationLimiter(config: LimiterConfig?)`** entra no contrato do player
  (`Player.kt`); a omissão é no-op, pelo que desktop/mpv não é afetado.
- `AndroidPlayer` encaminha para o `CrossfadePlayer` quando existe (senão para o `AudioEffects`
  único). `CrossfadePlayer` aplica o mesmo config aos **dois motores** (A e B), para que a faixa
  de entrada já esteja protegida na sobreposição.
- `PlaybackQueue` reavalia o limiter quando as definições mudam: em modo `OFF` envia `null` e
  liberta; nos restantes modos envia `limiterConfig(settings.ceilingDbtp)`. É aplicado ao motor
  corrente e reaplicado no fluxo de mudança de definições, a par do ganho.

### 16.4 Âmbito (importante)

- Este é um estágio de segurança **inter-sample**, **não** um limiter true-peak
  sample-accurate: não mede picos inter-sample com oversampling nem garante um teto exato em
  dBTP. O verdadeiro limite de pico continua a ser o **teto estático** aplicado ao ganho.
- A ordem com `LoudnessEnhancer`/`Equalizer` é **definida pelo dispositivo**, pelo que o
  resultado efetivo pode variar entre OEMs e versões de Android.
- O desktop (mpv) não usa este limiter; mantém `replaygain-clip` do mpv.

### 16.5 Testes

**604 testes de desktop, 0 falhas.** `LimiterConfigTest` (5) cobre: config seguro para teto
válido, `null`/`NaN`/`±infinito` sem limiter, clamp de tetos altos/baixos, preservação das
fronteiras 0 e -6 dBTP e `threshold < limit` em todos os tetos testados.

### 16.6 Residual

- **Limiter true-peak sample-accurate:** não implementado; o estágio atual é inter-sample e
  depende do `DynamicsProcessing`.
- **Validação do effect chain em dispositivo:** falta confirmar a ordem/eficácia real com
  `LoudnessEnhancer`/`Equalizer` por OEM, Bluetooth e Android Auto/DHU.
- **Android 15:** validação em hardware real continua pendente.

---

## 17. Fase 4 — CTA-2075 / Android 15 (publicada)

A Fase 4 **não introduz alteração de código**. No **Android 15 (API 35+)** o Media3 **1.8.0**
passa a oferecer a normalização **CTA-2075** do sistema de forma automática, pelo que o MLib a
herda apenas por usar o caminho padrão de renderers.

### 17.1 Ativação automática (Media3 1.8.0)

- O `MediaCodecAudioRenderer` do Media3 **1.8.0** cria/utiliza automaticamente o
  `androidx.media3.exoplayer.mediacodec.LoudnessCodecController` em **API 35+**. Esse controlador
  aplica o `LoudnessCodecController`/`MediaCodec` com os parâmetros de loudness publicados pela
  plataforma (CTA-2075).
- A app usa os **renderers por omissão** (`DefaultRenderersFactory`), **sem** um
  `RenderersFactory` personalizado. Por isso o controlador é criado e ativo **sem qualquer código
  de aplicação**.
- Não existe interruptor a nível da app para ligar/desligar o CTA-2075 sem substituir o renderer;
  o comportamento segue a plataforma e o codec.

### 17.2 Suporte da plataforma

| Situação | CTA-2075 (plataforma) | Comportamento do MLib |
|---|---|---|
| **AAC / xHE-AAC com metadados de loudness embutidos** | Aplicado pela plataforma (API 35+) | Ganho da app (medido/tags) **também** pode aplicar — risco de stacking a validar |
| **AC-4** | **Não** aceite no caminho de plataforma API 35/36 | Recai em tags/medido da app |
| **MP3, FLAC, Opus, PCM** (sem metadados de codec) | Não aplicável | Tags ReplayGain / medição como hoje |
| **AAC/xHE-AAC sem metadados** | Sem efeito | Tags/medido da app |

- Só **AAC/xHE-AAC com metadados de loudness embutidos** beneficiam do CTA-2075 da plataforma.
  **AC-4 não é aceite** no caminho de plataforma da API 35/36.
- Para MP3/FLAC/Opus/PCM (e AAC sem metadados) o resultado mantém-se o atual: tags ReplayGain ou
  loudness medida; sem dados, ganho neutro.
- **Stacking:** numa faixa com metadados, o CTA-2075 da plataforma e o ganho da app podem somar-se.
  Não há, sem renderer personalizado, forma de desligar o CTA-2075 a nível da app; validar
  audivelmente o resultado em **modo Off vs Medido**.

### 17.3 Âmbito e fallback

- **Sem alteração de código** nesta fase: mantêm-se a fórmula de ganho, o medidor BS.1770, a
  cache, a rampa e o limiter das fases anteriores.
- As **tags e a medição** continuam a ser o fallback para **AAC sem metadados**, **não-AAC**
  (MP3/FLAC/Opus/PCM), **AC-4** e **API < 35**.
- O desktop (mpv) e o caminho de análise não são afetados.

### 17.4 Testes e validação

- **API 35+**, AAC/xHE-AAC **com metadados**: reprodução local e cache Telegram; confirmar
  playback e ausência de crash.
- **Sem metadados** e **MP3/FLAC/Opus**: fallback de tags/medido inalterado.
- **API 26–34**: sem class-load nem crash do caminho CTA-2075.
- **Crossfade A/B**: validar ambos os motores; o motor pré-carregado não deve duplicar a aplicação
  nem crashar.
- **App Off vs Medido**: documentar se o CTA-2075 da plataforma é audível e/ou se empilha com o
  ganho da app.

### 17.5 Evidência de pesquisa (breve)

- **Release note do Media3 1.5.0** anunciou o suporte de loudness CTA-2075 no renderer de áudio de
  MediaCodec para Android 15.
- **Código-fonte do Media3 1.8.0**: o `MediaCodecAudioRenderer` instancia/usa o
  `LoudnessCodecController` quando a plataforma o suporta (API 35+), no caminho padrão de
  renderers que a app já usa.

### 17.6 Residual

- **Validação em dispositivo pendente:** stacking CTA-2075 + ganho da app, ausência de crash em
  API 26–34 e comportamento em crossfade A/B por confirmar (ver
  [`DEVICE-VALIDATION.md`](DEVICE-VALIDATION.md)).
- **Sem controlo a nível da app** sobre o CTA-2075 sem um `RenderersFactory` personalizado.

---

## 18. 0.1.98 — normalização medida por faixa e lookahead (publicada em 14-12-2026)

A 0.1.98 corrige a inconsistência entre faixas em filas de álbum/playlists e antecipa a
análise das faixas seguintes para reduzir o fallback inicial e manter transições prontas. Não
altera o medidor BS.1770, a fórmula de ganho, a rampa, o limiter, o CTA-2075 nem o schema.

### 18.1 Normalização medida sempre por faixa

- `LoudnessPolicy` define `DEFAULT_LOUDNESS_TARGET_LUFS = -18f` e
  `LOUDNESS_TARGET_OPTIONS = [-14, -16, -18, -20, -23]`; valores persistidos fora da lista
  caem no alvo por omissão. A UI de Definições lista as cinco opções.
- Em `MEASURED`, `PlaybackGainResolver` ignora `albumMode`, tags ReplayGain de álbum e
  registos `loudness_albums`; cada faixa resolve pela sua medição `READY` atual, depois pelas
  suas tags ReplayGain **por faixa**, depois pelo fallback não positivo/pending.
- O modo legado `REPLAYGAIN` mantém as tags de álbum em filas sequenciais de álbum
  (`LoudnessPolicy.replayGainTarget` só seleciona álbum quando o modo é `REPLAYGAIN`).
- O texto das Definições e do manual EN/PT explica o comportamento por faixa, o alvo -18 LUFS,
  a opção -20 e a análise antecipada das faixas seguintes.

### 18.2 Lookahead e pré-carregamento

- `PlaybackQueue` calcula uma chave de pré-carregamento com faixa atual, até **5** seguintes
  reproduzíveis, fade efetivo, Mix ativo, modo de loudness e repetir-uma; a mesma chave não
  repete pedidos. É reavaliado em início/transição/handoff/skip/edições/mood/append, mudanças de
  definições de normalização/crossfade/Mix e eventos de cursor/posição.
- Pedidos: **loudness** para atual + 5 seguintes; **envelopes** para as 2 seguintes quando o
  crossfade efetivo é > 0 e repetir-uma está desligado; **Mix** para atual + 3 seguintes quando
  a fila Mix está ativa e repetir-uma está desligado. Em repetir-uma a loudness continua a ser
  aquecida e crossfade/Mix são saltados.
- Os envelopes são pedidos **antes** da loudness simples (o pedido de envelope reivindica a
  descodificação partilhada com `requireEnvelope=true`); o `SpotygramApp` tem um **retry
  limitado/deduplicado** (120 tentativas × 25 ms) quando `loudnessInFlight` já está ocupado,
  incluindo o caso de um registo `READY` em cache sem envelope, para não perder o pedido de
  envelope.
- Entram apenas faixas reproduzíveis locais/disponíveis: modo externo, rádio, podcasts e
  entradas não reproduzíveis são ignorados. Os pedidos correm fora da thread principal, são
  fire-and-forget/idempotentes e nunca bloqueiam a reprodução.
- Caches usados (`loudness_tracks`/`loudness_links`/`loudness_albums`, `crossfade_envelopes`,
  `mix_analyses`) já existem e continuam **apenas locais**, não sincronizados nem exportados;
  **schema 23** sem alteração.

### 18.3 Testes e limitações

A suite desktop tem **1386 testes, 0 falhas** (inclui `PlaybackQueuePrefetchTest`,
`LoudnessPolicyTest`, `LoudnessOnDemandTest` e `PlaybackGainResolverTest`). A análise/build
Android e a validação em dispositivo/Android Auto/DHU continuam pendentes. Limitações de
desempenho/qualidade: o lookahead é best-effort para ficheiros prontos; a primeira reprodução
de uma faixa nunca analisada ou saltos rápidos podem mostrar brevemente o fallback até a
medição/rampa atuar; a normalização por faixa não comprime faixas com grande crest/dinâmica.


---

## 19. 0.1.99 — estabilidade do ganho no handoff Mix (publicada em 14-12-2026)

A 0.1.99 corrige quedas de volume no handoff do Mix sem alterar o medidor, a fórmula de
ganho, o limiter nem a curva Mix (o patamar de 0,85 mantém-se; testes notam que a energia
somada na sobreposição pode continuar acima dos extremos, pelo que continua a ser necessária
validação percetiva em dispositivo).

- **Handoff ocupado até à troca:** o handoff mantém-se em estado de transição ocupado durante
  a troca de motor e a transição de media, e só regressa a IDLE depois da troca; o
  pré-carregamento espera pela atualização do cursor; o pré-carregamento/atualização de ganho
  é adiado enquanto existe um mix preparado/ativo.
- **Ganho do handoff:** `applyReplayGain` do handoff nunca aplica o fallback AUTO à faixa a
  entrar; resolve o alvo uma única vez e só o aplica se diferir do ganho já instalado;
  `onGainDataChanged(trackId?)` ignora análise futura de outra faixa. O `CrossfadePlayer`
  protege limpezas de alvo durante mixes preparados/ativos e o `AndroidPlayer` aplica
  imediatamente o primeiro ganho de avanço normal para evitar uma rampa desde a faixa de
  saída.
- **Rampas idempotentes:** `AudioEffects.setGainEnabled` é idempotente; uma rampa em curso
  continua no mesmo alvo, interpola quando o alvo muda, não faz nada quando já está no alvo e
  restaura o ganho aplicado ao reanexar o efeito. Isto evita reinícios/descidas audíveis sem
  alterar a normalização por faixa nem o lookahead da 0.1.98.
- **Testes:** a suite desktop tem **1456 testes, 0 falhas**; a análise/build Android passou na
  release run [`49586342573`](https://github.com/ginjeira/MLib/actions/runs/49586342573) e a
  validação em dispositivo/Android Auto/DHU continua pendente.
