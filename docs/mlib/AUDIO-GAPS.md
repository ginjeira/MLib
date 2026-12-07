# MLib — Áudio: estado atual e pontos por fechar

**Data:** 07-12-2026 (atualizado com a 0.1.48)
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
4. ~~**Qualidade de reprodução**~~ — equalizador, normalização/ReplayGain, transição com fade, crossfade verdadeiro (beta) e visibilidade do crossfade Fase 1+2 implementados (**0.1.46**, crossfade sobreposto em **0.1.47**, visibilidade em **0.1.48**). **Gapless** continua pendente, assim como a validação de áudio em dispositivo do crossfade verdadeiro e da metadata no Android Auto/DHU.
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
| Normalização / ReplayGain | Implementado (0.1.46) | `ReplayGain.kt`; `AndroidPlayer.kt:setNormalization/setTrackReplayGain`; `MpvPlayer.kt:setNormalization`; `ReplayGainTest` |
| Transição com fade (crossfade interino) | Implementado (0.1.46) | `Crossfade.kt`; `PlaybackQueue.kt`; `AndroidPlayer.kt:setFade`; `MpvPlayer.kt:setFade`; `CrossfadeTest` |
| Crossfade verdadeiro (sobreposição) | Implementado (beta, 0.1.47) | `CrossfadePlayer.kt`; `AudioEffects.kt`; `Crossfade.kt` (`TrueCrossfadeMachine`); `PlaybackService.kt`; `SettingsSheet.kt` (`true_crossfade`); `TrueCrossfadeTest` |
| Visibilidade do crossfade (Fase 1+2) | Implementado (0.1.48) | `CrossfadeUiState.kt`; `CrossfadeUi.kt`; `CrossfadeMetadata.kt`; `CrossfadeArtwork.kt`; `PlayerScreen.kt`; `SpotygramUI.kt`; `SettingsSheet.kt`; `PlaybackService.kt`; `CrossfadeUiStateTest` |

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

#### E. Crossfade — **fade implementado (interino) + crossfade verdadeiro beta**
- **Estado:** **fade-out/in implementado** na 0.1.46 (`Crossfade.kt`, `PlaybackQueue.kt`) para transições automáticas, com `0/2/4/6/8/12 s`; sem fade em seek/manual/repeat-one. **O crossfade verdadeiro com sobreposição está implementado em beta na 0.1.47** para Android, atrás da flag local `true_crossfade` (desligada por omissão): `CrossfadePlayer` compõe dois `ExoPlayer`, pré-carrega a faixa seguinte, sobrepõe-na e faz handoff; se o segundo motor não estiver pronto, recua para o fade simples.
- **Evidência:** `Crossfade.kt`; `PlaybackQueue.kt` (`startFadeIn`/`startFadeOut`); `AndroidPlayer.setFade`; `MpvPlayer.setFade`; `CrossfadePlayer.kt`; `AudioEffects.kt`; `PlaybackService.kt`; teste `CrossfadeTest` e `TrueCrossfadeTest` (11).
- **Visibilidade (0.1.48):** a Fase 1+2 está implementada — cartão A/B no player completo, badge no mini-player, marcadores na fila, modo/envelope nas Definições e subtítulo/artwork `XF`/`FADE` na notificação e Android Auto. A metadata é publicada no início do fade e limpa no handoff; superfícies que ignorem atualizações a meio podem não acompanhar o progresso. Ver `CROSSFADE-VISIBILITY.md`.
- **Pendente:** validar áudio em dispositivo (saída física, Bluetooth/headset, Android Auto, latência/handoff), validar a metadata/artwork no Auto (DHU/head-unit), decidir o default-on, afinar efeitos de foco/EQ por motor e a latência do Android Auto; no desktop, o crossfade verdadeiro ainda exige dois motores ou um `AudioProcessor`/grafo de filtros (ver `AUDIO-QUALITY-PLAN.md` §4.1/§4.7/§4.8).
- **Esforço restante:** M (validação e decisão de default).

#### F. Normalização de volume / ReplayGain — **implementado**
- **Estado:** **implementado** na 0.1.46. `ReplayGain.kt` lê ID3v2 (MP3) e Vorbis comment (FLAC), limita pelo pico e aplica pré-amplificação; Android usa `LoudnessEnhancer`, desktop usa `replaygain`/`replaygain-preamp`/`replaygain-clip` do mpv.
- **Evidência:** `ReplayGain.kt`; `AndroidPlayer.setNormalization/setTrackReplayGain`; `MpvPlayer.setNormalization`; teste `ReplayGainTest`.
- **Limite:** MP4/M4A e OGG não são suportados e devolvem `null`.

#### G. Equalizador — **implementado**
- **Estado:** **implementado** na 0.1.46. Presets `OFF/FLAT/ROCK/POP/JAZZ/BASS/VOCAL` e reposição; Android `android.media.audiofx.Equalizer`, desktop filtro `equalizer` no `af` do mpv.
- **Evidência:** `AudioQuality.kt`; `AndroidPlayer.setEqualizer`; `MpvPlayer.setEqualizer`; teste `AudioQualityTest`.

#### H. Secção “Qualidade de reprodução” nas Definições — **implementado**
- **Estado:** **implementado** na 0.1.46 (`SettingsSheet.kt`, chave `audio_quality`), com equalizador, normalização/pré-amplificação e crossfade. Gapless ainda não tem controlo porque não está implementado.

### P3 — ecossistema

- **Widgets/quick settings:** não implementado (`roadmap.md:404,537`).
- **Letras sincronizadas offline (FR-05):** não implementado (`roadmap.md:697`).
- **LAN listening / handoff por QR (FR-04):** não implementado (`roadmap.md:696`).
- **Servidor Wave 2 (multi-perfil/PWA/auth por perfil):** Wave 1 (streaming Range + auth) está feito; Wave 2 não (`docs/mlib/SERVER-PROPOSAL.md`).
- **Packaging/release desktop:** reprodução mpv funciona em dev, mas packaging/updates estão desativados (`README.md:71`; DECISIONS); não é feature de áudio, mas bloqueia o envio desktop.

---

## 4. Validação em falta (não são features)

- **Áudio físico em Android:** a verificação existente usou saída de áudio desativada (`docs/verification.md:68-69`).
- **Android Auto:** validar em head-unit/emulador oficial, incluindo voz, notificações, capas e a metadata/artwork `Crossfade: A → B` / `XF` da Fase 2 (DHU + `adb logcat`).
- **Bluetooth/headset/noisy:** desligar auriculares, ducking, foco perdido/recuperado.
- **OEM/background:** restrições de foreground service em fabricantes agressivos.
- **Desktop:** som físico/drivers, suspend/resume, macOS/Windows; notarização/Authenticode continuam pendentes.
- **Servidor:** streaming autenticado sob carga, Range/206/416 e cancelamento.
- **Quando implementados:** gapless, equalizador, crossfade (fade e crossfade verdadeiro beta) e visibilidade/metadata da Fase 2 em dispositivo real (não só testes).

---

## 5. Ordem recomendada

1. **P1.A** retoma de fila/posição (maior valor multi-dispositivo).
2. **P1.B** fila editável (UI + `move` + Desfazer).
3. **P1.C** sleep timer avançado (pequeno, alto valor noturno).
4. **P2.D** gapless (verificar/garantir). **P2.E** crossfade verdadeiro já implementado em beta na 0.1.47 (flag `true_crossfade`, desligada) e visibilidade Fase 1+2 na 0.1.48; falta validação em dispositivo/Auto (DHU) e decisão de default-on. Equalizador e ReplayGain já implementados na 0.1.46.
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
