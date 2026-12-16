# MLib — Normalização de loudness

**Data:** 16-12-2026
**Versão:** 0.2.3 publicada em 16-12-2026 (versionCode 2003; tag `v0.2.3` em/a partir de `57e2be7`, release run `49821290198`, https://github.com/ginjeira/MLib/releases/tag/v0.2.3; 121 suites / 1630 testes desktop, 0 falhas; sem alterações à normalização/DSP face à 0.2.2; validação em dispositivo pendente). 0.2.2 publicada em 16-12-2026 (versionCode 2002; tag `v0.2.2` em/a partir de `a70e5f2`, release run `49801790085`, https://github.com/ginjeira/MLib/releases/tag/v0.2.2; 121 suites / 1622 testes desktop, 0 falhas; sem alterações à normalização/DSP face à 0.2.1; validação em dispositivo pendente). 0.2.1 publicada em 16-12-2026 (versionCode 2001; tag `v0.2.1` em/a partir de `b4cd7d7`, release run `49690886903`, https://github.com/ginjeira/MLib/releases/tag/v0.2.1; 1570 testes desktop, 0 falhas). 0.2.0 publicada em 14-12-2026 (versionCode 2000; tag `v0.2.0` em/a partir de `a06c1cc`, release run `49677937304`); 0.1.99 e 0.1.65–0.1.98 publicadas em 11–14-12-2026.
**Âmbito:** medição de loudness/true peak, política de ganho, DSP unificado de reprodução (EQ, ganho, limiter true-peak), fallback ReplayGain, cache local, retries, CTA-2075/Android 15, análise de batida Mix/gapless/phase-lock (0.2.1) e limitações. A normalização medida e o DSP existem apenas no Android; desktop e servidor mantêm ReplayGain legado via mpv.

> **Natureza:** este documento descreve o comportamento atual da 0.2.1 publicada em 16-12-2026, mantido sem alterações na 0.2.2 e na 0.2.3 publicadas em 16-12-2026, sobre a arquitetura de normalização publicada na 0.2.0. Substitui as descrições antigas baseadas apenas no teto estático de true peak, `LoudnessEnhancer`, `DynamicsProcessing` e `Equalizer` do sistema, que foram removidos do caminho de reprodução. Também substitui as afirmações antigas de envelope Mix limitado aos primeiros 60 s/hop de 10 ms, tolerâncias Mix de ±300 ms/±100 ms e testes de fase de 55 ms: a 0.2.1 usa análise de faixa completa a 5 ms (limite 20 min), tolerâncias 12/40/90/20 ms e phase-lock ±2%. O histórico detalhado das fases 0.1.60–0.2.0 permanece no registo de decisões ([`DECISIONS.md`](DECISIONS.md)) e na auditoria ([`CROSSFADE-NORMALIZATION-AUDIT.md`](CROSSFADE-NORMALIZATION-AUDIT.md)).

---

## 1. Modos e definições

A secção **Definições → Reprodução e áudio** controla a normalização. É uma definição **local por dispositivo** (fora de `LibrarySync.settings`) e não é sincronizada.

| Modo | Comportamento |
|---|---|
| **Desligado** | Ganho neutro 0 dB, limiter desligado e DSP em bypass verdadeiro (sem latência nem clamp). O caminho Legacy/ReplayGain fica inativo. |
| **Automático** (omissão em Android novo) | `MEASURED`: medição on-demand por faixa do ficheiro completo; tags ReplayGain **por faixa** como fallback quando falta a medição. |
| **Tags ReplayGain** | Modo legado/desktop: usa apenas tags ReplayGain locais e pré-amplificação; em filas de álbum sequenciais pode usar tags de álbum. |
| **Loudness medida** | Medição por faixa em cache; se faltar, recua para tags ReplayGain **por faixa** (ignora tags/registos de álbum); se também faltar ou for terminalmente inutilizável, usa o fallback seguro de -6 dB. |

| Definição | Omissão | Opções / intervalo |
|---|---|---|
| Alvo de loudness | **-18 LUFS** | -14 / -16 / -18 / -20 / -23 LUFS |
| Teto de true peak | **-1 dBTP** | -1 / -2 / -3 / -4 / -6 dBTP |
| Pré-amplificação | **0 dB** | -12 a +12 dB, passos de 0,5 dB |
| Análise de loudness | — | Automática (Android), sem tarefa manual |

O modo medido só existe no Android; no desktop a linha mostra o modo efetivo como ReplayGain ("Android only"). Numa instalação Android nova sem `loudness_mode` nem escolha `normalize_volume`, o modo efetivo é `MEASURED`/Automático. Um `loudness_mode=OFF` explícito ou `normalize_volume=false` é respeitado; `normalize_volume=true` legacy migra para Automático no Android. `REPLAYGAIN` migra para `MEASURED` em hosts com medição; no desktop mantém tags-only. `changeLoudnessMode` mantém o flag legacy `normalize_volume` sincronizado.

Em `MEASURED`, a normalização é **sempre por faixa e independente**, mesmo em filas de álbum: registos `loudness_albums` e tags ReplayGain de álbum são ignorados. O modo legado `REPLAYGAIN` mantém o comportamento de tags de álbum em filas sequenciais.

---

## 2. Pipeline

```
ficheiro local ou cache TDLib COMPLETA (nunca parcial; caminho endurecido)
  └─ AndroidLoudnessAnalyzer: MediaExtractor + MediaCodec (ou PCM cru/WAV)
       └─ LoudnessDecode: PCM 8/16/24/32/float, WAV header, frames parciais,
          remap/canonicalização de canais, taxas >= 8 kHz, timeline gapless
          (trim MP3 LAME/Xing, Opus pre-skip, MP4 iTunSMPB/HE-AAC core rate)
            └─ LoudnessMeter (BS.1770-4 + true peak 4x) + EnvelopeMeter + MixAnalyzer v2
                 (faixa completa, 5 ms hop, multibanda 30-150/150-2k/>2k/full, limite 20 min)
                 └─ LoudnessAnalyzeOutcome (Success / Unsupported / Retryable)
                      └─ LoudnessStore (cache local; analysis_version 2)
                         + MixAnalysisStore (cache local; MIX_ANALYSIS_VERSION 2)
                           └─ PlaybackGainResolver (medido → ReplayGain → fallback -6 dB → neutro)
                                └─ PlaybackQueue (ganho por faixa, pré-carga, lookahead)
                                     └─ GainAudioProcessor / NormalizationDsp por motor
                                          (EQ Q=1 + preamp → ganho linear → limiter true-peak)
                                           └─ GainRenderersFactory → AudioTrack PCM16LE
```

### 2.1 Medição e descodificação

- **`AndroidLoudnessAnalyzer`** (`AndroidLoudness.kt`) abre o ficheiro com `MediaExtractor`. Tracks `audio/raw` (WAV/PCM) são lidos diretamente; os restantes são descodificados com `MediaCodec`. Nunca carrega o ficheiro inteiro: alimenta o medidor em blocos.
- **Formatos PCM suportados:** 8/16/24/32-bit inteiro e float32 (`LoudnessPcmEncoding`), incluindo variantes big-endian no DSP Android. Cabeçalhos **RIFF/WAVE** são analisados quando necessário para inferir codificação (por exemplo 24-bit/float) quando a plataforma omite `KEY_PCM_ENCODING`; o header WAV é autoritativo para PCM cru.
- **Frames parciais:** bytes incompletos no fim de um buffer de entrada são transportados (`LoudnessPcmDecoder.residual`) para o buffer seguinte, preservando o alinhamento de canais/amostras.
- **Taxas de amostragem:** o `LoudnessMeter` suporta qualquer taxa **>= 8 kHz** (`LOUDNESS_MIN_SAMPLE_RATE`). Os conjuntos de coeficientes BS.1770 exatos de **44,1 kHz e 48 kHz** são mantidos; as restantes taxas derivam os dois biquads K-weighting do protótipo analógico BS.1770, nunca reutilizando silenciosamente coeficientes de 48 kHz.
- **Canais:** os medidores partilham `LoudnessChannelRemapper`. Mono (1), estéreo (2) e 5.1 WAVE (6: L, R, C, LFE, Ls, Rs) mantêm o layout exato; 3–8 canais são mapeados para o leito canónico de 6 canais usando `KEY_CHANNEL_MASK`/máscara WAVE extensível quando a contagem coincide (posições em falta ficam silenciosas; papéis duplicados são dobrados com fator equal-power); mais de 8 canais são misturados para estéreo com coeficientes limitados e LFE ignorado (peso BS.1770 zero). `wavChannelMaskToAndroid` converte máscaras WAVE para bits Android.
- **Sanitização:** amostras `NaN`/`±Infinity` são tratadas como zero na medição e no DSP, para que uma amostra inválida não envenene LUFS, true peak ou energia.
- **Loudness:** `LoudnessMeter` aplica K-weighting BS.1770-4 e calcula LUFS integrado em blocos de 400 ms com hops de 100 ms; gating absoluto (-70 LUFS) e relativo (-10 LU abaixo da média com gating absoluto). Pesos de canal: mono 1,0; estéreo 1,0/1,0; 5.1 L/R/C = 1,0, LFE = 0, Ls/Rs = 1,41.
- **True peak da medição:** FIR polyphase de 4x com 129 taps e janela Blackman, medido sobre o sinal de entrada cru (não K-weighted). O `flush()` inclui todas as quatro fases sobreamostradas da amostra final, medindo corretamente a **cauda final** de true peak. Fronteiras abruptas usam zero-padding e podem mostrar o transiente habitual do filtro.
- **Resultado:** `LoudnessAnalysis` com `lufs`, `truePeakDbtp`, `samplePeakDbfs`, `blockCount`, `sampleRate`, `channels`, `analysisVersion` (atual **2**), `envelope` e `mix` opcionais.
- **Outcome estruturado:** `Platform.analyzeLoudnessOutcome` devolve `LoudnessAnalyzeOutcome.Success`, `Unsupported` (recipiente/codec/formato/taxa/codificação permanente não suportados, sem track de áudio, mime inválido) ou `Retryable` (ficheiro em falta/mudança, interrupção, I/O, stall/erro transitório do descodificador). O default do `Platform` embrulha `analyzeLoudness` para hosts/fakes antigos.

### 2.2 Cache e versão de análise

`LoudnessStore` guarda resultados em SQLite. **O schema da biblioteca mantém-se 24**; as tabelas de loudness não mudaram de estrutura.

- `loudness_tracks` — resultado por payload (`content_key`, LUFS, true peak, sample peak, `analysis_version`, `analyzed_at`, `status`, `error`, tamanho/mtime da origem).
- `loudness_links` — `track_id → content_key`.
- `loudness_albums` — agregado de álbum legado (energy-weighted, true peak máximo, fingerprint de membros); mantido para compatibilidade, ignorado no resolver `MEASURED` desde a 0.1.98.

A identidade do payload (`loudnessContentKey`) é `fk:<fileKey>` quando existe chave Telegram, senão `sha256:<hash>`. **`LOUDNESS_ANALYSIS_VERSION = 2`** invalida registos antigos (versão 1): são reanalisados on-demand e as linhas obsoletas são limpas na abertura da biblioteca (`LoudnessStore.deleteStale()` em `Library.onOpen`). Registos `fk:`/`sha256:` sobrevivem a mudança de mtime; registos só por caminho exigem tamanho e mtime coincidentes. A cache é local ao dispositivo e nunca entra no CloudSync/exportação.

A cache local de beat/Mix `mix_analyses` (schema 22, mantido no schema **24**) usa **`MIX_ANALYSIS_VERSION = 2`** a partir da 0.2.1: linhas de versões anteriores são apagadas na abertura (`createMixAnalysisStorage`/`deleteStale`) e registos stale são rejeitados/reanalisados on-demand, pelo que a análise multibanda de faixa completa substitui a grelha antiga de 60 s/10 ms. Continua a ser apenas local (sem exportação, CloudSync ou `LibrarySync`); o schema permanece 24 e o formato de sync permanece 6.

### 2.3 Fontes, retries e conclusão de ficheiro

- **Fonte completa:** `loudnessSourceFile` escolhe o caminho local válido ou um estado TDLib **completo** cujo ficheiro existe e cujo tamanho coincide; ficheiros parciais/crescentes nunca são medidos. O tratamento de caminhos de origem é endurecido e compara caminhos canónicos.
- **On-demand:** `SpotygramApp.requestTrackLoudness`/`ensureTrackLoudness` medem fora da main thread em `Dispatchers.IO`, com `Mutex` de análise e `loudnessInFlight` para colapsar pedidos concorrentes. O mesmo payload nunca é medido duas vezes em simultâneo.
- **UNSUPPORTED terminal vs ERROR transitório:** `UNSUPPORTED` atual (mesmo payload, tamanho/mtime e versão 2) é terminal e não volta a ser medido até o payload/versão mudar. `ERROR` (Retryable ou exceção) é tentado até **3 vezes** por fingerprint de payload; depois aplica um **cooldown de 60 s**, após o qual o orçamento é renovado (evita ficar permanentemente preso por um stall transitório). A conclusão `UNSUPPORTED` notifica a reprodução para largar o estado `pending`.
- **Streaming/ficheiro em falta:** uma fonte ausente/parcial ou falha retryable agenda um **backoff limitado e cancelável** (tentativas até 16, atraso exponencial 50 ms → 2 s, janela máxima de 30 s), cancelado quando o modo sai de `MEASURED`, quando a faixa é apagada ou quando o ficheiro conclui.
- **Conclusão de ficheiro:** `handleFileComplete` liga o caminho ao track por **file id TDLib**, independentemente de uma divergência entre o tamanho do catálogo e os bytes finais; invalida envelope/Mix, cancela retries, incrementa a revisão de disponibilidade e pede análise mesmo quando o caminho já estava ligado ou o tamanho do catálogo diferia.
- **Prefetch:** a chave de lookahead inclui `loudnessAvailabilityKey` (caminho, tamanho, disponibilidade, fileKey, tamanho local, estado TDLib, retry agendado e revisão), pelo que uma mudança de disponibilidade/conclusão volta a pedir análise. O lookahead aquece a faixa atual + 5 seguintes para loudness, 2 seguintes para envelopes (fade ativo, fora de repetir-uma) e atual + 3 para Mix (fila Mix, fora de repetir-uma); envelopes são pedidos antes da loudness simples.

---

## 3. Política de ganho

### 3.1 Medido

```
gainDb = min(targetLufs + preampDb - lufs, ceilingDbtp - truePeakDbtp + limiterHeadroomDb)
gainDb = clamp(gainDb, -30, +12)
```

- `limiterHeadroomDb` é **+6 dB** apenas em `MEASURED` com um limiter válido (`limiterHeadroomFor(mode, ceilingDbtp)` / `limiterConfig(ceilingDbtp) != null`); é **0 dB** quando o limiter está desligado ou noutros modos. Assim, faixas dinâmicas/baixas podem ser levantadas até +6 dB além do teto estático quando o limiter do DSP está ativo para controlar os picos; sem limiter o cap estático `ceiling - truePeak` mantém-se.
- Sem `truePeakDbtp` finito não há boost (`<= 0 dB`). Sem `lufs` finito (silêncio, entrada curta, NaN) ou `targetLufs` não finito, a medição não resolve.
- `ceilingDbtp`/`preampDb` não finitos caem em -1 dBTP / 0 dB.

### 3.2 Fallback ReplayGain

`replayGainTarget` usa o ganho **por faixa** (`ReplayGainInfo.trackGainDb`) e o pico linear por faixa. Em `MEASURED`, um ficheiro só com tags de álbum não tem `trackGainDb` e permanece não resolvido (nunca aplica o ganho de álbum como se fosse de faixa); apenas o modo legado `REPLAYGAIN` pode selecionar `albumGainDb`/`albumPeak` em filas de álbum sequenciais. Em `MEASURED`, a referência ReplayGain de **-18 LUFS** é corrigida para o alvo escolhido (`+ targetLufs - (-18)`); o modo legado mantém o ganho cru da tag. O pico aplica `ceiling - 20*log10(peak) + limiterHeadroomDb`; sem pico válido não há boost. O resultado é limitado a `[-30, +12]` dB. O parser cobre ID3v2 (MP3), Vorbis comment (FLAC/Ogg), Opus (`OpusTags`, `R128_*` Q7.8) e MP4/M4A (freeform).

### 3.3 Fallback seguro -6 dB

Quando não há medição nem ReplayGain utilizável — faixa desconhecida, pendente, `UNSUPPORTED` terminal ou falha após cooldown — o resolver devolve `fallbackGainTarget`: **`DEFAULT_UNKNOWN_FALLBACK_DB = -6 dB`** mais apenas pré-amplificação não positiva, limitado a `[-30, 0]` dB. Nunca há um 0 dB bruto em faixa desconhecida, evitando um "blast" de nível; o alvo é resolvido, permite crossfade e pode ser atualizado quando a análise chega. O `GainAudioProcessor` usa o mesmo `normalizationFallbackGainDb()` como default seguro de motor pré-carregado, e o `PlaybackQueue` normaliza um ganho nulo/não finito com `normalizationTargetGainDb(gain, preamp)`.

### 3.4 Fontes e pending

`GainSource`: `MEASURED`, `REPLAYGAIN`, `NEUTRAL`, `FALLBACK`. `PlaybackGainResolver` é read-only e independente do caminho: procura a ligação da faixa e depois `fk:<fileKey>`, aceita uma medição quando `READY`/versão 2/fresca, e usa o tamanho real local ou o tamanho do catálogo quando conhecido (tamanho de catálogo estale é aceite para streaming). Um registo `UNSUPPORTED` atual resolve fallback com `pending=false`; um `ERROR` atual mantém `pending=true` (retry possível); `READY` corrente é final. Uma faixa conhecida devolve sempre `Ready`; só identidade inexistente devolve `NotReady`.

---

## 4. DSP unificado de reprodução

Toda a normalização aplicada (ganho positivo **e** negativo), o equalizador e o limiter vivem numa única cadeia `NormalizationDsp` por motor, antes do `AudioTrack`. Não é anexado nenhum efeito de sessão Android (`Equalizer`, `LoudnessEnhancer`, `DynamicsProcessing`).

### 4.1 Ordem do sinal (`NormalizationDsp`)

1. **Equalizador** opcional: banda peaking biquad por banda com **Q = 1,0** a partir de `EqualizerCurve`, com **pré-amplificação** antes das bandas (ganho limitado a ±12 dB por banda, preamp -60..+24 dB). A curva é publicada atomicamente e o estado dos biquads é reiniciado ao mudar a curva; o EQ corre **antes** do ganho e do limiter, pelo que um boost de EQ não pode contornar o teto.
2. **Ganho linear** (positivo ou negativo), rampeado em ~20 ms quando o alvo muda após já ter processado áudio; o primeiro bloco usa o alvo diretamente. Valores não finitos são sanitizados e limitados a ±1e30.
3. **Limiter lookahead true-peak:** estimador de picos inter-sample **4x sobreamostrado** com kernel sinc janelado (**12 taps**, Hann) usando amostras vizinhas através de fronteiras de chunk, com **lookahead de 6 frames**; a saída é atrasada `lookaheadFrames` (≈5 ms a 48 kHz por omissão, `lookaheadMs=5`) para antecipar picos. O teto aplicado é `ceilingDbtp - NORMALIZATION_LIMITER_SAFETY_MARGIN_DB` (**0,25 dB**). O envelope é ligado aos canais (linked), com ataque instantâneo e release exponencial (`releaseMs=80` por omissão). O limiter é o último estágio antes do output do chamador.

`NormalizationDspConfig` inclui `sampleRate`, `channels`, `gainDb`, `ceilingDbtp`, `lookaheadMs`, `releaseMs`, `limiterEnabled`; taxas 1..384 kHz e canais 1..32 são saneados. `reset()` limpa delay/limiter/filtros/rampa preservando alvos/curva; `drain()`/`flush()` libertam os frames atrasados (o processamento EOS inclui a cauda). O processamento é invariável ao tamanho do chunk: dividir a entrada em chunks diferentes produz a mesma saída total.

### 4.2 Limiter desligado / bypass

- `limiterEnabled=false` com ganho 0 dB e sem delay pendente: PCM passa **inalterado**, sem clamp e com **latência zero** (EQ causal, se configurado, continua a aplicar-se). Com ganho não-zero, o ganho linear é aplicado **sem limiter/clamp**.
- Desligar o limiter a meio do stream liberta primeiro os frames pendentes em ordem (podendo devolver mais frames do que a entrada nessa única chamada); voltar a ligar inicia uma janela de lookahead nova. `flushDelayBypass` garante que nenhum frame é perdido ou reordenado.
- Normalização **OFF**, reprodução externa, rádio e podcasts usam bypass verdadeiro: ganho 0 dB, limiter desligado, sem latência e sem clamping. `PlaybackQueue` reafirma o bypass em modo externo mesmo quando as definições mudam, mantendo a configuração guardada para a próxima reprodução de música. O `AndroidPlayer` no caminho de motor único aplica o mesmo bypass a `playExternal`.

### 4.3 Adaptador Android (`GainAudioProcessor`)

`GainAudioProcessor` é um `AudioProcessor` Media3 (BaseAudioProcessor) por motor, inserido na cadeia do `DefaultAudioSink` depois da conversão para PCM16 e antes dos processadores de silêncio/Sonic. Aceita PCM linear de entrada — no caminho normal ExoPlayer é PCM16LE, e também converte PCM8/16/24/32-bit e variantes big-endian/float — e emite sempre **PCM16 little-endian** à mesma taxa/canais. Suporta 1..8 canais; formatos não suportados devolvem `AudioFormat.NOT_SET` em `onConfigure` e passam sem falhar a reprodução.

- **Frames parciais:** bytes de um frame dividido entre buffers de entrada são transportados (`pendingBytes`); no EOS um frame final incompleto é completado com zero-padding no máximo de um frame.
- **EOS:** `onQueueEndOfStream` marca EOS; `isEnded()` só fica verdadeiro depois de drenar o lookahead e emitir o buffer final (`isEnded`/`queueInput` chamam `drainEndOfStream`), garantindo que o total de frames de saída coincide com a entrada.
- **Default seguro:** o ganho inicial é `normalizationFallbackGainDb()` (-6 dB), não 0 dB; um motor pré-carregado sem alvo nunca arranca em unity/boost. `setLimiterConfig(null)` desliga o limiter; config não nulo ativa-o no teto configurado/default. `setGainDb`, `setCeilingDbtp`, `setLimiterEnabled`, `setEqualizerCurve` são thread-safe (voláteis/sincronizados) e aplicados antes de cada chunk.
- **Limpeza:** `onFlush` reinicia o DSP preservando alvos/curva (reutiliza se taxa/canais coincidem); `onReset` liberta o DSP e o formato ativo.

### 4.4 Renderers e desativação do CTA-2075

`GainRenderersFactory` substitui o renderer de áudio por motor:

- `buildAudioSink` usa `DefaultAudioSink` com `setEnableFloatOutput(false)` (o caminho float do Media3 1.8 omite a cadeia personalizada de processadores; manter PCM16 garante que o `GainAudioProcessor`/limiter estão sempre na cadeia), `setEnableAudioTrackPlaybackParams` e `setAudioProcessors(arrayOf(gainAudioProcessor))`.
- `buildAudioRenderers` constrói `MediaCodecAudioRenderer` com o construtor de 8 argumentos e passa **`null`** como `LoudnessCodecController`. Em **Android 15 (API 35+)**, o construtor de 7 argumentos do Media3 1.8 criaria automaticamente um `LoudnessCodecController` e registaria o descodificador com `android.media.LoudnessCodecController`, aplicando CTA-2075/DRC da plataforma **por cima** do DSP da app. Media3 1.8 faz null-check do controlador em `MediaCodecAudioRenderer.setAudioSessionId`/`onRelease`, `MediaCodecAdapter.Configuration` e nos adaptadores síncrono/assíncrono; passar `null` desliga limpo o controlador da plataforma em todas as APIs, preservando seleção de codec, formato de saída e restante comportamento. Não há, portanto, **tratamento CTA-2075 da plataforma** que possa duplicar a normalização da app.

`AudioEffects` é a camada de controlo por motor: encaminha ganho/EQ/limiter para o `GainAudioProcessor`, mantém a rampa de 250 ms (20 ms step, continua a partir do ganho aplicado, interpola em mudança de alvo, no-op no alvo, restaura após reattach) e preserva a compatibilidade do ganho ReplayGain legado. `AudioEffects.volumeFactor` fica em 1,0; o volume do motor é apenas `userVolume × crossfadeGain`. `CrossfadePlayer` aplica o mesmo ganho/EQ/limiter aos dois motores A/B; o fallback de motor único em `PlaybackService`/`AndroidPlayer` recebe também o seu `GainAudioProcessor` e o `GainRenderersFactory`.

---

## 5. Reprodução, pré-carga e Mix

- `PlaybackQueue` resolve o ganho da faixa ativa e da pré-carga seguinte, aplica o alvo ao motor e rampa-o; durante handoff/Mix o ganho resolvido é preservado sem aplicar fallback nem reiniciar a rampa na faixa a entrar. O primeiro avanço normal no Android aplica o primeiro ganho imediatamente.
- O ganho nunca é aplicado pelo volume do motor: `CrossfadePlayer.applyVolumes` usa `userVolume × crossfadeGain` e o DSP trata do resto, incluindo ganho positivo, negativo e EQ.
- Motores pré-carregados começam no fallback seguro -6 dB; `clear`/`preload` são guardados. Rádio/podcasts externos ficam em bypass.
- Desktop: `Player.setReplayGainAlbum`/mpv `replaygain` continuam o caminho legado; não há medição nem DSP no desktop.

### 5.1 Sincronização de batida Mix, gapless e phase-lock (0.2.1)

- **Análise S1 (MixAnalysis versão 2):** `MixAnalyzer` analisa a faixa completa até 20 min (`MIX_ANALYSIS_MAX_ENVELOPE_MS`), com envelope de 5 ms de hop, janelas Hann centradas e crescimento preguiçoso de memória; filtros biquad multibanda por canal que preservam energia (kick 30–150 Hz, mid 150–2000 Hz, agudo >2 kHz e full), fluxo positivo com compressão logarítmica, peak picking adaptativo e refinamento sub-frame parabólico; autocorrelação/comb/harmónicos de faixa completa e mínimos quadrados ponderados de período/fase sobre picos ativos (reduz a deriva de extrapolação em cues tardios, incluindo um caso de 3 min dentro de 10 ms); região ativa/intros/outros; acentos/novidade de downbeat 4/4 melhorados; potência média por canal para estéreo anti-fase e multicanal. Testes cobrem sincopado, suave, anti-fase, desequilíbrio de canais, potência e deriva de tempo.
- **Timeline gapless:** helpers/parsers partilhados fazem trim de MP3 LAME/Xing (incluindo CRC), pre-skip de Ogg Opus e MP4 iTunSMPB com escala da taxa core de HE-AAC a partir de MP4/ASC ou fallback da entrada. O Android usa as chaves `encoder-delay`/`encoder-padding` (chaves literais para evitar `InlinedApi` em API 30) e PTS negativos/trimmers, evita trim duplo e aplica o mesmo corte aos sinks de Loudness/Envelope/Mix. O trim depende dos metadados do descodificador/contentor; o trim silencioso do descodificador ainda requer validação em dispositivo.
- **Execução S2:** o planeador aperta a tolerância de atraso de 100 ms para 12 ms; o agendador usa tolerância/passo de 8 ms, esperas residuais exatas e 40 ms de graça para atraso do dispatcher; a espera prévia de ganho é movida para antes da janela crítica e recalculada após a espera; CF-01 com ganho não resolvido continua a saltar a sobreposição e o fallback volta a buscar o item seguinte; `begin` limita entrada a ±40 ms, saída a ±90 ms e seek a 20 ms, rejeitando limpo com fallback quando fora.
- **Phase-lock:** `MixPhaseLock` é puro, amortecido e com deadband, limitado a ±2%; calcula o erro da entrada face ao alvo derivado da posição real da saída, mantém durante stall/buffering e decai suavemente perto do handoff. O `CrossfadePlayer` monitoriza a cada 20 ms e ajusta apenas a velocidade da faixa a entrar (`userSpeed * ratio * (1 + correction)`, pitch 1), nunca antes de o relógio da entrada avançar; restaura os parâmetros exatos do utilizador no handoff/cancelamento/stop/seek/pré-carregamento/erro. Diagnósticos registam BPM/confiança, posições/plano/fade/batidas/ratio, posições reais, erro de fase inicial/final, intervalo de correção e motivo de fallback; os metadados continuam `MIX`.
- **Limitações (0.2.1):** grelha global constante de BPM/fase (os mínimos quadrados absorvem deriva ligeira, não rampas de tempo por troço); heurística 4/4 de downbeat; envelope de batida limitado a 20 min; phase-lock limitado a ±2% (fora dos limites recua); trim gapless dependente do descodificador/contentor; a latência de DSP/arranque/seek do motor é validada por phase-lock e ainda não por um mixer unificado sample-accurate.

---

## 6. Segurança e privacidade

- A análise é local; não envia áudio, hashes, caminhos nem medições para a rede.
- As definições de loudness, a cache de loudness/envelope/Mix e o estado de fila local são apenas do dispositivo e não entram em `LibrarySync.settings`.
- A análise nunca escreve no ficheiro de media; lê bytes/descodifica em memória e grava apenas o resultado na base de dados local.

---

## 7. Testes

Suite desktop atual: **121 suites / 1630 testes, 0 falhas** (baseline run `49796117487` verde; release run `49821290198` publicada em 16-12-2026; compileDebugKotlin/assembleDebug/lintDebug Android locais e build/publish CI com release APK verificados; validação em dispositivo pendente). Suites relevantes:

| Suite | Cobertura |
|---|---|
| `LoudnessMeterTest` | K-weighting derivado para taxas arbitrárias >= 8 kHz, coeficientes exatos 44,1/48 kHz, LUFS com gating, true peak final tail, sanitização NaN/Inf, remap de canais. |
| `LoudnessDecodeTest` | PCM 8/16/24/32/float, WAV headers, frames parciais, remap/canonicalização e máscaras. |
| `LoudnessPolicyTest` | Fórmula de ganho, +6 dB apenas com limiter, referência ReplayGain -18, trackGainDb só, fallback -6, clamp, modo Off. |
| `LoudnessOnDemandTest` | Outcomes Success/Unsupported/Retryable, versão 2, retries/cooldown, retry cancelável de ficheiro em falta, conclusão de ficheiro, disponibilidade no prefetch. |
| `LoudnessStoreTest` | Upsert/leitura, links, contagem, invalidação por versão e limpeza de stale. |
| `PlaybackGainResolverTest` | Medido → ReplayGain → fallback -6, validação de tamanho/mtime/versão, tamanho de catálogo estale, UNSUPPORTED terminal vs ERROR pending. |
| `NormalizationDspTest` | EQ Q=1 antes do ganho/limiter, ganho positivo/negativo e rampa, true-peak 4x/12-tap/6-frame/0,25 dB, bypass zero-latência, flush/drain/reset, invariância de chunk. |
| `NormalizationGainPolicyTest` | Headroom de +6 dB condicionado ao limiter, fallback -6, bypass/limiter desligado. |
| `LimiterConfigTest` | Mapeamento `limiterConfig`/`normalizationProcessorCeilingDb`, null desativa, clamp e relação limite/threshold. |
| `PlaybackQueuePrefetchTest` / handoff | Lookahead atual+5/2/atual+3, disponibilidade, modo/fade/repeat-one, handoff/Mix. |
| `ReplayGainTest` / `ReplayGainOggTest` / `ReplayGainMp4Test` | Tags por formato, `trackGainDb` separado do ganho efetivo de álbum. |
| `MixAnalysisTest` / `MixAnalysisStoreTest` / `MixAnalysisOnDemandTest` | Envelope multibanda de faixa completa a 5 ms, BPM/fase/downbeat, cue tardio de 3 min ≤10 ms, sincopado/suave/anti-fase/canais/potência/deriva, versão 2 e stale purge/reanálise on-demand. |
| `MixTransitionTest` / `MixPhaseLockTest` / `AutomixSchedulingTest` / `AutomixQueueSchedulingTest` | Tolerâncias 12/40/90/20 ms, fase ±2% amortecida/deadband, hold em stall/buffering, decaimento no handoff, restauro de velocidade, fallback/CF-01 e agendamento com espera residual. |
| `LoudnessDecodeTest` | Trim gapless MP3 LAME/Xing/CRC, Ogg Opus pre-skip, MP4 iTunSMPB/HE-AAC core-rate, PTS negativo e trim consistente. |
| `LocalizationGuardTest` | Paridade EN/PT de chaves/placeholders e manual. |

---

## 8. Limitações

1. **Latência:** o DSP adiciona cerca de **5 ms** de lookahead quando o limiter está ativo; com o limiter desligado e ganho 0 dB a latência é zero.
2. **Deteção true peak:** o limiter usa um estimador heurístico **4x/12 taps** com lookahead de 6 frames e margem de 0,25 dB, não um medidor true-peak de referência. Conteúdo próximo de Nyquist pode ter picos sub-amostra residuais além do estimador; a margem cobre programa normal.
3. **Headroom +6 dB:** o boost assistido pelo limiter pode reduzir picos dinâmicos (comportamento de limiter); validar percetivamente em dispositivo. Sem limiter o cap estático mantém-se.
4. **EQ no DSP:** o EQ usa biquads peaking Q=1, não o `Equalizer` do sistema; a curva deve ser confirmada em dispositivo face à expectativa auditiva.
5. **CTA-2075:** desativado deliberadamente na API 35+ (controlador nulo); não há tratamento de loudness da plataforma nem stacking.
6. **Desktop:** sem medição medida nem DSP; apenas ReplayGain legado/tags via mpv.
7. **Streaming:** análise on-demand só mede ficheiros locais ou cache TDLib completos; linhas parciais nunca são medidas e ficam no fallback -6 dB até completar.
8. **Mix/beat Sync (0.2.1):** grelha global constante de BPM/fase (sem rampas de tempo por troço), downbeat heurístico 4/4, envelope limitado a 20 min, correção de fase limitada a ±2% com fallback fora dos limites, trim gapless dependente do descodificador/contentor; a latência de DSP/arranque/seek é validada por phase-lock, não por um mixer unificado sample-accurate.
9. **Validação em dispositivo:** build/lint Android local e build/publish CI com release APK verificados (run 49821290198; baseline 49796117487); a validação física/Android Auto/DHU/Media Session/teclas continua pendente; ver [`DEVICE-VALIDATION.md`](DEVICE-VALIDATION.md).
10. **Schema/sync:** schema 24 sem alteração; caches e preferências são locais e não sincronizadas; o formato de sync permanece 6; `mix_analyses` usa versão 2 com purge/reanálise local.

---

## 9. Checklist de validação em dispositivo (0.2.1)

- [ ] Medição em matriz de formatos: MP3, FLAC, M4A/MP4, OGG Vorbis, Opus, WAV PCM 8/16/24/32/float; verificar LUFS/true peak coerentes e ausência de crash.
- [ ] Medição em matriz de taxas: 8 kHz, 16 kHz, 22,05 kHz, 44,1 kHz, 48 kHz, 88,2/96/192 kHz; confirmar K-weighting correto e que 44,1/48 mantêm os valores exatos.
- [ ] Medição em matriz de canais: mono, estéreo, 5.1 WAVE, 3/4/5/7/8 canais com e sem `KEY_CHANNEL_MASK`/máscara WAVE; confirmar níveis sem clipping/soma indevida.
- [ ] Amostras NaN/Inf e cauda final abrupta: medição não envenena LUFS e true peak final é detetado.
- [ ] Análise versão 2: instalar sobre cache antiga; registos versão 1 são reanalisados, stale limpos, sem loop de reanálise.
- [ ] Retries: ficheiro em falta/parcial/streaming completa e é analisado; erro transitório `ERROR` tenta até 3 vezes e respeita cooldown de 60 s; `UNSUPPORTED` é terminal e notifica a reprodução.
- [ ] Consistência entre faixas altas, baixas e dinâmicas (alvo -18 e opções) com -12/+12 dB preamp e tetos -1/-2/-3/-4/-6 dBTP.
- [ ] Fallback -6 dB em faixa desconhecida/terminal: nunca há 0 dB bruto alto; atualização para ganho medido sem degrau/choque.
- [ ] Boost +6 dB assistido pelo limiter: faixa dinâmica baixa sobe sem clipping; comparar com limiter desligado (cap estático, sem boost extra).
- [ ] True-peak limiter: picos inter-sample acima do teto são limitados com margem 0,25 dB; confirmar ausência de distorção audível severa e que a latência ~5 ms não afeta sincronização/seek.
- [ ] EQ antes do limiter: boost de bandas + preamp não causa clipping acima do teto; comparar curva EQ do DSP com a curva Q=1 esperada e com o EQ antigo.
- [ ] Normalização OFF / rádio / podcasts / reprodução externa: bypass verdadeiro (sem ganho, sem limiter, sem latência, sem clamp); retomar música restaura normalização/limiter.
- [ ] Android 15 (API 35+) AAC/xHE-AAC com metadados: confirmar ausência de dupla normalização CTA-2075 (plataforma desativada) em música local/cache e em crossfade/mix A/B.
- [ ] Android 8–14 (API 26–34): sem crash/class-load do caminho CTA-2075 e DSP/limiter ativos.
- [ ] DSP/EOS/handoff/Mix: sem perda de frames no fim da faixa, rampa contínua, ganho consistente no handoff Mix/normal, motor único e composto A/B; Mix/Crossfade sem dip/queda; CPU/ bateria sem uso anormal; Bluetooth/headset e foco de áudio coerentes.
- [ ] **[0.2.1] Beat Sync S1/S2:** faixa completa >60 s e cue tardio ≤10 ms; multibanda kick/snare/hat, sincopado, suave, esparso, anti-fase, desequilíbrio de canais, deriva de tempo e downbeat 4/4 vs métrica errada; timeline gapless em MP3/LAME-Xing, AAC-HE/iTunSMPB e Opus pre-skip em reprodução/seek; agendador com jitter/atraso/antecipação/graça de 40 ms; phase-lock ±2% converge até ao handoff, restaura velocidade do utilizador e cobre cancelamento/stop/seek/pré-carga/erro; espera prévia de ganho sem falso fallback e CF-01; motivos de fallback e diagnósticos (BPM/confiança, posições, erros de fase, correção) nos logs; crossfade adaptativo inalterado; sincronização audível em Android Auto; CPU/memória/bateria.
- [ ] Ver [`DEVICE-VALIDATION.md`](DEVICE-VALIDATION.md) para as checklists completas de 0.2.0/0.2.1/0.2.2/0.2.3, Android Auto e regressões.
