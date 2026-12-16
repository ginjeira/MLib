# MLib — Áudio: estado atual e pontos por fechar

**Data:** 16-12-2026 (atualizado com a 0.1.50, normalização de loudness medida P1 ao nível da faixa na 0.1.60, timeline gapless/Mix beat sync S1/S2 na 0.2.1 publicada em 16-12-2026, interações manuais de mistura na 0.2.2 publicada em 16-12-2026 e hotfix de cue/mistura na 0.2.3 publicada em 16-12-2026); proposta de EQ personalizado registada em 10-12-2026
**Âmbito:** reprodução Android/shared, downloads/streaming, player desktop e servidor.
**Método:** revisão estática do código + roadmap/verificação; sem dispositivo, sem saída de áudio física.

> Nota: os achados RC0–RC6 já estão `CORRIGIDO`/`ACEITE` em `docs/mlib/FINDINGS.md`. O que falta nesta lista é **âmbito de produto** (roadmap Wave 6.1/qualidade), não um defeito de remediação em aberto.

---

## 1. Resumo

A base de áudio está sólida: Media3/ExoPlayer dentro de um `MediaLibraryService`, reprodução em segundo plano com foreground service, foco de áudio, “becoming noisy”, wake lock, notificação/media session, Android Auto, fila persistida e retomada local, velocidade, downloads/offline e streaming.

Faltam, por ordem de valor:

1. **Retoma de fila/posição entre dispositivos** (CloudSync).
2. **Fila editável completa** (tocar a seguir na UI, reordenar para baixo/drag, remover com Desfazer).
3. **Sleep timer avançado** (fade-out, terminar faixa atual, duração personalizada, persistência).
4. ~~**Qualidade de reprodução**~~ — equalizador, normalização (ReplayGain e, desde a 0.1.60, loudness **medida** ao nível da faixa no Android), crossfade verdadeiro e visibilidade compacta implementados (**0.1.46**, crossfade sobreposto em **0.1.47**, consolidação em **0.1.49**, ganho de entrada em **0.1.50**, loudness medida em **0.1.60**). **Gapless** passou a ter timeline de trim partilhada na 0.2.1 publicada em 16-12-2026 (MP3 LAME/Xing/CRC, Ogg Opus pre-skip, MP4 iTunSMPB com escala HE-AAC core-rate), com validação em dispositivo ainda pendente; faltam também o ganho de álbum, o limiter dinâmico, o ganho medido no desktop, a análise remota/streaming e a validação de áudio em dispositivo do crossfade verdadeiro, da sincronização de batida Mix 0.2.1 e da metadata no Android Auto/DHU.
5. **Ecossistema**: widgets/quick settings, letras, LAN/handoff, servidor Wave 2 e packaging desktop.
6. **Validação em dispositivo**: áudio físico, Bluetooth/headset, head-unit Android Auto, drivers desktop.

---

## 2. Já implementado (com evidência)

| Área | Estado | Evidência |
|---|---|---|
| Reprodução Media3/ExoPlayer | Implementado | `PlaybackService.kt:33,88-102` |
| Foreground service + notificação | Implementado | `AndroidManifest.xml:4-8,28-35`; `PlaybackService.kt` |
| Foco de áudio / noisy / wake | Implementado | `PlaybackService.kt:93-101` (`handleAudioFocus=true`, `setHandleAudioBecomingNoisy(true)`, `WAKE_MODE_NETWORK`) |
| MediaSession / MediaLibraryService | Implementado | `PlaybackService.kt:15-16,33` |
| Android Auto + pesquisa | Implementado | `AndroidManifest.xml:28-33`; `PlaybackService.kt:121-185`; roadmap 0.1.28/0.1.33/0.1.39 |
| Fila persistida e retomada local | Implementado | `PlaybackQueue.kt:112-135,247-258,625`; prefs `playback_queue`/`playback_position` |
| Repetir/aleatório/ordem | Implementado | `PlaybackQueue.kt:394-420`; `PlaybackOrderControl` |
| Velocidade de reprodução | Implementado | `PlaybackSpeedSheet.kt`; `Player.setPlaybackSpeed` |
| Sleep timer (básico) | Parcial | `PlaybackQueue.kt:533-551`; `SettingsSheet.kt:675-700` |
| Downloads/offline | Implementado | `Downloads.kt`; `DownloadService.kt`; `MusicCache`; `OfflineDownloadButton` |
| Streaming Telegram | Implementado | `TelegramDataSource` + Media3 `DefaultMediaSourceFactory` (`PlaybackService.kt:92`) |
| Servidor Wave 1 (Range/auth) | Implementado | `MediaCache.kt`, `HttpApi.kt`, `ByteRanges` (RC1) |
| Player desktop (mpv) | Implementado (dev) | `MpvPlayer.kt:127-176`; volume/pitch/seek; packaging desativado |
| Erros de formato | Implementado | `PlaybackQueue.kt:234-238` (unsupported/exceeds capabilities) |
| Equalizador com presets/reset | Implementado (0.1.46) | `AudioQuality.kt`; `AndroidPlayer.kt:setEqualizer`; `MpvPlayer.kt:setEqualizer`; `SettingsSheet.kt` (`audio_quality`); `AudioQualityTest` |
| Normalização de volume | Implementado (ReplayGain 0.1.46; loudness medida track-level 0.1.60) | `Loudness.kt`/`LoudnessPolicy.kt`/`LoudnessStore.kt`; `AndroidLoudness.kt`; `LoudnessService.kt`; `PlaybackGainResolver.kt`; `ReplayGain.kt`; `AndroidPlayer.setNormalization/setTrackReplayGain`; `MpvPlayer.setNormalization`; `LoudnessMeterTest`; `LoudnessPolicyTest`; `LoudnessStoreTest`; `ReplayGainTest` |
| Crossfade verdadeiro (sobreposição) | Implementado (Android, 0.1.47; consolidado 0.1.49; ganho 0.1.50) | `CrossfadePlayer.kt`; `AudioEffects.kt`; `Crossfade.kt` (`TrueCrossfadeMachine`); `PlaybackService.kt`; `PlaybackQueue.kt`; `SettingsSheet.kt` (`crossfade_seconds`); `CrossfadeTest`; `TrueCrossfadeTest` |
| Visibilidade do crossfade (compacta) | Implementado (0.1.48; consolidado 0.1.49) | `CrossfadeUiState.kt`; `CrossfadeUi.kt`; `CrossfadeMetadata.kt`; `CrossfadeArtwork.kt`; `PlayerScreen.kt`; `SpotygramUI.kt`; `SettingsSheet.kt`; `PlaybackService.kt`; `CrossfadeUiStateTest` |

---

## 3. Estado detalhado (P1/P3 por fazer; P2 implementado)

### P1 — continuidade e controlo

#### A. Retoma de fila/posição entre dispositivos (CloudSync)
- **Estado:** não implementado. A fila/posição só persiste localmente (`playback_queue`/`playback_position`) e o sync exclui explicitamente velocidade/ordem/repeat (`LibrarySync.kt:56-67`); não há registo de fila/posição entre os `settings` sincronizados.
- **Roadmap:** `roadmap.md:403` e FD-02 (`roadmap.md:536`).
- **Proposta:** novo tipo de registo `playback/{device}` com `ids`, `order`, `current`, `positionMs`, `mode`, relógio e timestamp; política de conflito (LWW por dispositivo ou “handoff explícito”); nunca sincronizar caminhos/estado offline; testes de dois dispositivos, remoção de faixa e faixa inexistente.
- **Esforço:** M. **Depende:** CloudSync (RC3) estável.

#### B. Fila editável completa
- **Estado:** parcial. O backend tem `addNext` (`PlaybackQueue.kt:437`), `remove` (`:468`) e `moveUp` (`:491`), mas a UI da fila só expõe **subir** e **remover** (`PlayerScreen.kt:511-520`). Falta: “tocar a seguir” na UI, descer/drag-reorder, e Desfazer.
- **Roadmap:** `roadmap.md:670`.
- **Proposta:** `move(from, to)` no `PlaybackQueue` (drag/handle), botão “Tocar a seguir” a chamar `addNext`, snackbar com Desfazer para remoções/reordenações; preservar a faixa atual; testes de invariantes (ids/order/current).
- **Esforço:** M.

#### C. Sleep timer avançado
- **Estado:** parcial. `setSleepTimer(minutes)` agenda `exo.pause()` (`PlaybackQueue.kt:533-545`); a UI oferece 15/30/60/90 min e cancelar (`SettingsSheet.kt:675-700`). Não há fade-out, “terminar faixa atual”, duração personalizada, nem persistência após morte do processo.
- **Roadmap:** `roadmap.md:669`.
- **Proposta:** modo “fim da faixa atual” (pausa no `onMediaItemTransition`), fade-out configurável (rampa de volume nos últimos N s), minutos personalizados, persistir `sleepUntil` e reconciliar no arranque; testes de temporização sem áudio.
- **Esforço:** S–M.

### P2 — qualidade de reprodução (estado atual)

#### D. Gapless
- **Estado:** não garantido/verificado. Não há configuração explícita nem teste; a janela de 3 itens é reconstruída em transições (`PlaybackQueue.kt:360-382`), o que pode impedir gapless. O Media3 pode fazer gapless em alguns formatos, mas não está assegurado.
- **Roadmap:** `roadmap.md:668`.
- **Proposta:** definir política por formato, evitar reconstruir a janela no fim da faixa, testar com ficheiros gapless (MP3/AAC/Opus/FLAC) e documentar limitações.
- **Esforço:** M.

#### E. Crossfade — **sobreposição verdadeira consolidada**
- **Estado:** no Android, o `CrossfadePlayer` é o motor por omissão: dois `ExoPlayer`, pré-carga da faixa seguinte, sobreposição equal-power e handoff. A **duração** (`Off/2/4/6/8/12/15/20/30/45/60 s`) é a única definição; `true_crossfade` e o fade simples foram removidos na 0.1.49. Sem sobreposição em seek/manual/repeat-one. Se o segundo motor não estiver pronto, a transição é normal (sem fade); se o composto não inicializar, o serviço usa um motor único, também sem fade. Na 0.1.50, o ReplayGain da faixa de entrada é aplicado ao motor B antes da sobreposição e a reaplicação do `LoudnessEnhancer` no handoff é idempotente, removendo o dip de nível.
- **Evidência:** `Crossfade.kt` (`TrueCrossfadeMachine`, `crossfadeDelayMs`); `PlaybackQueue.kt` (`scheduleCrossfade`); `CrossfadePlayer.kt`; `AudioEffects.kt`; `PlaybackService.kt`; `AndroidPlayer.kt`/`MpvPlayer.kt` (sem `setFade`); testes `CrossfadeTest`, `TrueCrossfadeTest` e `CrossfadeUiStateTest`.
- **Visibilidade (0.1.49):** compacta — card XF + “Crossfade · N s” no leitor, badge no mini-player, marcadores na fila e subtítulo/artwork `Crossfade: A → B`/`XF` na notificação e Android Auto. A metadata é publicada no início da sobreposição e limpa no handoff/cancelamento. Ver `CROSSFADE-VISIBILITY.md`.
- **Pendente:** validar áudio em dispositivo (saída física, Bluetooth/headset, Android Auto, latência/handoff) e a metadata/artwork no Auto (DHU/head-unit). No desktop a sobreposição continua indisponível (dois motores ou `AudioProcessor`).
- **Esforço restante:** M (validação e decisão de default).

#### F. Normalização de volume — **implementado (ReplayGain + loudness medida track-level)**
- **Estado:** **ReplayGain implementado** na 0.1.46 (`ReplayGain.kt` lê ID3v2/FLAC, limita pelo pico e aplica pré-amplificação; Android usa `LoudnessEnhancer`, desktop usa `replaygain`/`replaygain-preamp`/`replaygain-clip` do mpv). Desde a **0.1.60**, o Android tem também **loudness medida** ao nível da faixa: EBU R128/BS.1770 LUFS + true peak, teto -1 dBTP por omissão, preamp, ganho positivo via `LoudnessEnhancer` e negativo via volume do motor, com fallback para ReplayGain. A análise corre em segundo plano sobre ficheiros locais/offline e usa cache schema 16. **Atualização 0.1.98 (publicada em 14-12-2026):** o modo medido é sempre por faixa mesmo em álbuns (tags/registos de álbum ignorados), o alvo por omissão é **-18 LUFS** (opções -14/-16/-18/-20/-23) e as faixas seguintes são pré-analisadas em lookahead (loudness atual+5, envelopes 2, Mix atual+3; caches locais, schema 23 inalterado).
- **Evidência:** `Loudness.kt`; `LoudnessPolicy.kt`; `LoudnessStore.kt`; `AndroidLoudness.kt`; `LoudnessService.kt`; `LoudnessJob.kt`; `PlaybackGainResolver.kt`; `ReplayGain.kt`; `AndroidPlayer.setNormalization/setTrackReplayGain`; `AudioEffects.kt`; `MpvPlayer.setNormalization`; testes `LoudnessMeterTest`, `LoudnessPolicyTest`, `LoudnessStoreTest`, `LoudnessJobSelectionTest`, `PlaybackGainResolverTest`, `ReplayGainTest`.
- **Limites:** tags ReplayGain continuam limitadas a MP3/FLAC; o modo medido cobre MP3/FLAC/M4A/MP4/OGG Vorbis/Opus/WAV a 44,1/48 kHz, mono/estéreo/5.1, mas **só Android e só ficheiros locais**; sem ganho de álbum, sem limiter dinâmico, sem ganho medido no desktop e sem análise remota/streaming. Ver `LOUDNESS-NORMALIZATION.md`.

#### G. Equalizador — **implementado**
- **Estado:** **implementado** na 0.1.46. Presets `OFF/FLAT/ROCK/POP/JAZZ/BASS/VOCAL` e reposição; Android `android.media.audiofx.Equalizer`, desktop filtro `equalizer` no `af` do mpv.
- **Evidência:** `AudioQuality.kt`; `AndroidPlayer.setEqualizer`; `MpvPlayer.setEqualizer`; teste `AudioQualityTest`.

#### H. Secção “Qualidade de reprodução” nas Definições — **implementado**
- **Estado:** **implementado** na 0.1.46 (`SettingsSheet.kt`, chave `audio_quality`), com equalizador, normalização/pré-amplificação e crossfade. Gapless ainda não tem controlo porque não está implementado.

#### I. Equalizador gráfico personalizado — **PENDENTE (não implementado)**
- **Estado:** **não implementado.** O equalizador atual só tem **presets fixos**
  (`OFF/FLAT/ROCK/POP/JAZZ/BASS/VOCAL`) e reset; não existem sliders por banda nem curva
  personalizada guardada. Isto corresponde ao **ponto 3 do `LMGL.md`** (“Possibilidade de
  definir um equalizador personalizado através de barras”) e o **ponto 4** (perfil distinto
  para telemóvel/tablet vs Android Auto) é um requisito companheiro.
- **Requisitos:**
  - sliders por banda (ganho por centro de frequência) sobre o número de bandas exposto pelo
    dispositivo;
  - curva personalizada guardada, com pré-amplificação/headroom para evitar clipping;
  - reset para preset/neutro;
  - aplicação no **motor único e no `CrossfadePlayer`** (motores A/B) e no **Android Auto**;
  - **perfil separado por superfície** (telemóvel/tablet vs Android Auto), ponto 4.
- **Evidência/pontos de mudança:** `AudioQuality.kt` (modelo de presets), `AudioEffects.kt` /
  `AndroidPlayer.setEqualizer` (aplicação do `android.media.audiofx.Equalizer`),
  `SettingsSheet.kt` (diálogo de presets → nova UI de barras), `AndroidPlayer`/`MpvPlayer`
  (paridade de aplicação) e os testes `AudioQualityTest` (e novos testes de curva/persistência).
- **Viabilidade/riscos:** o `Equalizer` do Android expõe um **número de bandas, centros e
  intervalo de ganho dependentes do dispositivo**; é preciso normalizar o mapeamento das
  bandas, proteger contra clipping (headroom/pré-amplificação) e persistir a curva. A deteção
  de superfície (telemóvel/tablet vs Android Auto) para escolher o perfil acrescenta
  complexidade. No desktop o mpv (`af`/`equalizer`) **pode** seguir, mas fica adiado.
- **Esforço:** **M** (curva personalizada) / **M–L** com perfis por superfície. **Não
  agendado.** Não descrever como existente até estar implementado e validado.
- **Proposta (10-12-2026):** 8 bandas fixas ±12 dB (60, 120, 250, 500, 1k, 2k, 4k, 8k Hz) com
  preamp `-12..0 dB`; modelo `EqualizerPreset.CUSTOM`/`CustomEqualizer`/`EqualizerCurve` e
  `resolveEqualizerCurve`; `Player.setEqualizerCurve` aplicado pelo `PlaybackQueue`;
  mapeamento para a banda física mais próxima no Android (com clamp a `bandLevelRange`) e grafo
  lavfi no mpv; MVP com sliders e depois barras verticais; o ponto 4 (perfis por superfície)
  fica numa fase posterior. Detalhe em [`AUDIO-QUALITY-PLAN.md`](AUDIO-QUALITY-PLAN.md) §5.
  Continua **não implementado / não agendado**.

### P3 — ecossistema

- **Widgets/quick settings:** não implementado (`roadmap.md:404,537`).
- **Letras sincronizadas offline (FR-05):** não implementado (`roadmap.md:697`).
- **LAN listening / handoff por QR (FR-04):** não implementado (`roadmap.md:696`).
- **Servidor Wave 2 (multi-perfil/PWA/auth por perfil):** Wave 1 (streaming Range + auth) está feito; Wave 2 não (`docs/mlib/SERVER-PROPOSAL.md`).
- **Packaging/release desktop:** reprodução mpv funciona em dev, mas packaging/updates estão desativados (`README.md:71`; DECISIONS); não é feature de áudio, mas bloqueia o envio desktop.

---

## 4. Validação em falta (não são features)

> Checklist de aceitação para a 0.1.60: [`DEVICE-VALIDATION.md`](DEVICE-VALIDATION.md). Tudo abaixo permanece **pendente/não validado**.

- **Áudio físico em Android:** a verificação existente usou saída de áudio desativada (`docs/verification.md:68-69`).
- **Android Auto:** validar em head-unit/emulador oficial, incluindo voz, notificações, capas e a metadata/artwork `Crossfade: A → B` / `XF` (DHU + `adb logcat`).
- **Bluetooth/headset/noisy:** desligar auriculares, ducking, foco perdido/recuperado.
- **OEM/background:** restrições de foreground service em fabricantes agressivos.
- **Desktop:** som físico/drivers, suspend/resume, macOS/Windows; notarização/Authenticode continuam pendentes.
- **Servidor:** streaming autenticado sob carga, Range/206/416 e cancelamento.
- **Quando implementados:** gapless, equalizador, crossfade verdadeiro e visibilidade/metadata em dispositivo real (não só testes).

---

## 5. Ordem recomendada

1. **P1.A** retoma de fila/posição (maior valor multi-dispositivo).
2. **P1.B** fila editável (UI + `move` + Desfazer).
3. **P1.C** sleep timer avançado (pequeno, alto valor noturno).
4. **P2.D** gapless: timeline de trim partilhada implementada na 0.2.1 publicada em 16-12-2026 (MP3 LAME/Xing/CRC, Ogg Opus pre-skip, MP4 iTunSMPB/HE-AAC core-rate), dependente de metadados do descodificador/contentor e ainda por validar em dispositivo; a 0.2.1 adiciona também análise multibanda de faixa completa e phase-lock ±2% ao Mix (limitações 4/4, 20 min, sem rampas de tempo por troço). **P2.E** crossfade verdadeiro consolidado na 0.1.49 (Android, duração como único controlo, sem fade), com ganho de entrada e handoff idempotente na 0.1.50, visibilidade compacta e durações até 60 s na 0.1.59; falta validação em dispositivo/Auto (DHU). Equalizador e ReplayGain já implementados na 0.1.46; a normalização de loudness medida track-level entrou na 0.1.60 (Android/local), faltando álbum, limiter dinâmico, desktop, remoto/streaming e validação em dispositivo.
5. **P3** widgets, letras, LAN, servidor Wave 2, desktop packaging.
6. **Matriz de validação** em paralelo com cada entrega.

---

## 6. Notas de precisão

- “Tocar a seguir” já existe no **modelo** (`addNext`), mas não na UI; não é correto dizer que está totalmente ausente.
- A fila atual permite **subir** e **remover**; não permite descer/drag nem Desfazer.
- O sleep timer **não** é persistido; morre com o processo.
- O sync exclui deliberadamente velocidade/ordem/repeat (`localPlaybackSettings`), o que é correto; fila/posição não estão implementadas.
- `ACQ-05` limita o canal de updates, mas as conclusões de ficheiro usam uma fila durável (`FileCompletionQueue`), pelo que downloads/reprodução não dependem de eventos descartáveis.
- Nenhum achado de áudio está `ABERTO` no `FINDINGS.md`; estes itens vêm do roadmap de produto.
