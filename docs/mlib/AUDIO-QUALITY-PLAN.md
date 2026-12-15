# MLib — Qualidade de reprodução: plano de áudio

**Data:** 07-12-2026 (atualizado com a 0.1.50, durações até 60 s na 0.1.59 e normalização de loudness medida P1 ao nível da faixa na 0.1.60); proposta de EQ personalizado registada em 10-12-2026; EQ personalizado MVP implementado em 10-12-2026; perfis por superfície MVP implementados em 10-12-2026, incluídos na 0.1.64 (publicado na 0.1.64)
**Âmbito:** definições partilhadas, equalizador local (Android e desktop), normalização
(medida no Android e ReplayGain por tags) e crossfade. Sem alterações ao formato de sync.

> Este documento complementa `docs/mlib/AUDIO-GAPS.md`. O equalizador, a normalização
> (ReplayGain) e o crossfade verdadeiro (Android) estão implementados. O crossfade foi
> consolidado na 0.1.49: a **duração** (Off/2/4/6/8/12/15/20/30/45/60 s) é a única definição, o antigo
> interruptor `true_crossfade` e o fade simples foram removidos, e o player composto
> (`CrossfadePlayer`) é o motor Android por omissão. Se o composto não inicializar, a
> reprodução continua num motor único com transição normal (sem fade). Na 0.1.50, o ReplayGain
> da faixa de entrada é aplicado ao motor B antes da sobreposição e a reaplicação do
> `LoudnessEnhancer` no handoff é idempotente, removendo o dip de nível; a mesma versão corrige
> a deteção automática de atualizações (verificação em cada abertura em foreground e a cada
> 15 min enquanto a app está aberta, sem agendamento em background). A visibilidade é
> compacta: XF + “Crossfade · N s”; a metadata na notificação/Auto mantém
> `Crossfade: A → B` e o badge XF. A validação Android Auto/DHU continua pendente.

## Estado dos pontos

| Ponto | Funcionalidade | Estado |
|---|---|---|
| **5** | Crossfade verdadeiro (sobreposição) | **IMPLEMENTADO**: Android, dois motores, duração Off/2/4/6/8/12/15/20/30/45/60 s; sem fade simples |
| **5a** | Visibilidade do crossfade | **IMPLEMENTADO** (compacta, 0.1.49); validação Android Auto/DHU pendente |
| **6** | Normalização de volume | **IMPLEMENTADO**: medido no Android (0.1.60) ao nível da faixa, com ReplayGain como fallback; desktop usa ReplayGain |
| **7** | Equalizador com presets e reset | **IMPLEMENTADO** |
| **3** | Equalizador gráfico personalizado | **IMPLEMENTADO (MVP, publicado na 0.1.63)** (validação pendente; §5) |
| **4** | Perfil de EQ por superfície (telemóvel/tablet vs Android Auto) | **IMPLEMENTADO (MVP, publicado na 0.1.64)** (validação pendente; §5.6) |

Limites registados nesta entrega: o parser de tags cobre ID3v2 (MP3), Vorbis comment (FLAC e
Ogg/Vorbis), Opus (`OpusTags`, com `R128_*` em Q7.8) e MP4/M4A (freeform ReplayGain); WAV
depende da medição. O **ganho medido é apenas Android** (sem ganho medido no desktop, sem
análise remota/streaming) e cobre ficheiros locais e cache TDLib completa; inclui **ganho de
álbum medido** (agregado energy-weighted com fingerprint) e um **limiter de segurança
inter-sample** via `DynamicsProcessing` (API 28+), que **não** é um limiter true-peak
sample-accurate. A validação em dispositivo/Android Auto continua pendente. **repeat-one não faz
crossfade**; todas as definições são **locais por dispositivo** (fora de `LibrarySync.settings`);
o crossfade verdadeiro é **Android-only**. A metadata de visibilidade é publicada no início da
sobreposição e limpa no handoff; superfícies que ignoram atualizações de metadata a meio da
reprodução podem não acompanhar o progresso, e o Android Auto carece de validação em DHU/head-unit.


---

## 1. Estado atual

- A reprodução Android usa Media3/ExoPlayer dentro de um `MediaLibraryService`; a UI liga-se
  por `MediaController`. Só o serviço possui o `ExoPlayer` real.
- O desktop usa libmpv através de JNA (`desktop/.../MpvPlayer.kt`).
- As definições partilhadas vivem em `SpotygramApp`/`SettingsSheet`; os valores de áudio
  sincronizados estão limitados a `LibrarySync.settings` (tema, idioma, duplicados, retoma
  de posição, etc.).
- Velocidade, ordem/repetição, fila e posição são locais por dispositivo.
- O equalizador e a normalização de volume (ReplayGain) são efeitos locais por dispositivo;
  o crossfade verdadeiro também é local. Usa dois motores (`CrossfadePlayer`) no Android e
  é escolhido por omissão no arranque do serviço.

---

## 2. Implementado — Ponto 7: equalizador

### 2.1 Modelo puro

`shared/src/main/kotlin/app/spotygram/AudioQuality.kt`:

- `data class EqBand(val hz: Int, val gainDb: Float)`.
- `enum class EqualizerPreset(val key: String)`: `OFF`, `FLAT`, `ROCK`, `POP`, `JAZZ`,
  `BASS`, `VOCAL`.
- `fun EqualizerPreset.bands(): List<EqBand>`:
  - `OFF` devolve lista vazia;
  - curvas de 8 bandas em oitavas (60, 120, 250, 500, 1k, 2k, 4k, 8k Hz);
  - ganhos limitados a `-12..+12 dB` e lista ordenada por `hz`.
- `fun equalizerPreset(key: String): EqualizerPreset`: normaliza a chave sem distinguir
  maiúsculas/minúsculas e devolve `OFF` para valores desconhecidos ou vazios.

O modelo não conhece recursos Android nem strings de UI; os nomes visíveis são resolvidos em
`SettingsSheet.kt`.

### 2.2 Definição local

- Chave persistida: `equalizer_preset` (preferências `settings`).
- `SpotygramApp.equalizerPreset: MutableStateFlow<String>` é carregado do pref e atualizado
  por `changeEqualizerPreset(value)`, que normaliza, grava, atualiza a flow e chama
  `player?.setEqualizer(preset.key)`.
- **Decisão:** o equalizador é **local por dispositivo** e não entra em
  `LibrarySync.settings`. Telemóvel, desktop e futuros clientes podem ter curvas diferentes;
  nenhuma chave de sync é alterada.

### 2.3 API do player

`Player.kt` ganhou `fun setEqualizer(preset: String) {}` como método por omissão, para que
todos os motores e fakes continuem a compilar. Implementações concretas:

- `PlaybackQueue` aplica o valor inicial logo após `app.player = exo` e recolhe alterações da
  flow no seu próprio scope; o job é cancelado em `close()`.
- **Android** (`AndroidPlayer.kt`): se `native` for um
  `androidx.media3.exoplayer.ExoPlayer`, cria `android.media.audiofx.Equalizer` ligado ao
  `audioSessionId`. Recria o efeito em `onAudioSessionIdChanged` com um listener dedicado,
  sem interferir com o encaminhamento de listeners existente. Cada banda do preset é mapeada
  para a banda física com centro mais próximo (`getCenterFreq` devolve milliHz); os níveis
  são convertidos para millibels e limitados a `bandLevelRange`. `OFF` desativa e liberta o
  efeito. Tudo está protegido por `runCatching`, o efeito é libertado antes de recriar e em
  `release()`, e nunca é anexado a um `MediaController` (a UI não tem sessão de áudio).
  Requer `android.permission.MODIFY_AUDIO_SETTINGS`.
- **Desktop** (`MpvPlayer.kt`): define a propriedade `af` do mpv com
  `lavfi=[equalizer=f=<hz>:t=q:w=1:g=<db>,...]`; `OFF` limpa `af`. A operação é
  best-effort: qualquer falha é ignorada para nunca quebrar a reprodução. Depende dos
  binários libmpv/FFmpeg empacotados — se o filtro `equalizer` não existir no build, o som
  continua sem EQ.

### 2.4 Interface

`SettingsSheet.kt` tem a secção **“Qualidade de reprodução”** (`item` com chave
`audio_quality`), junto ao temporizador de sono, com uma linha “Equalizador” que mostra o
preset atual e abre um diálogo. O diálogo lista `OFF/FLAT/ROCK/POP/JAZZ/BASS/VOCAL`, marca o
selecionado com um visto, aplica via `app.changeEqualizerPreset`, e oferece “Reiniciar”
(`OFF`). Usa `GlassDialog`/`ListItem`/`TextButton` existentes.

### 2.5 Chaves de definições

| Chave | Tipo | Âmbito | Notas |
|---|---|---|---|
| `equalizer_preset` | string | local | `off`, `flat`, `rock`, `pop`, `jazz`, `bass`, `vocal`; fora de `LibrarySync.settings`. |

---

## 3. Implementado — Ponto 6: normalização / ReplayGain

**Objetivo:** volume percebido consistente entre faixas, sem clipping, configurável por
dispositivo.

### 3.1 Modelo e parser

`shared/src/main/kotlin/app/spotygram/ReplayGain.kt`:

- `data class ReplayGainInfo(val gainDb: Float, val peak: Float?)`.
- `object ReplayGain { fun read(file: File): ReplayGainInfo? }` lê, sem nunca lançar:
  - **ID3v2 (MP3):** aceita cabeçalhos 2.2/2.3/2.4 e procura frames `TXXX` com
    `REPLAYGAIN_TRACK_GAIN` (`-7.23 dB`) e `REPLAYGAIN_TRACK_PEAK` (`0.987`). Os tamanhos
    syncsafe/24-bit/32-bit e o cabeçalho estendido são validados; a leitura é limitada a
    8 MiB por tag para que um ficheiro malformado não esgote memória. Texto ISO-8859-1,
    UTF-16 (com/sem BOM) e UTF-8 são descodificados.
  - **FLAC:** percorre os metadata blocks `fLaC` e lê o Vorbis comment (tipo 4) para as
    mesmas chaves. O total de metadados é limitado a 8 MiB e o número de comentários a 4096.
  - **Não suportado:** MP4/M4A, OGG e outros contentores devolvem `null`; o mesmo acontece
    quando faltam as tags ou o ficheiro está truncado. A leitura de faixas sem tags não
    bloqueia a reprodução nem lança exceções.
- `fun normalizedGainMb(info, enabled, preampDb, maxBoostDb = 12f): Int?`:
  - devolve `null` quando a normalização está desligada, os valores não são finitos ou não
    existe ganho;
  - `gain = trackGain + preamp`;
  - se `peak > 0`, limita o ganho a `-20*log10(peak)` para evitar clipping;
  - limita o resultado a `[-15, maxBoostDb]` dB (por omissão `+12 dB`);
  - converte para millibels com arredondamento (`gain * 100`).
- `ReplayGainTest` cobre fixtures sintéticos ID3v2.2/2.3/2.4 e FLAC/Vorbis: ganho/peak
  válidos, tags ausentes, cabeçalhos truncados, contentores não suportados, clamp de peak,
  preamp, limites de ganho e normalização desligada.

### 3.2 Definição local

- Chaves persistidas nas preferências `settings`: `normalize_volume` (boolean, omissão
  `false`) e `normalize_preamp_db` (float, omissão `0`, limitado a `-12..+12`).
- `SpotygramApp.normalizeVolume` e `normalizePreampDb` são `MutableStateFlow` carregadas do
  pref; `changeNormalizeVolume`/`changeNormalizePreampDb` gravam, atualizam as flows e
  chamam `player?.setNormalization(enabled, preampDb)`.
- **Decisão:** a normalização é **local por dispositivo** e não entra em
  `LibrarySync.settings`. Nenhuma chave de sync é alterada e a versão da aplicação não muda.

### 3.3 API do player e fila

- `Player.kt` ganhou `setNormalization(enabled, preampDb)` e
  `setTrackReplayGain(gainDb, peak)` com implementações por omissão, para não quebrar
  motores/fakes existentes.
- `PlaybackQueue` aplica `setNormalization` logo após `app.player = exo` e observa as duas
  flows no seu scope (`combine`), cancelando o job em `close()`.
- Em cada mudança de item (incluindo o arranque inicial) a fila resolve `app.track(id)`;
  apenas quando `path` é um ficheiro local real lê `ReplayGain.read(File(path))` em
  `Dispatchers.IO`, guarda o resultado (incluindo ausência) num cache por `trackId` e chama
  `setTrackReplayGain(info?.gainDb, info?.peak)`, ou `null, null` quando não há tags. O cache
  é limpo em `close()`. A leitura nunca corre na main thread nem bloqueia a transição.

### 3.4 Android

- `AndroidPlayer.kt` reutiliza o ciclo de vida da sessão de áudio do equalizador: um
  `LoudnessEnhancer` é criado para o `ExoPlayer.audioSessionId`, recriado em
  `onAudioSessionIdChanged` e libertado em `release()`.
- `setNormalization` guarda o estado e liga/desliga o efeito; `setTrackReplayGain` calcula
  `normalizedGainMb(...)` e chama `setTargetGain` quando o resultado não é `null`, ou
  desativa o efeito quando não há ganho/normalização. O ganho é recalculado ao mudar de
  faixa, de preamp ou de toggle.
- Todas as chamadas ao efeito estão protegidas por `runCatching`. Efeitos só são anexados
  quando `native` é um `ExoPlayer`; um `MediaController` (UI) nunca recebe efeitos.
- `LoudnessEnhancer` é um ganho digital: o valor calculado pode ser negativo para atenuar
  faixas altas, mas o suporte a ganho negativo varia entre OEMs. O limite por peak evita
  clipping e `runCatching` mantém a reprodução viva se a sessão ou o efeito recusarem o
  valor. Requer `android.permission.MODIFY_AUDIO_SETTINGS` (já declarada com o equalizador).
  **Nota:** esta incerteza de atenuação via `LoudnessEnhancer` aplica-se apenas ao **caminho
  Legacy/ReplayGain**. O **caminho medido** (P1, 0.1.60) aplica ganho negativo pelo **volume do
  motor** (`volumeFactor = 10^(gain/20)`) e não depende do suporte OEM a atenuação; ver
  [`LOUDNESS-NORMALIZATION.md`](LOUDNESS-NORMALIZATION.md) §3.1.

### 3.5 Desktop

- `MpvPlayer.kt` mapeia a definição para `replaygain=track` (ligado) ou `no` (desligado),
  `replaygain-preamp=<dB>` e `replaygain-clip=yes`. O mpv lê as tags do ficheiro; por isso
  `setTrackReplayGain` é um no-op.
- As escritas são best-effort (`runCatching`): se o libmpv/FFmpeg empacotado não suportar as
  propriedades, a reprodução continua sem normalização.

### 3.6 Interface

`SettingsSheet.kt`, secção **“Qualidade de reprodução”**: além da linha do equalizador,
tem um seletor de **modo de normalização** (Desligado / Tags ReplayGain / Loudness medida), as
linhas **Alvo de loudness** (-18 LUFS por omissão; -14/-16/-18/-20/-23) e **Teto de true peak**
(-1 dBTP por omissão; -1/-2/-3/-4/-6) no modo medido, uma linha **Pré-amplificação** que abre
um diálogo numérico de `-12` a `+12 dB` (passos de `0.5 dB`) e, no Android, a tarefa
**Análise de loudness**. O valor da pré-amplificação é validado antes de gravar. As strings
EN/PT têm as mesmas chaves e placeholders. A linha do equalizador mantém-se. (Atualizado na
0.1.98: o alvo por omissão passou de -16 para -18 LUFS e foi acrescentada a opção -20.)

### 3.7 Chaves de definições

| Chave | Tipo | Âmbito | Notas |
|---|---|---|---|
| `normalize_volume` | boolean | local | Omissão `false`; fora de `LibrarySync.settings`. |
| `normalize_preamp_db` | float | local | Omissão `0`; limitado a `-12..+12`; fora de `LibrarySync.settings`. |
| `loudness_mode` | string | local | `OFF` (omissão), `REPLAYGAIN` ou `MEASURED`; fora de `LibrarySync.settings`. |
| `loudness_target_lufs` | float | local | Omissão `-18` (0.1.98); opções -14/-16/-18/-20/-23. |
| `loudness_ceiling_dbtp` | float | local | Omissão `-1`; opções -1/-2/-3/-4/-6. |

### 3.8 Normalização de loudness medida (P1, Android, 0.1.60)

O modo **Loudness medida** acrescenta uma análise real por faixa a partir dos ficheiros locais:

- **Medidor** (`Loudness.kt`): LUFS integrado **EBU R128 / ITU-R BS.1770** com K-weighting,
  blocos de 400 ms/hops de 100 ms, gating absoluto (-70 LUFS) e relativo (-10 LU), e **true
  peak** a 4x. Aceita 44,1/48 kHz e 1/2/6 canais; outros layouts devolvem `null`.
- **Ganho** (`LoudnessPolicy.kt`): `min(alvo + preamp − LUFS, teto − truePeak)`, clamp
  `[-30, +12] dB`; sem true peak válido não há boost; o modo medido recua para ReplayGain.
- **Aplicação** (`AudioEffects.kt`): ganho positivo via `LoudnessEnhancer`; ganho negativo via
  volume do motor; o desktop continua a usar ReplayGain do mpv.
- **Cache** (`LoudnessStore.kt`, schema 16): `loudness_tracks`/`loudness_links`;
  invalidado por tamanho/mtime e `analysis_version`; a análise **nunca** altera o ficheiro.
- **Job** (`LoudnessService.kt`): serviço em foreground `dataSync` com progresso/cancelamento
  sobre ficheiros locais/offline.
- **Limitações:** ganho medido por faixa e por álbum, limiter de segurança inter-sample (não
  true-peak sample-accurate), Android-only (desktop usa ReplayGain), ficheiros locais/cache
  TDLib completa e validação em dispositivo pendente. Detalhe em
  [`LOUDNESS-NORMALIZATION.md`](LOUDNESS-NORMALIZATION.md).
- **Nota 0.1.98 (publicada em 14-12-2026):** o modo `MEASURED` é sempre por faixa e independente (ignora
  LUFS/peak de álbum e tags ReplayGain de álbum; apenas `REPLAYGAIN` legado usa tags de álbum);
  o alvo por omissão é **-18 LUFS** (opções -14/-16/-18/-20/-23); o `PlaybackQueue` faz
  pré-carregamento de loudness (atual+5), envelopes (2 seguintes) e Mix (atual+3) com retry
  limitado de envelope e sem alterar o schema 23. A normalização por faixa não elimina grandes
  diferenças dinâmicas sem compressão/limitação.

---

## 4. Implementado — Ponto 5: crossfade verdadeiro (consolidado)

**Objetivo:** sobrepor o fim de uma faixa com o início da seguinte, sem fade sintético.

**Estado:** o Android usa o `CrossfadePlayer` (dois `ExoPlayer`) por omissão. O desktop não
suporta sobreposição e mantém a transição normal; não existe caminho de fade-out/fade-in.

### 4.1 Limite técnico e política

Um único `ExoPlayer` reproduz um item de cada vez. A sobreposição real exige dois motores; o
`CrossfadePlayer` mantém `anterior + atual` no motor ativo e pré-carrega `next` no motor
inativo. Se o segundo motor não estiver pronto, a sobreposição é ignorada e o motor ativo
avança normalmente — **não há fade**. Se a inicialização do composto falhar, o serviço usa um
motor único com a transição normal.

### 4.2 Configuração

- **Duração é o único controlo:** `0`, `2`, `4`, `6`, `8`, `12`, `15`, `20`, `30`, `45`, `60` segundos. `0` (omissão)
  desliga. Valores inválidos são normalizados para o mais próximo; negativos passam a `0`.
- Ajuda: sobrepõe o fim de uma faixa com o início da seguinte; Off desliga.
- Não há toggle `true_crossfade` nem reinício necessário para ativar/alterar a duração.
- O desktop mostra a linha anotada **“Android only”** e não oferece fade.

### 4.3 Modelo puro e API

`shared/src/main/kotlin/app/spotygram/Crossfade.kt`:

- `ALLOWED_CROSSFADE_SECONDS = [0, 2, 4, 6, 8, 12, 15, 20, 30, 45, 60]` e `CROSSFADE_STEP_MS = 50`.
- `allowedCrossfadeSeconds(seconds: Int): Int` normaliza para o conjunto permitido.
- `crossfadeDelayMs(durationMs, positionMs, speed, fadeMs): Long` agenda o início da
  sobreposição em tempo de relógio.
- `trueCrossfadeFadeMs(...)` limita a duração ao tempo restante; `shouldPreloadNext(...)`
  decide a pré-carga; `TrueCrossfadeMachine` produz o envelope equal-power e o handoff.
- `Player.kt` expõe apenas `supportsTrueCrossfade`, `beginCrossfade(fadeMs)` e
  `cancelCrossfade()`; `setFade`/`setCrossfade` foram removidos.

`PlaybackQueue.kt` agenda a chamada a `beginCrossfade` apenas quando a duração é positiva e o
motor suporta sobreposição; caso contrário não faz nada. `AndroidPlayer`/`MpvPlayer` deixaram
de ter `fadeFactor` e do volume `base * fade` (o volume é apenas o do utilizador).

### 4.4 Interface

`SettingsSheet.kt`, secção **“Qualidade de reprodução”**: linha “Crossfade” com o valor
(Off ou `N s`) e diálogo com `Desligado / 2 / 4 / 6 / 8 / 12 / 15 / 20 / 30 / 45 / 60 s`. Não há interruptor adicional
nem resumo de modo/envelope.

O cartão do leitor completo é compacto: badge **XF**, “Crossfade · N s” e, durante a
sobreposição, uma linha opcional `A → B`; sem barras A/B, timeline ou ganhos. O mini-player e
a fila mantêm apenas indicadores XF/entrada/saída.

### 4.5 Chaves de definições

| Chave | Tipo | Âmbito | Notas |
|---|---|---|---|
| `crossfade_seconds` | int | local | Omissão `0`; permitidos `0, 2, 4, 6, 8, 12, 15, 20, 30, 45, 60`; fora de `LibrarySync.settings`; não sincronizado. |

`true_crossfade` foi removida das preferências, da UI, das strings e dos testes.

### 4.6 `CrossfadePlayer` (Android)

- **Player composto.** Estende `ForwardingSimpleBasePlayer` e possui `engineA`/`engineB`. A
  linha lógica exposta à `MediaSession` é `anterior, atual, next`; o item lógico mantém-se na
  faixa de saída até ao handoff.
- **Handoff.** Os ganhos `outgoing`/`incoming` são aplicados por motor; no fim, o player
  lógico passa para o motor de entrada uma única vez. Repeat-one desativa a sobreposição.
- **Ganho de entrada.** Antes da sobreposição, `preloadNextReplayGain` aplica o ReplayGain da
  faixa seguinte ao motor B e aguarda até 750 ms; no handoff, o `LoudnessEnhancer` só é
  reconfigurado quando o alvo muda (`loudnessNeedsUpdate`), pelo que a reaplicação é
  idempotente e não desativa/reativa o efeito.
- **Efeitos por motor.** `AudioEffects.kt` cria equalizador e `LoudnessEnhancer` por motor;
  EQ e normalização continuam a funcionar no composto e no motor único de emergência.
- **Sem segundo motor.** `beginCrossfade` devolve `false`, acrescenta `next` ao motor ativo e
  regista a decisão; o auto-avanço normal continua, sem fade.
- **Testes.** `TrueCrossfadeTest` cobre pré-carga, velocidade, ausência de `next`, motor de
  entrada pronto, repeat-one, rampa equal-power, handoff único, cancelamento e faixas curtas.

### 4.7 Visibilidade (Fase 1+2, consolidada)

- **Estado único.** `CrossfadeUiState` transporta fase, progresso, ganhos, títulos, artwork,
  ids e `startedAtMs`; o `CrossfadePlayer` publica-o via `SpotygramApp.crossfadeState`.
- **UI compacta.** `CrossfadeCard` mostra XF + “Crossfade · N s” e os títulos; o mini-player
  usa `CrossfadeMiniBadge`; a fila marca entrada/preparação/saída. Não há gráficos.
- **Notificação/Auto.** No início da sobreposição publica-se `Crossfade: A → B` no
  subtítulo/artista e uma arte gerada com badge **XF**; tudo é limpo no handoff/cancelamento.
  O título e a barra de progresso reais são mantidos; não há progresso falso.

### 4.8 Validação e riscos

- **Pendente:** validar áudio em dispositivo (saída física, Bluetooth/headset, Android Auto,
  latência/handoff) e a metadata/artwork no Android Auto/DHU.
- A continuidade de nível no handoff pode ser observada com `adb logcat -s MLibCrossfade`
  (próximo/início/handoff); continua a faltar validação auditiva em dispositivo.
- Se a metadata for ignorada a meio da reprodução, o badge pode aparecer apenas no início da
  transição; a barra de progresso mantém a posição real.
- O composto falhar não pode quebrar reprodução: o motor único de emergência não aplica fade.

---

## 5. Implementado — EQ gráfico personalizado (LMGL ponto 3)

> **Estado:** **IMPLEMENTADO (MVP, publicado na 0.1.63; validação em dispositivo pendente).** O
> equalizador atual (secção 2) mantém os presets fixos e o reset; o modo **Personalizado** com
> curva do utilizador foi implementado em 10-12-2026 e publicado na 0.1.63. A validação em
> dispositivo/Android Auto continua pendente.

### 5.1 Âmbito

- **Hoje:** além dos presets fixos (`OFF/FLAT/ROCK/POP/JAZZ/BASS/VOCAL`) e do reset (secção 2),
  existe o modo **Personalizado** com 8 sliders por banda, preamp e curva guardada localmente.
- **Objetivo (cumprido no MVP):** equalizador **personalizado por banda** com curva guardada,
  ±12 dB em **8 bandas fixas** (60, 120, 250, 500, 1k, 2k, 4k, 8k Hz), **preamp** `-12..0 dB`,
  reset, aplicado ao **motor único**, aos **dois motores do crossfade** (A/B) e ao **Android
  Auto** (que ouve a mesma curva do motor ativo).
- **Companheiro (LMGL ponto 4):** perfis de EQ por superfície (telemóvel/tablet vs Android Auto)
  foram implementados como MVP em 10-12-2026 (§5.6); a deteção AAOS/OEM e a validação em
  dispositivo continuam pendentes.

### 5.2 UX

- A lista de equalizadores inclui **“Personalizado”** ao lado dos presets; ao escolhê-lo abre o
  editor da curva pessoal.
- Editor com **8 sliders** (um por banda fixa), **valor dB numérico** por banda, **preamp**
  `-12..0 dB` (passos de `0.5 dB`), **reset** e **aplicação ao vivo no fim do arrasto**
  (`onValueChangeFinished`), não a cada frame.
- O editor **arranca da curva personalizada guardada** (não do preset atualmente selecionado).
  Alterações aplicam-se ao largar o slider; **Reset** achata as 8 bandas e o preamp e aplica
  imediatamente; **Fechar** não reverte o que já foi aplicado.
- Diálogo **scrollable** (`GlassDialog`) para caber em ecrãs pequenos.
- Strings **EN/PT** com as mesmas chaves/placeholders e etiquetas de **acessibilidade** por
  banda/preamp.
- **MVP:** sliders **horizontais** (implementados). **Fase 2:** barras verticais e acabamento de
  a11y.

### 5.3 Modelo e persistência

`shared/.../AudioQuality.kt` (implementado):

```kotlin
data class CustomEqualizer(
    val gainsDb: List<Float> = List(EQ_FREQUENCIES.size) { 0f }, // 8 bandas
    val preampDb: Float = 0f,
)

data class EqBand(val hz: Int, val gainDb: Float) // já existente

data class EqualizerCurve(
    val enabled: Boolean,
    val bands: List<EqBand>,
    val preampDb: Float = 0f,
)

enum class EqualizerPreset(val key: String) { /* ... */ CUSTOM("custom") }

fun decodeCustomEqualizer(gains: String?, preampDb: Float): CustomEqualizer
fun resolveEqualizerCurve(preset: EqualizerPreset, custom: CustomEqualizer?): EqualizerCurve
```

- `resolveEqualizerCurve` devolve a curva efetiva: presets fixos usam `bands()`, `OFF` desliga,
  `CUSTOM` usa `CustomEqualizer.normalized()` (8 bandas, ganhos `±12 dB`, preamp `-12..0 dB`).
- Persistência nas preferências `settings` (sem JSON versionado):
  - `equalizer_preset` = `custom` quando o modo personalizado está ativo;
  - `equalizer_custom_gains` = **CSV de 8 floats** (ex.: `5.0,4.0,2.0,-1.0,-2.0,-1.0,3.0,4.0`);
  - `equalizer_preamp_db` = float (`-12..0`).
- **Fallback plano:** CSV em falta, com contagem errada ou valores não finitos → curva plana
  (8×`0`, preamp `0`) sem rebentar; nunca bloquear a reprodução.
- **Local, não sincronizado:** fora de `LibrarySync.settings`, tal como o equalizador atual.
- **Compatibilidade:** `equalizer_preset` mantém os valores existentes e acrescenta `custom`; a
  curva pessoal convive com os presets fixos no mesmo fluxo local.

### 5.4 Pipeline de áudio

- `Player.setEqualizerCurve(curve: EqualizerCurve)` substituiu a aplicação baseada apenas na
  chave de preset, com implementação por omissão para não quebrar motores/fakes.
- `PlaybackQueue` resolve a curva (`resolveEqualizerCurve`) a partir das flows de preset/curva
  personalizada (`combine`) e aplica-a/observa alterações no seu scope, tal como antes com
  `setEqualizer`; o job é cancelado em `close()`.
- `AudioEffects` (Android) usa `equalizerLevels(centers, curve, min, max)`: mapeia **cada banda
  real do dispositivo** para a **banda-alvo mais próxima** (`nearestEqBand`, `getCenterFreq` em
  milliHz) e **dobra o preamp em cada nível de banda** (ganho + preamp), com clamp a
  `bandLevelRange`. `OFF`/curva vazia desativam e libertam o efeito; tudo em `runCatching`.
- `CrossfadePlayer` aplica a curva aos motores **A e B** (efeitos por motor via `AudioEffects`).
- `MpvPlayer` constrói o grafo lavfi a partir da curva; o preamp é um **nó `volume` real** dentro
  do grafo (`volume=<dB>`) seguido dos filtros `equalizer` por banda. Best-effort: se o build
  não expuser os filtros, a reprodução continua sem EQ.
- **8 alvos fixos vs bandas do dispositivo:** o número de bandas físicas varia; o mapeamento
  “mais próximo” cobre 5/8/10 bandas e mantém a curva previsível entre aparelhos, embora várias
  bandas do dispositivo possam mapear para o mesmo alvo.

### 5.5 UI

- `SettingsSheet.kt`: a linha “Equalizador” lista os presets fixos e **“Personalizado”**; ao
  escolher “Personalizado” abre o editor dedicado (`GlassDialog` scrollable).
- Editor implementado: **8 sliders horizontais** (`-12..+12 dB`, passos de `0.5 dB`), **preamp**
  (`-12..0 dB`), **Reset** (achata e aplica) e botões **Aplicar**/**Fechar**. A aplicação é feita
  em `onValueChangeFinished` (largar o slider) e no Aplicar, sem escrever a cada frame; **Fechar**
  não reverte.
- Strings EN/PT para título, bandas (Hz), preamp, Reset/Aplicar/Fechar e descrições de
  acessibilidade.
- `GlassDialog` scrollable; usa `ListItem`/`TextButton`/`Slider` existentes.

### 5.6 Ponto 4 / Android Auto (publicado na 0.1.64)

- **Perfis separados:** existem perfis **DEVICE** (telemóvel/tablet) e **CAR** (Android Auto),
  guardados em preferências locais e **não sincronizadas** (`equalizer_preset_car`,
  `equalizer_custom_gains_car`, `equalizer_preamp_db_car`). Enquanto nenhuma chave de carro
  estiver guardada, o perfil de carro **herda** o perfil do dispositivo e **espelha** as
  alterações do dispositivo até à primeira gravação de carro.
- **Deteção:** um controlador de media de um car-host ligado ao `PlaybackService` (pacotes
  `com.google.android.projection.gearhead`, `com.google.android.gms.car`,
  `com.google.android.apps.automotive` e `com.android.car`) define `carSession`;
  `onPostConnect`/`onDisconnected` derivam-no dos controladores atualmente ligados e
  `onDestroy` limpa-o.
- **Aplicação e UI:** `PlaybackQueue` combina `carSession` + os dois perfis e escolhe a curva
  ativa; o diálogo do EQ tem um seletor **Telemóvel/tablet vs Android Auto** e mostra as duas
  etiquetas quando diferem.
- **Limitações:** a variância de pacotes em **AAOS/OEM** pode não ativar o perfil de carro;
  `carSession` significa “está ligado um controlador de car-host”, não “o áudio está
  encaminhado para o carro”; a **validação em dispositivo** continua pendente.

### 5.7 Fases e esforço

- **Fase 1 — MVP (M):** **implementada** (publicada na 0.1.63): modelo/persistência/pipeline +
  Android e mpv + UI de sliders horizontais + testes.
- **Fase 2 — polish (S–M):** **pendente**: barras verticais e acabamento de acessibilidade.
- **Fase 3 — perfis por superfície (M–L):** **implementada como MVP** (publicado na 0.1.64):
  perfis DEVICE/CAR, herança/espelho e deteção por controlador de car-host (`§5.6`, ponto 4).
  **Pendente:** deteção AAOS/OEM mais robusta e validação em dispositivo.
- **Publicado na 0.1.64.** O MVP dos perfis por superfície está incluído na **0.1.64 (publicado na 0.1.64)**; as barras verticais/a11y (Fase 2) e o refinamento AAOS/OEM continuam pendentes e não estão atribuídos a uma versão.

### 5.8 Testes e aceitação

- **Testes puros:** normalização/clamp de ganhos e preamp; `resolveEqualizerCurve` (presets,
  `CUSTOM`, `OFF`); encode/decode CSV e **CSV malformado** (fallback plano); mapeamento “banda
  mais próxima”/`equalizerLevels` para dispositivos de **5/8/10 bandas**; construção do grafo
  mpv. Estado atual: **508 testes desktop, 0 falhas** — `AudioQualityTest` **32**,
  `ServiceAccessTest` **16** e `MpvEqualizerTest` **7**.
- **Validação em dispositivo:** **pendente** e necessária para o `android.media.audiofx.Equalizer`
  (bandas/intervalos dependentes do OEM), para a aplicação do preamp/clipping e para o Android
  Auto.
- **Aceitação (MVP):** curva guardada e reposta após reinício; editor arranca da curva
  personalizada guardada; Reset achata e aplica; áudio sem clipping com preamp; aplica nos
  motores A/B e no AA; pendente confirmação em 5/8/10 bandas e em dispositivo/AA.

### 5.9 Riscos e mitigação

| Risco | Mitigação |
|---|---|
| Bandas do Android dependentes do dispositivo | Mapear para a banda-alvo mais próxima; testar 5/8/10 bandas. Várias bandas físicas podem mapear para o mesmo alvo, pelo que a curva final difere do desenho por banda. |
| Clipping / saturação do preamp | Preamp `-12..0 dB` dobrado em cada nível de banda; clamp a `bandLevelRange`. O preamp só atenua, mas boost de banda + preamp pode ainda saturar; validação auditiva pendente. |
| EQ de hardware não anexa | `AudioEffects` usa `runCatching` e não quebra a reprodução, mas **não há aviso na UI** quando o efeito não pode ser anexado (ex.: sessão inválida). A reprodução continua sem EQ. |
| Continuidade no crossfade | Aplicar a mesma curva a A e B via `AudioEffects`. |
| Complexidade das barras verticais | MVP com sliders horizontais; barras na Fase 2. |
| Deteção de superfície (AA/perfil) | Perfis DEVICE/CAR por controlador de car-host; a variância de pacotes AAOS/OEM pode não ativar o perfil de carro e a validação em dispositivo está pendente. |

- **Detalhe e evidência:** [`AUDIO-GAPS.md`](AUDIO-GAPS.md) secção 3.I. Decisão `D-026` em
  [`DECISIONS.md`](DECISIONS.md).

---

## 6. Próximos passos

1. Validar o EQ e o `LoudnessEnhancer` em dispositivo real (sessão de áudio, Bluetooth,
   headset, Android Auto), incluindo faixas com peaks muito altos e sessões inválidas.
2. Confirmar em desktop que o libmpv/FFmpeg empacotado aplica `replaygain` em MP3/FLAC e que
   a ausência de tags não altera o volume.
3. Validar o crossfade verdadeiro em dispositivo real — saída física, Bluetooth/headset,
   Android Auto, latência e handoff.
4. Validar a metadata/artwork no Android Auto (DHU/head-unit) e confirmar que o
   subtítulo/badge aparece no início da transição e é limpo no handoff.
5. Manter todas estas chaves fora de `LibrarySync.settings`; não alterar o formato de sync.
