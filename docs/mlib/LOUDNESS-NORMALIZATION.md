# MLib — Normalização de loudness medida (P1)

**Data:** 09-12-2026
**Versão:** 0.1.60 (implementação ao nível da faixa no Android)
**Âmbito:** normalização de loudness medida por faixa para ficheiros locais/offline no
Android, com tags ReplayGain como fallback. Não cobre álbum, limiter dinâmico, desktop,
análise remota/streaming nem validação em dispositivo.

> **Natureza:** este documento descreve o que a 0.1.60 **realmente** faz. O que não está
> implementado está listado explicitamente em [Limitações](#9-limitações-e-follow-ups). O
> histórico da auditoria e os achados NR-01..NR-08 permanecem em
> [`CROSSFADE-NORMALIZATION-AUDIT.md`](CROSSFADE-NORMALIZATION-AUDIT.md).

---

## 1. Modos e definições

A secção **Definições → Qualidade de reprodução** expõe um modo de normalização. É uma
definição **local por dispositivo** (fora de `LibrarySync.settings`) e não é sincronizada.

| Modo | Comportamento |
|---|---|
| **Desligado** (omissão) | Ganho neutro (0 dB). O caminho Legacy/ReplayGain também fica inativo. |
| **Tags ReplayGain** | Usa apenas as tags ReplayGain locais (MP3/FLAC) e a pré-amplificação. |
| **Loudness medida** | Usa a medição em cache; se faltar, recua para as tags ReplayGain; se também faltar, ganho neutro. |

| Definição | Omissão | Opções / intervalo |
|---|---|---|
| Alvo de loudness | **-16 LUFS** | -14 / -16 / -18 / -23 LUFS |
| Teto de true peak | **-1 dBTP** | -1 / -2 / -3 / -4 / -6 dBTP |
| Pré-amplificação | **0 dB** | -12 a +12 dB, passos de 0,5 dB |
| Análise de loudness | — | Tarefa explícita (Android) com progresso e cancelamento |

O modo medido só aparece no Android; no desktop a linha mostra o modo efetivo como ReplayGain
("Android only"). A compatibilidade com a definição antiga mantém-se: se `normalize_volume`
estiver ligado e não houver `loudness_mode`, o modo é `REPLAYGAIN`.

---

## 2. Pipeline

```
ficheiro local/offline
  └─ Android: MediaExtractor + MediaCodec (ou raw PCM para WAV)
       └─ LoudnessMeter (BS.1770 LUFS + true peak 4x)
            └─ LoudnessStore (cache SQLite, schema 16)
                 └─ PlaybackGainResolver (medido → ReplayGain → neutro)
                      └─ PlaybackQueue (pré-carga/ganho por motor)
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
- `loudness_albums` — tabela reservada para álbum (ainda sem cálculo/UI; ver limitações).

A identidade do payload (`loudnessContentKey`) é `fk:<fileKey>` quando existe uma chave de
ficheiro Telegram, senão `sha256:<hash>` do conteúdo.

### 2.3 Resolução do ganho na reprodução

`PlaybackGainResolver.load(trackId)` é **read-only**. Só usa uma medição quando:

- o estado é `READY`;
- `analysisVersion` é a versão atual do contrato (`LOUDNESS_ANALYSIS_VERSION = 1`);
- o tamanho e o mtime do ficheiro coincidem com os guardados.

Qualquer outro caso recua para as tags ReplayGain e, por fim, para um alvo neutro resolvido
(para uma faixa conhecida sem dados não bloquear o crossfade). O `PlaybackQueue` usa este
resolver para o ganho da faixa ativa e para a pré-carga da faixa seguinte (contrato de
ganho/timing da 0.1.58, mantido).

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
- O parser de tags ReplayGain continua limitado a ID3v2 (MP3) e Vorbis comment (FLAC); para o
  modo medido, M4A/MP4/OGG/Opus/WAV são analisados diretamente.

O true peak tem transitórios nas fronteiras (zero-padding), pelo que inícios/fins abruptos
podem mostrar o impulso habitual do filtro.

---

## 5. Cache, invalidação e não-mutação

- **Schema 16** acrescenta `loudness_tracks`, `loudness_links` e `loudness_albums`
  (`Library.kt`, `createLoudnessStorage`).
- A cache é invalidada quando o tamanho ou o mtime do ficheiro mudam, ou quando
  `analysis_version` não é a atual. `LoudnessStore.deleteStale()` remove linhas de versões
  antigas do contrato.
- Uma seleção de análise só faz skip de um registo `READY` com a versão atual e tamanho/mtime
  coincidentes; `PENDING`, `ERROR`, `UNSUPPORTED` e desatualizados voltam a ser analisados.
- **A análise nunca escreve no ficheiro de media.** Lê bytes/descodifica para PCM em memória e
  grava apenas o resultado na base de dados local. Não altera tags, caminho, tamanho nem hash.
- A cache é local ao dispositivo e não faz parte do CloudSync.

---

## 6. Tarefa em segundo plano

- **`LoudnessService`** (`LoudnessService.kt`) é um serviço em foreground do tipo `dataSync`,
  arrancado pela ação explícita da UI. Mostra uma notificação de progresso com **cancelar** e
  uma notificação de conclusão (ou de falha).
- **`LoudnessJob.selectLoudnessCandidates`** escolhe faixas com caminho não vazio cujo
  ficheiro existe, deduplicando por payload (`fk:<fileKey>` ou caminho canónico) e ignorando
  medições `READY` atuais e correspondentes ao ficheiro.
- **`SpotygramApp.runLoudnessJob`** executa a análise em `Dispatchers.IO`, publica o estado
  (`Idle`/`Running`/`Done`/`Failed`) e grava cada resultado na cache. Cancelar interrompe a
  análise; a thread de análise observa a interrupção.
- A conclusão não altera o modo de reprodução nem liga a normalização — a análise e a aplicação
  de ganho são passos separados e explícitos.

---

## 7. Testes

| Teste | Cobertura |
|---|---|
| `LoudnessMeterTest` | K-weighting, LUFS com gating, true peak, taxas/canais suportados. |
| `LoudnessPolicyTest` | Fórmula de ganho, teto, preamp, clamps, fallback, modo Off. |
| `LoudnessStoreTest` | Upsert/leitura, links por faixa, contagem por estado, invalidação por versão. |
| `LoudnessJobSelectionTest` | Seleção/deduplicação de candidatos e skip de registos atuais. |
| `PlaybackGainResolverTest` | Medido → ReplayGain → neutro, validação de tamanho/mtime/versão. |
| `ReplayGainReadinessTest` | Contrato de prontidão de ganho no crossfade com o novo resolver. |

Contagem local no branch: **52 testes de servidor + 397 de desktop**. O baseline Android
(assemble/lint) corre em CI; a validação de áudio em dispositivo não é feita por estes testes.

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

1. **Ganho de álbum** — a tabela `loudness_albums` existe, mas não há cálculo nem UI de ganho
   por álbum. A normalização é **track-level only**.
2. **Limiter dinâmico / true-peak** — existe apenas o **teto estático** de true peak; não há
   limiter dinâmico nem processamento sample-accurate de limitação.
3. **Ganho medido no desktop** — o desktop continua a depender das tags via mpv; não há
   medição nem aplicação de ganho medido no desktop.
4. **Análise remota/streaming** — só ficheiros locais/offline; faixas em streaming ou cache
   temporária não são medidas.
5. **Validação em dispositivo/Android Auto** — falta validar LUFS/true peak medidos, ganho
   aplicado por OEM, Bluetooth e Android Auto/DHU. Checklist: [`DEVICE-VALIDATION.md`](DEVICE-VALIDATION.md).
6. **Instrumentation Android** (NR-06) continua pendente.

Estas limitações devem ser refletidas no changelog e na documentação de estado até serem
fechadas.
