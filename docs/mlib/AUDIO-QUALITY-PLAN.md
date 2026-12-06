# MLib — Qualidade de reprodução: plano de áudio

**Data:** 06-12-2026
**Âmbito:** definições partilhadas, equalizador local (Android e desktop), normalização
(ReplayGain) e crossfade. Sem alterações ao formato de sync nem à versão da aplicação.

> Este documento complementa `docs/mlib/AUDIO-GAPS.md`. O equalizador, a normalização
> (ReplayGain) e a transição com fade (ponto 5) já estão implementados. O crossfade com
> sobreposição real continua por fazer e exige dois motores ou um `AudioProcessor`.

## Estado dos pontos

| Ponto | Funcionalidade | Estado |
|---|---|---|
| **5** | Crossfade / transição com fade | **IMPLEMENTADO como fade-out/in interino** (sem sobreposição) |
| **6** | Normalização de volume / ReplayGain | **IMPLEMENTADO** |
| **7** | Equalizador com presets e reset | **IMPLEMENTADO** |

Limites registados nesta entrega: o parser cobre ID3v2 (MP3) e Vorbis comment (FLAC) e **não
suporta MP4/OGG**; o ganho é limitado pelo pico para evitar clipping; **repeat-one não faz
fade**; e todas as definições são **locais por dispositivo** (fora de `LibrarySync.settings`).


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
  a transição com fade (ponto 5) também é local. Um crossfade sobreposto ainda não existe.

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

### 3.5 Desktop

- `MpvPlayer.kt` mapeia a definição para `replaygain=track` (ligado) ou `no` (desligado),
  `replaygain-preamp=<dB>` e `replaygain-clip=yes`. O mpv lê as tags do ficheiro; por isso
  `setTrackReplayGain` é um no-op.
- As escritas são best-effort (`runCatching`): se o libmpv/FFmpeg empacotado não suportar as
  propriedades, a reprodução continua sem normalização.

### 3.6 Interface

`SettingsSheet.kt`, secção **“Qualidade de reprodução”**: além da linha do equalizador,
tem um interruptor “Normalização de volume” e uma linha “Pré-amplificação” que abre um
diálogo numérico de `-12` a `+12 dB` (passos de `0.5 dB`). O valor é validado antes de
gravar. As strings EN/PT têm as mesmas chaves e placeholders. A linha do equalizador
mantém-se.

### 3.7 Chaves de definições

| Chave | Tipo | Âmbito | Notas |
|---|---|---|---|
| `normalize_volume` | boolean | local | Omissão `false`; fora de `LibrarySync.settings`. |
| `normalize_preamp_db` | float | local | Omissão `0`; limitado a `-12..+12`; fora de `LibrarySync.settings`. |

---

## 4. Implementado — Ponto 5: transição com fade (interina)

**Objetivo:** transição suave entre faixas.

**Estado:** implementado como **fade-out no fim da faixa atual + fade-in no início da faixa
automática seguinte**. **Não é um crossfade com sobreposição:** há um pequeno silêncio entre
as duas faixas. A UI e este documento apresentam a definição como “transição com fade”.

### 4.1 Limite técnico

Um único `ExoPlayer` reproduz um item de cada vez. **Um crossfade com sobreposição real exige
duas instâncias de motor (duas saídas decodificadas) ou um `AudioProcessor` personalizado**
que misture duas streams. O mesmo se aplica ao mpv: sobreposição real obriga a duas
instâncias ou a um grafo de filtros dedicado. Essa continua a ser a evolução de follow-up;
esta entrega não altera o motor.

### 4.2 Política e temporização

- **Valores permitidos:** `0`, `2`, `4`, `6`, `8`, `12` segundos. `0` (omissão) desliga a
  transição. Qualquer valor persistido inválido é normalizado para o mais próximo, com
  empate a resolver para o menor; negativos passam a `0`.
- **Fade-out:** quando a duração é conhecida, a fila agenda o início em
  `(restante em tempo de media / velocidade) - duração do fade` e reduz o volume de `1` para
  `0` em passos de `50 ms`. Faixas já dentro da janela do fade (por exemplo após um seek) não
  recebem um segundo fade.
- **Fade-in:** numa transição automática, o volume começa em `0` e sobe para `1` ao longo da
  duração configurada, também em passos de `50 ms`.
- **Repeat-one:** **não há fade**. O reinício de `REPEAT_MODE_ONE` é tratado como uma
  transição `REPEAT`, não automática, e restaura o volume a `1`; repetir a mesma faixa com
  um dip de volume quebraria o loop e o gapless.
- **Cancelamento e reposição de `fade = 1`:** seek, seleção manual, próxima/anterior,
  pausa, stop, `clear()`, `start()`, mudança de ordem/repetição, limpeza de cache e
  `close()`. Alterar `crossfadeSeconds` também cancela qualquer fade ativo.
- **Volume do utilizador:** o fade multiplica o volume base (`base * fade`); o volume base
  guardado e devolvido por `Player.volume` nunca é alterado. `setFade(1)` restaura o som
  normal sem tocar no volume persistido.
- **Não altera** ids, ordem, janela da fila nem o formato de sync.

### 4.3 Modelo puro e API

`shared/src/main/kotlin/app/spotygram/Crossfade.kt`:

- `ALLOWED_CROSSFADE_SECONDS = [0, 2, 4, 6, 8, 12]` e `CROSSFADE_STEP_MS = 50`.
- `allowedCrossfadeSeconds(seconds: Int): Int` normaliza para o conjunto permitido.
- `fadeFactor(step, steps, from, to): Float` devolve o envelope linear `0..1`, com passos e
  extremos limitados.
- `fadeOutDelayMs(durationMs, positionMs, speed, fadeMs): Long` calcula o atraso em tempo de
  relógio, incluindo a velocidade de reprodução.
- `shouldFadeTransition(crossfadeSeconds, repeatMode, reason): Boolean` codifica a política:
  só transições `MEDIA_ITEM_TRANSITION_REASON_AUTO`, com fade ligado e sem repeat-one.

`Player.kt` ganhou `setFade(factor: Float)` e `setCrossfade(seconds: Int)` como métodos por
omissão, para que motores e fakes continuem a compilar.

- **Android** (`AndroidPlayer.kt`): separa `baseVolume` de `fadeFactor`; `volume` devolve e
  guarda apenas a base e o motor recebe `base * fade`. `setFade` limita a `0..1`, aplica o
  valor combinado e ignora chamadas depois de `release()`. `setCrossfade` guarda a duração.
- **Desktop** (`MpvPlayer.kt`): mesma separação; o mpv recebe
  `volume = base * fade * 100`, o valor persistido continua a ser a base. `setFade` não
  persiste nem emite eventos; `setCrossfade` guarda a duração.
- **Fila** (`PlaybackQueue.kt`): observa `app.crossfadeSeconds`, aplica
  `exo.setCrossfade(...)`, agenda os fades no `scope` existente e cancela os jobs em
  `close()`. Nenhum id/ordem/janela é alterado.

### 4.4 Interface

`SettingsSheet.kt`, secção **“Qualidade de reprodução”**: nova linha “Crossfade” mostra o
valor atual e abre um diálogo com `Desligado / 2 / 4 / 6 / 8 / 12 s`. O texto de ajuda diz
explicitamente que é um fade-out/in entre faixas automáticas e **não** um crossfade
sobreposto. As strings EN/PT têm as mesmas chaves e o mesmo placeholder `%1$d`.

### 4.5 Chaves de definições

| Chave | Tipo | Âmbito | Notas |
|---|---|---|---|
| `crossfade_seconds` | int | local | Omissão `0`; permitidos `0, 2, 4, 6, 8, 12`; fora de `LibrarySync.settings`; não sincronizado. |

### 4.6 Riscos e follow-up

- A transição não sobrepõe áudio; entre o fim de uma faixa e o início da seguinte existe um
  pequeno silêncio. Isto é uma limitação assumida desta entrega.
- O fade é aplicado por cima do volume do utilizador; mute e volume manual continuam a
  funcionar sobre o volume base.
- Interação com gapless, velocidade de reprodução, retoma de posição e sleep timer foi
  considerada: a velocidade entra no cálculo do atraso e qualquer seek/pausa cancela o fade.
- **Follow-up para crossfade verdadeiro:** duas instâncias de motor (Android e desktop) ou um
  `AudioProcessor`/grafo de filtros que misture as duas streams. Só então a UI deve passar a
  dizer “crossfade”.

---

## 5. Próximos passos

1. Validar o EQ e o `LoudnessEnhancer` em dispositivo real (sessão de áudio, Bluetooth,
   headset, Android Auto), incluindo faixas com peaks muito altos e sessões inválidas.
2. Confirmar em desktop que o libmpv/FFmpeg empacotado aplica `replaygain` em MP3/FLAC e que
   a ausência de tags não altera o volume.
3. Avaliar dois motores/`AudioProcessor` para o crossfade com sobreposição real; até lá a
   transição com fade é o comportamento suportado.
4. Manter todas estas chaves fora de `LibrarySync.settings`; não alterar a versão nem o
   formato de sync.

