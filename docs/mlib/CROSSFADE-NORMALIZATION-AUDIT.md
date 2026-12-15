# MLib — Auditoria independente: crossfade e normalização de som

**Data:** 08-12-2026
**Versão auditada:** 0.1.57
**Método:** três auditorias independentes, read-only, ao código; confronto com testes; sem dispositivo/áudio físico.
**Natureza:** auditoria técnica. Não implementa correções.

> **Estado na 0.1.58 (08-12-2026):** o **P0** — contrato de ganho/timing do crossfade — foi
> **IMPLEMENTADO e publicado na v0.1.58**; a **v0.1.59** acrescentou durações de crossfade até
> 60 s. A **normalização de loudness (P1) não estava incluída** nessa versão.
>
> **Estado na 0.1.60 (09-12-2026):** a **P1 ao nível da faixa** está **implementada** no Android
> (EBU R128/BS.1770 LUFS, true peak, alvo/teto/preamp, modos Off/ReplayGain/Medido, análise em
> segundo plano e cache schema 16). Continuam **pendentes**: ganho de **álbum**, **limiter
> dinâmico** além do teto estático de true peak, **ganho medido no desktop**, análise
> **remota/streaming** e **validação em dispositivo/Android Auto**. Ver a secção 10.
>
> **Estado na 0.1.64 (10-12-2026):** a resolução de ganho passa a ser **path-independent** e
> resolve streams com um alvo **fallback/pending**, pelo que o crossfade já pode avançar numa
> faixa sem ficheiro local; a análise **on-demand** de cache TDLib completa melhora o alvo mais
> tarde. O refresh de ganho diferido durante um fade é aplicado **após o handoff/cancelamento**.
> O degrau de ganho a meio da faixa (**sem rampa**) continua residual. Ver a secção 11.

---

## 1. Veredicto

O ponto 1 do `LMGL.md` está correto, mas **são dois problemas separados**:

1. **Mudança de volume depois do crossfade** — há uma causa de código confirmada: a sobreposição pode arrancar **sem o ReplayGain da faixa seguinte** e o ganho é aplicado à faixa já audível **depois do handoff**. É intermitente porque depende de IO/cache/download e do timing da sessão de áudio.
2. **“Normalização” de volume** — o que existe **não é normalização de loudness**: é apenas leitura opcional de **tags ReplayGain** em MP3/FLAC locais. Faixas sem tags, M4A/MP4/OGG, streaming e cache temporária não recebem correção nenhuma. Isto explica “umas faixas têm muito mais volume do que outras”.

**Conclusão:** o crossfade tem um bug P0 de contrato de ganho; a normalização é uma funcionalidade incompleta por desenho, não um equalizador de volume.

---

## 2. Mapa dos sintomas

| Sintoma | Causa mais provável | Evidência |
|---|---|---|
| “Alteração do som após o crossfade, não acontece sempre” | overlap inicia sem ganho após 750 ms; `applyReplayGain` reaplica no handoff; job atrasado/target antigo | CF-01, CF-02, CF-03, CF-04 |
| “Umas faixas têm muito mais volume” | só tags ReplayGain locais MP3/FLAC; sem tags/streaming/M4A = 0 dB | NR-01, NR-02, NR-03 |
| “Não consigo perceber” | timing/cache; precisa de logs `MLibCrossfade` | CF-01/CF-02 |

---

## 3. Achados do crossfade

### CF-01 — O overlap pode começar sem o ganho da faixa seguinte (Crítico para o sintoma)
- **Evidência:** `PlaybackQueue.kt:17` `CROSSFADE_GAIN_WAIT_MS = 750L`; `:586-599` espera no máximo 750 ms; se não chegar, regista `next gain not ready …; crossfade without gain`; `:608` chama `beginCrossfade` mesmo assim.
- **Impacto:** B toca durante a sobreposição a 0 dB (ou com o ganho da faixa anterior). O ganho correto chega tarde e é aplicado no/ depois do handoff.
- **Trigger:** IO lento, ficheiro frio, download/cache, tag grande, `nextReplayGainId` desatualizado, ou `path` vazio no momento da pré-carga.
- **Correção:** ganho do próximo é **pré-condição** do overlap; se não estiver resolvido, não sobrepor (transição normal) ou esperar/adiar; nunca aplicar ganho depois de audível.
- **Teste:** `GainLoader` lento (800 ms) → nenhum overlap antes do target aplicado.

### CF-02 — `applyReplayGain` reaplica no handoff, depois de B já estar audível (Alto)
- **Evidência:** `PlaybackQueue.kt:217-220` chama `applyReplayGain` em **todos** os `onMediaItemTransition`; `:526-530` aplica no motor ativo. `CrossfadePlayer.finishHandoff` (`:506-542`) troca `active` para B e faz `invalidateState()` no fim; a transição chega depois de B estar em `userVolume`.
- **Impacto:** se o target em B não era exatamente o mesmo (CF-01/CF-03/CF-05), o `applyReplayGain` pós-handoff **muda o volume da faixa já audível** — exatamente o sintoma.
- **Correção:** no handoff, não reaplicar; o compósito já deve ter o target em B. Ou comparar com o target pré-carregado e nunca mudar depois de audível.
- **Teste:** composite fake assegura que nenhum `setTrackReplayGain` ocorre com `phase == HANDOFF`.

### CF-03 — Target antigo fica no motor inativo; novo “next” não limpa (Alto)
- **Evidência:** `PlaybackQueue.kt:493-507` cancela o job e faz `nextReplayGain = null`, mas `setNextTrackReplayGain(null,null)` só é chamado quando `item == null` (`:497-498`). Para um novo item não-nulo, o `AudioEffects` de B mantém o target anterior até o novo job terminar.
- **Impacto:** se o overlap começar antes, B toca com o ganho da faixa anterior; depois salta para o novo.
- **Correção:** limpar o target do motor inativo **sincronamente** em cada mudança de next; só aceitar overlap com target novo confirmado.
- **Teste:** mudar o next com loader pendente e provar que o target antigo é limpo antes de qualquer fade.

### CF-04 — Job de ganho atrasado pode aplicar ao motor errado após o handoff (Médio)
- **Evidência:** `CrossfadePlayer.setNextTrackReplayGain` resolve `other(active)` no momento da aplicação (`CrossfadePlayer.kt:101-104`). `PlaybackQueue` só valida `nextReplayGainId` (`:505`); `finishHandoff` não cancela o job nem invalida o id. Se o job terminar depois de `active` passar a B, o “next” aplica-se ao motor A (inativo).
- **Impacto:** normalmente inaudível (A está mudo), mas deixa target errado/estale; pode afetar a próxima transição.
- **Correção:** capturar o motor de destino quando o job é lançado, ou cancelar/invalidar `nextReplayGainJob` no handoff; usar geração.
- **Teste:** job concluído após handoff não chama o setter para o motor antigo.

### CF-05 — Fallback/transição normal usa o target antigo até o apply assíncrono (Alto)
- **Evidência:** quando não há overlap, `beginCrossfade` arma a transição normal no motor ativo (`CrossfadePlayer.kt:125-136`, `:588-597`). O target de Y só chega via `applyReplayGain` assíncrono (`PlaybackQueue.kt:217-220`, `:519-531`).
- **Impacto:** a faixa seguinte toca inicialmente com o ganho da faixa anterior; depois muda — igualmente um “salto após transição” mesmo sem crossfade verdadeiro.
- **Correção:** resolver o ganho de Y antes de armar a transição normal e aplicá-lo ao motor que vai tocar; ou neutralizar o enhancer.
- **Teste:** fallback com ganhos diferentes; target correto antes de `playWhenReady`.

### CF-06 — Sessões/efeitos podem anexar tarde; falhas são silenciosas (Médio)
- **Evidência:** `AudioEffects.kt:27-34` recria efeitos em cada `onAudioSessionIdChanged`; `:123-131` falha de construção do `LoudnessEnhancer` é engolida; `:143-154` faz `setEnabled(false) → setTargetGain → setEnabled(true)` e engole exceções.
- **Impacto:** janela sem processamento/step se a sessão de B muda no início/meio do fade; falha do efeito = 0 dB sem aviso. Transitório, mas contribui para a intermitência.
- **Correção:** aplicar target antes de audível; evitar desativar/reativar quando possível; registar falhas; retry no play/sessão.
- **Teste:** Android instrumentation com sessão a mudar durante o fade e com construtor a falhar.

### CF-07 — `setHandleAudioBecomingNoisy` não é transferido para B no handoff (Médio)
- **Evidência:** B é construído com `handleAudioFocus=false` e `setHandleAudioBecomingNoisy(false)` (`PlaybackService.kt:299-304`, `:333-347`); `transferFocus` (`CrossfadePlayer.kt:831-837`) só troca `setAudioAttributes`, não o becoming-noisy.
- **Impacto:** depois de um crossfade, desligar auscultadores pode não pausar; comportamento inconsistente com o motor A.
- **Correção:** transferir também o becoming-noisy (ou ambos os motores com o mesmo handler, com guarda de foco).
- **Teste:** desligar auscultadores após handoff → pausa.

### CF-08 — `cancel` durante HANDOFF deixa a máquina em HANDOFF (Baixo)
- **Evidência:** `TrueCrossfadeMachine.cancel` só colapsa CROSSFADING/PREROLL (`Crossfade.kt:177-183`); o early return de `finishHandoff` (`CrossfadePlayer.kt:509-511`) chama `cancelCrossfade()` em HANDOFF.
- **Impacto:** estado inconsistente; volume é restaurado por `applyVolumes`, mas a máquina não volta a IDLE.
- **Correção:** `cancel()` também colapsa HANDOFF.
- **Teste:** cancelar no handoff → fase IDLE.

---

## 4. Achados da normalização

### NR-01 — Não é normalização de loudness; é ReplayGain por tags (Crítico de expectativa)
- **Evidência:** `ReplayGain.kt:13-16` documenta apenas ID3v2/FLAC Vorbis; `normalizedGainMb` (`:41-58`) só soma tag+preamp e limita por peak; não há EBU R128/BS.1770, LUFS, gating, true peak, target ou limiter.
- **Impacto:** faixas sem tags recebem **0 dB**; não há equalização de loudness. Isto explica as diferenças.
- **Correção:** análise de loudness real (ver secção 6).

### NR-02 — Cobertura de tags muito estreita (Alto)
- **Evidência:** só `REPLAYGAIN_TRACK_GAIN`/`_PEAK` (`ReplayGain.kt:145-146`, `:273-274`); album gain/peak ignorados; MP4/M4A/OGG retornam `null`; `ReplayGainTest.kt:57-64,73-74` **codifica** essa limitação.
- **Impacto:** a maioria dos ficheiros Telegram (M4A/AAC) e muitos MP3/FLAC sem tags ficam sem correção.
- **Correção:** analisar loudness; ou parse de MP4 atoms/Ogg/Opus/APE/RVA2 e album gain como fallback.

### NR-03 — Streaming e cache temporária nunca são normalizados; cache envenena null (Alto)
- **Evidência:** `PlaybackQueue.kt:534-543`: `track.path` vazio/não-ficheiro → `null`; `ReplayGain.read` só local; o resultado `null` é cacheado (`:541`) até ao release.
- **Impacto:** faixas em streaming ou cache temporária não têm ganho; uma faixa tocada em streaming fica “sem ganho” na sessão mesmo depois de descarregada.
- **Correção:** analisar bytes/cache/download; cache por hash/fileKey; invalidar em mudança de path/download; não cachear “não pronto” como “sem tags”.

### NR-04 — `LoudnessEnhancer` pode faltar/ficar desativado; ganho negativo é incerto (Alto/Médio)
- **Evidência:** `AudioEffects.kt:123-131` engole falha de construção; `:143-154` engole falhas de `setTargetGain`; se falhar, o efeito fica desativado e `appliedLoudness` não atualiza. `LoudnessSetting.kt` passa milibels negativos diretamente.
- **Impacto:** sem feedback, o utilizador não sabe se normalizou. `LoudnessEnhancer` é documentado como amplificador; OEMs podem não atenuar ganhos negativos — hipótese a validar em dispositivo.
- **Correção:** aplicar ganho num `AudioProcessor`/`DynamicsProcessing` sample-accurate (incluindo atenuação), limiter true-peak, logs/estado por faixa.

### NR-05 — Clamps e peak: extremos ficam por corrigir; sem true peak/limiter (Médio)
- **Evidência:** `ReplayGain.kt:52-56` limita a `[-15, +12]` dB e usa sample peak; sem true peak/limiter.
- **Impacto:** faixas muito altas (>15 dB) ficam altas; boosts podem clipar/intersample; preamp positivo é descartado quando o peak limita.
- **Correção:** target LUFS, true peak, limiter -1 dBTP, clamps honestos/configuráveis.

### NR-06 — Caminho de dois motores não tem testes Android (Médio)
- **Evidência:** `CrossfadePlayer.kt:38-39` cria `AudioEffects` por motor; `:90-93` aplica em ambos; `:96-104` ativo/inativo. Não há `androidTest`.
- **Impacto:** sessões/efeitos por motor não são validados; regressões passam.
- **Correção:** instrumentation tests com sessões/efeitos mockados e handoff.

### NR-07 — UI/default prometem mais do que fazem (Médio)
- **Evidência:** a ajuda diz “ReplayGain tags em MP3/FLAC locais” (`strings.xml:645`), mas o título é “Normalization”; default é **off** (`SpotygramApp.kt:86-88`); não há estado por faixa nem aviso de streaming.
- **Impacto:** o utilizador espera equalização; obtém correção parcial/invisível.
- **Correção:** renomear para “ReplayGain (tags locais)” até haver loudness; estado por faixa; target/preamp; modo medido.

### NR-08 — M2 não fornece loudness (Informativo)
- **Evidência:** `MetadataEnrichment`/`RemoteMatch` só ano/género/confiança; `MetadataTags` só ano/género; não há ReplayGain/loudness no M2.
- **Impacto:** o M2 não resolve a normalização; são pipelines independentes.

---

## 5. O que foi descartado (para não se perder tempo)

- **Matemática do fade/volume:** o `tick` termina em gains `(0,1)`, `gainOf` do ativo devolve 1, `finishHandoff` aplica `userVolume`; não há fade residual nem volume do outgoing no novo ativo. (`Crossfade.kt:161-172`; `CrossfadePlayer.kt:797-815`.)
- **Duck de foco sistemático:** B é `handleAudioFocus=false`; só A pede foco; a transferência no handoff não escala volume. (Exceto becoming-noisy, CF-07.)
- **Data race de memória:** tudo corre no main looper/handler e Main.immediate; o problema é **ordenação de corrotinas no handoff**, não visibilidade.
- **Threading do ticker:** ok.

---

## 6. Correções recomendadas

### P0 — Crossfade: contrato de ganho (IMPLEMENTADO na 0.1.58)
1. **Nunca iniciar overlap sem o target da faixa seguinte aplicado** ao motor que vai tocar. Se não estiver pronto, transição normal (sem overlap) ou esperar; remover o caminho “crossfade without gain”.
2. **Pré-carregar o ReplayGain mais cedo** (janela/fila), não nos últimos 750 ms; cache por ficheiro/conteúdo.
3. **Cancelar/invalidar** o job de next gain no handoff; capturar o motor de destino quando o job é lançado; geração para impedir aplicação ao motor errado.
4. **Limpar o target do motor inativo** em cada mudança de next (não só quando `item == null`).
5. **Não reaplicar** `applyReplayGain` no handoff; se necessário, só se o target não estiver já confirmado em B.
6. **Aplicar efeitos antes de audível:** criar/attach do `LoudnessEnhancer` de B antes da rampa; iniciar B mudo se preciso; não desativar/reativar durante o fade.
7. **Transferir becoming-noisy** para B no handoff (ou gerir em ambos).
8. **Instrumentação** (`MLibCrossfade`): motor A/B, session id, target mB, applied, exceções, preload start/finish, wait result, handoff, old→new target, volumes, foco/noisy.
9. **Testes:** loader lento (>750 ms), job após handoff, troca de next com target antigo, `applyReplayGain` pós-handoff no-op, fallback com ganhos diferentes, cancel no handoff, becoming-noisy.

### P1 — Normalização de loudness real
1. **Análise** EBU R128 / ITU-R BS.1770-4: integrated LUFS, gating, true peak (oversampling), track e álbum.
2. **Armazenamento** por hash de conteúdo: `loudness_lufs`, `true_peak_dbtp`, `album_lufs`, `album_peak`, `analysis_version`, `analyzed_at`; invalidar em mudança de ficheiro.
3. **Ganho/target:** target LUFS configurável (-14/-16/-18/-23), modo track/album, limiter true-peak (-1 dBTP).
4. **Aplicação:** `AudioProcessor`/renderer ou mpv `loudnorm`; ganho sample-accurate, incluindo **atenuação** (não depender de `LoudnessEnhancer` para negativo).
5. **Formatos/streaming:** MP3/AAC/M4A/MP4/FLAC/Ogg/Opus/WAV; analisar bytes descarregados/cache ou pré-computar; funcionar em streaming.
6. **Job em background** persistente/resumível (o modelo de jobs/notificação já existe) com progresso e versão.
7. **UI:** modo Off / ReplayGain (tags) / Loudness medido; target/preamp; estado por faixa (analisada/por tags/sem análise/streaming); explicação.
8. **Fallback:** manter ReplayGain tags como fallback enquanto a análise não existe.

### P2 — Qualidade/testes
- Coordenar EQ + normalização (headroom), evitar boosts duplos.
- Fallback para OEMs com `LoudnessEnhancer` negativo inconsistente.
- Testes Android/instrumentation; medição de saída (AudioPlaybackCapture/loopback) em dispositivo; BT/duck/unplug; Android Auto.

---

## 7. Plano de validação em dispositivo

**Fixtures:** dois MP3 locais de ~20 s com ReplayGain sintético:
- faixa X: +6 dB, peak 1.0;
- faixa Y: −12 dB, peak 0.9;
- uma faixa M4A **sem tags**;
- crossfade 2 s; normalização ligada.

**Duas execuções:**
1. `loadReplayGain` normal (<50 ms);
2. atraso debug >750 ms para forçar o caminho “sem ganho”.

**Logs:** `adb logcat -s MLibCrossfade`; procurar:
- `next gain not ready after 750ms`;
- `begin crossfade ... gain=`;
- `handoff ... gain=`;
- novos logs de `AudioEffects` (session/target/applied/exceptions).

**Medição:** capturar RMS/loudness antes/depois da transição (AudioPlaybackCapture/loopback) e confirmar que:
- o nível não muda no handoff;
- a faixa B já entra com o target;
- o fallback não usa o target antigo.

**Extras:** desligar auscultadores após handoff (CF-07), duck/focus, BT, Android Auto.

---

## 8. Conclusão

- **Crossfade:** é um bug real e intermitente, com causa confirmada no contrato de ganho/timing; **CF-01 + CF-02** explicam o sintoma. A correção é pequena e deve ser P0.
- **Normalização:** não está “a falhar por bug”; está **incompleta por desenho**. ReplayGain-tag-only nunca igualará faixas sem tags, M4A/MP4 ou streaming. Precisa de análise de loudness real.
- **Não misturar as duas correções numa única alteração:** primeiro o contrato de ganho do crossfade + instrumentação; depois a normalização medida.

---

## 9. Estado após a 0.1.58 (08-12-2026)

**P0 — crossfade: IMPLEMENTADO na 0.1.58.**

- A sobreposição só arranca com o alvo ReplayGain da faixa seguinte **resolvido**; um resultado
  “sem tags” também conta como resolvido (alvo conhecido).
- Se o alvo não resolver dentro da janela, o timeout **salta a sobreposição** e usa o avanço
  normal — nunca “crossfade without gain”.
- O alvo antigo do motor inativo é limpo **sincronamente** em cada mudança de next.
- O job de ganho atrasado é **cancelado no handoff**, impedindo aplicação ao motor errado.
- O handoff **não reaplica** ReplayGain à faixa já audível; um alvo em cache é aplicado
  sincronamente, e uma transição automática sem alvo resolvido aplica ganho neutro.
- O **becoming-noisy** é transferido para o motor de entrada no handoff.
- `AudioEffects` e `MLibCrossfade` registam motor A/B, sessão, alvo e ganho aplicado.
- CF-08: `cancel()` durante HANDOFF colapsa para IDLE.
- Evidência: `ReplayGainReadinessTest`, `TrueCrossfadeTest` e a suite desktop completa.

**Continua por fazer (não incluído na 0.1.58):**

- **P1 — normalização de loudness real** (EBU R128/ITU-R BS.1770, LUFS integrado, true peak,
  limiter, análise por hash, MP3/AAC/M4A/MP4/FLAC/Ogg/Opus/WAV e streaming, job e UI por faixa).
  **A normalização de loudness (P1) NÃO está incluída.**
- **Validação de áudio em dispositivo**: logs `MLibCrossfade` com alvo aplicado antes de audível
  e sem mudança de nível no handoff; loader lento (>750 ms); job atrasado; becoming-noisy
  (desligar auscultadores); BT/duck; Android Auto/DHU.
- Encerrar NR-06 (instrumentation Android) e os restantes achados NR-01..NR-08.

> **Ver a secção 10** para o estado da P1 (normalização de loudness medida) após a 0.1.60.

---

## 10. Estado após a 0.1.60 (09-12-2026)

> **Nota 0.1.98 (publicada em 14-12-2026):** o estado da 0.1.60 abaixo é histórico. Desde a 0.1.98 o
> alvo por omissão é **-18 LUFS** (opções -14/-16/-18/-20/-23), o modo `MEASURED` é sempre por
> faixa e ignora tags/registos de álbum (apenas `REPLAYGAIN` legado usa tags de álbum), e há
> lookahead de pré-carregamento de loudness/envelopes/Mix. Ver `LOUDNESS-NORMALIZATION.md` §18.

**P1 — normalização de loudness medida: IMPLEMENTADA ao nível da faixa no Android.**

- **Análise:** EBU R128 / ITU-R BS.1770 integrated LUFS com K-weighting, blocos de 400 ms e hops
  de 100 ms, gating absoluto (-70 LUFS) e relativo (-10 LU), mais true peak a 4x. Aceita
  44,1/48 kHz e 1/2/6 canais; outros layouts devolvem `null`.
- **Ganho/target:** alvo por omissão -18 LUFS (opções -14/-16/-18/-20/-23; histórico 0.1.60: -16);
  teto de true peak por omissão -1 dBTP (opções -1/-2/-3/-4/-6); preamp configurável. Fórmula
  `min(alvo+preamp-LUFS, teto-truePeak)`, clamp `[-30, +12] dB`.
- **Aplicação:** ganho positivo via `LoudnessEnhancer`; ganho negativo via volume do motor
  (não depende de boost negativo do OEM); desktop mantém o caminho ReplayGain do mpv.
- **Modos/fallback:** Off / Tags ReplayGain / Loudness medida; uma medição em falta recua para
  as tags ReplayGain.
- **Armazenamento:** cache schema 16 (`loudness_tracks`/`loudness_links`/`loudness_albums`),
  invalidada por tamanho/mtime e `analysis_version`; a análise **nunca** altera o ficheiro.
- **Formatos:** MP3/FLAC/M4A/MP4/OGG Vorbis/Opus/WAV raw, 44,1/48 kHz, mono/estéreo/5.1.
- **Job:** serviço em foreground (`dataSync`) com progresso/cancelamento.
- **UI:** Definições expõem modo, alvo, teto, preamp e a tarefa de análise.

**Relação com os achados NR (histórico acima mantém-se correto para a 0.1.57):**

| Achado | Estado atual |
|---|---|
| NR-01 "não é normalização, é ReplayGain" | **Endereçado ao nível da faixa** no Android (0.1.60); a afirmação continua histórica para a 0.1.57. |
| NR-02 cobertura de tags estreita | Parcialmente mitigado pelo modo medido; o parser de tags em si continua limitado a ID3v2/FLAC. |
| NR-03 streaming/cache sem normalização | **Mitigado na 0.1.64**: um stream resolve com fallback `pending` (crossfade avança) e a análise on-demand mede cache TDLib **completa**, reutilizando `fk:`/`sha256:`. Continua sem análise **remota no servidor**; ficheiros parciais nunca são medidos. |
| NR-04 `LoudnessEnhancer`/ganho negativo | **Mitigado no código**: negativo usa volume do motor; validação OEM continua pendente. |
| NR-05 sem true peak/limiter | true peak e teto estático **implementados**; **limiter dinâmico continua ausente**. |
| NR-06 sem instrumentation Android | **Continua pendente**. |
| NR-07 UI promete mais do que faz | Mitigado: UI distingue Off / ReplayGain / Medido e anota "Android only". |
| NR-08 M2 não fornece loudness | Inalterado (pipelines independentes). |

**Continua por fazer (não incluído na 0.1.60):**

- **Ganho de álbum** (a tabela `loudness_albums` existe, mas não há cálculo/UI por álbum).
- **Limiter dinâmico / true-peak** para além do teto estático.
- **Ganho medido no desktop** e análise **remota no servidor** (a cache TDLib completa passa a
  ser analisada on-demand na 0.1.64; ver secção 11).
- **Validação em dispositivo/Android Auto** (LUFS/true peak medidos, ganho aplicado, Bluetooth,
  DHU/head-unit) e encerramento de NR-06.

---

## 11. Estado após a 0.1.64 (10-12-2026)

**Streams e cache: a resolução de ganho deixa de bloquear o crossfade.**

- **Path-independent:** `PlaybackGainResolver.load/resolve` procura a medição pela ligação da
  faixa e depois por `fk:<fileKey>` (`Library.loudnessForFileKey`), sem exigir `Track.path`.
- **Fallback/pending:** uma faixa conhecida sem medição/tags devolve
  `PlaybackGainLookup.Ready` com `fallbackGainTarget` (só pré-amplificação ≤ 0 dB) e
  `pending = true`. Isto substitui o antigo `NotReady` que **saltava a sobreposição** para
  todos os streams; o crossfade pode avançar e a análise on-demand melhora o alvo depois.
- **Análise on-demand:** `LoudnessSource.loudnessSourceFile` só mede `Track.path` ou um
  `FileState` TDLib **completo**; partial nunca é lido. Em `MEASURED` e com
  `supportsLoudnessAnalysis`, playback/preload/conclusão de ficheiro pedem a medição;
  `SpotygramApp.requestTrackLoudness`/`ensureTrackLoudness` deduplicam por `Mutex` e reutilizam
  registos `READY` (`fk:`/`sha256:`). O bulk local continua opcional.
- **Sem ganho estale:** `CrossfadePlayer.clearEngineGain` limpa o alvo quando um motor recebe
  outro item.
- **Refresh diferido:** uma mudança de definições/dados/ficheiro durante um fade marca
  `deferredGainRefresh`; `PlaybackQueue.applyReplayGain` aplica-o depois do handoff e
  `cancelCrossfadeTransition` depois do cancelamento — nunca a meio do fade.
- **Residual (mantém-se):** sem **rampa de ganho**, o upgrade do fallback para a medição (ou um
  ganho que chega depois do handoff) produz um **degrau** a meio da faixa. Ganho de álbum,
  parser de tags alargado, limiter dinâmico/true-peak e validação em dispositivo/Android Auto
  continuam pendentes.

**Evidência:** `PlaybackGainResolverTest` (16), `LoudnessOnDemandTest` (7),
`LoudnessJobSelectionTest` (7), `LoudnessPolicyTest` (13), `LoudnessStoreTest` (8),
`LoudnessSourceTest` (4); 533 testes de desktop, 0 falhas.
