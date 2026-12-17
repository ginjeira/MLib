# Revisão independente ao processo de mix e crossfade

**Data:** 22-12-2026  
**Âmbito:** revisão independente ao processo de mix e crossfade  
**Baseline:** MLib 0.2.6, branch `main`, commit `d720c2b` (docs commit)  
**Método:** três revisões independentes só-de-leitura (motor/Media3; fila partilhada/orquestração/UI; testes/riscos de dispositivo) + comparação de referência com o MCat-Player  
**Alterações de código/release:** nenhuma — esta revisão é apenas documental e não altera código, versões, tags nem publica releases

> **Remediação implementada (`f83d1cd`) e publicada na 0.2.7 (17-12-2026).** Os achados P0/P1 desta revisão foram endereçados no commit `f83d1cd` em `main`: supressão atómica de carga/commit, guardas de pré-carregamento, preservação de ganho em retry/próxima, sincronização atómica de janela com lookahead de 64 itens e identidade por ocorrência, encaminhamento Next/Prev no `RadioSessionPlayer`, fallback adaptativo de true-mix com limpeza/tolerâncias/reagendamento unificados, aborto seguro de buffering/erro do incoming e simetria de foco/noisy/parâmetros, `PlaybackInteractionState` observável em `StateFlow` com UI reativa, cancelamento determinístico de pendentes, cue `FAILED`/`STALLED` com timeout/retry e UI, avanço automático normal reposto, tomada externa a cancelar blend/flags, Seguinte rápido testado e reset de `Failed`. A 0.2.7 foi publicada em 17-12-2026 (versionCode 2007; tag `v0.2.7` anotada com objeto `0c819d24f3211296915172c578cf31265c18a3c1` a apontar para o commit de release `6b207bba20c76ba6916caa54a2c42828c1e36697`, release run 50063279220, https://github.com/ginjeira/MLib/releases/tag/v0.2.7, published 2026-12-17T13:31:42Z; assets arm64 29,849,935 B, x86_64 32,082,249 B, spdx 6,045 B, attestation 10,992 B, SHA256SUMS 175 B, TOOLCHAIN 567 B). Testes: **app 40 testes, 0 falhas**; **121 suites / 1670 testes desktop, 0 falhas**; servidor inalterado 7 suites / 52 testes, 0 falhas; compile/assemble/lint Android locais passaram e build/publish CI verificados (run 50063279220). Foi adicionada infraestrutura de testes Android em `app/` (Robolectric/Media3 com ExoPlayer com guião e semântica real do wrapper Media3, integrada nos testes unitários da app em CI), que não substitui áudio/foco/Android Auto reais. **A validação em dispositivo físico/Android Auto/DHU/Media Session/teclas/foco permanece pendente** e o histórico/achados abaixo mantêm-se como registo da revisão na baseline 0.2.6.

> **Fix 0.2.9 publicado na 0.2.9 em 17-12-2026.** Causa raiz confirmada da falha "Seguinte só redesenha Próxima e não faz nada": o Seguinte do transporte/Media Session encaminhado pelo `RadioSessionPlayer` chamava o seek herdado de `SimpleBasePlayer` no `CrossfadePlayer`, pelo que mesmo quando o `nextCommandHandler` iniciava a mistura, a atualização de estado pós-seek do `SimpleBasePlayer` emitia uma descontinuidade SEEK sintética; o `PlaybackQueue.onPositionDiscontinuity` tratava-a como seek do utilizador e cancelava a mistura acabada de iniciar, apenas atualizando o cue. Correção: `CrossfadePlayer.requestNext()` executa o handler mix-first da fila e o fallback normal de Seguinte diretamente através de `handleSeek`, contornando o estado de seek sintético do `SimpleBasePlayer`; `RadioSessionPlayer` e `AndroidPlayer` encaminham o Seguinte por `requestNext()`; o Seguinte do transporte no `PlayerScreen` e o Next do `MiniPlayer` chamam primeiro `mixNextNow()` e só usam o fallback normal de Seguinte quando a mistura não é elegível; o cartão de cue Próxima/botão Mix mantém-se inalterado. Testes: **app 46 testes, 0 falhas** (incluindo encaminhamento real com `MediaController`/`MediaSession`); **121 suites / 1674 testes desktop, 0 falhas**; servidor inalterado 7 suites / 52 testes, 0 falhas; compilação/lint Android locais passaram e build/publish CI verificados (run 50084873029). A 0.2.9 foi publicada em 17-12-2026 (versionCode 2009; commit de código `d3fff2f0b5a93f4b0f177fe0086548bd287e4f23`; tag `v0.2.9` a apontar para o commit de release `7b1b1fa750b13aeb427efd7893a2ba3b53dfbd24`, release run 50084873029, https://github.com/ginjeira/MLib/releases/tag/v0.2.9, published 2026-12-17T15:19:12Z; assets arm64 29,849,935 B, x86_64 32,082,249 B, attestation 11,145 B, spdx 6,045 B, SHA256SUMS 175 B, TOOLCHAIN 567 B); validação em dispositivo físico/Android Auto/Media Session/teclas/foco pendente.

> **Remediação 0.2.8 publicada em 17-12-2026.** Causa raiz confirmada da falha alternada de handoff/Next após a 0.2.7: `CrossfadePlayer.publishUiState(IDLE)` emitia estado com metadados (`active=false`, `phase=IDLE` com ids/títulos outgoing/incoming) não estruturalmente igual ao `CrossfadeUiState.IDLE` canónico; `PlaybackQueue` usava `app.crossfadeState.value != CrossfadeUiState.IDLE` como transição ocupada, pelo que `compositeTransitionActive()/crossfadeActive()` permaneciam verdadeiros após cada handoff (cartão de cue desativado, `mixNextNow` falhava/cancelava para salto duro, `attemptQuickMixNext` rejeitado para salto duro, ganho/cue/pré-carregamento adiados); um salto duro/SEEK canonizava o estado para IDLE e o ciclo seguinte voltava a misturar. Remediação: publicar IDLE canónico em fases não visíveis, verificações semânticas de visível/fase no PlaybackQueue, limpeza/retoma de ganho/cue/pré-carregamento após handoff, bug do produtor detetável no fake de teste e testes de regressão para handoffs consecutivos, salto duro e cue; botões explícitos unificados (cartão Próxima e Seguinte/Media Session/AA Next no mesmo caminho `requestUserMix` mix-first com fade manual 8 s/teto 12 s, segundo toque salto duro, fallback só quando a mistura é impossível; Next explícito mistura mesmo com crossfade automático 0; fim natural inalterado; `mixActionEnabled` partilhado). A 0.2.8 foi publicada em 17-12-2026 (versionCode 2008; commit de código `5e90508`; tag `v0.2.8` anotada com objeto `3ffbbff9601721f8a1fbbb58cc4edb5b07318467` a apontar para o commit de release `3afee52dd8ee53284ebee219b98d022b33aecef3`, release run 50076578445, https://github.com/ginjeira/MLib/releases/tag/v0.2.8, published 2026-12-17T14:37:59Z; assets arm64 29,849,935 B, x86_64 32,082,249 B, attestation 11,180 B, spdx 6,045 B, SHA256SUMS 175 B, TOOLCHAIN 567 B). Testes: **app 42 testes, 0 falhas**; **121 suites / 1673 testes desktop, 0 falhas**; servidor inalterado 7 suites / 52 testes, 0 falhas; compilação/lint Android locais passaram e build/publish CI verificados (run 50076578445). Validação física em dispositivo/Android Auto/Media Session/teclas/foco pendente. O histórico e os achados abaixo mantêm-se como registo da revisão na baseline 0.2.6 e das entregas 0.2.7/0.2.8/0.2.9.

## 1. Sumário executivo

As falhas observadas em dispositivo depois da 0.2.6 não são regressões isoladas. Resultam de um problema de desenho sistémico: existem demasiadas fontes de verdade acopladas no mesmo fluxo de reprodução — a playlist/`logicalItems`/`currentIndex` limitada do wrapper Media3, os decks activo/inactivo, o cursor/path/window da fila, as bandeiras de pending/prepared/queue-blend, dois donos de ganho e a assincronia do slide/timers. Cada hotfix recente corrigiu um sintoma numa dessas fontes sem eliminar a duplicação nem as interacções entre elas, pelo que os sintomas reaparecem noutro caminho (salto duro, Seguinte repetido, mix manual, manutenção de janela, erro/ended da próxima faixa, mudança de velocidade).

O MCat-Player parece robusto porque usa um fluxo muito mais simples: dois decks com pré-carregamento permanente e comutação atómica arbitrária, sem beat/BPM sync (apenas crossfade equal-power). O MLib tem análise de true-mix/batida mais rica, mas essa capacidade é opcional e nunca deve forçar um corte duro quando um fade é pretendido; deve degradar para um MIX adaptativo.

Consequências práticas para o planeamento:

- Não tratar os sintomas de dispositivo como bugs pontuais a corrigir por hotfix incremental.
- Parar de publicar hotfixes 0.2.x até os P0 estarem resolvidos e verificados.
- Tratar a posse de decks e o commit atómico como a fronteira arquitectural principal.
- Manter o true-mix como melhoria opcional sobre um fluxo de decks simples e sempre funcional.

### 1.1 Fronteiras da revisão

- A revisão avalia o processo de mix/crossfade do MLib na baseline indicada, incluindo motor Android/Media3, fila partilhada, orquestração, UI associada, testes e evidência de dispositivo.
- A revisão não altera código-fonte, versões, tags, releases nem documentação de estado de release.
- A comparação com o MCat-Player é apenas de referência funcional/arquitectural; o repositório MCat-Player permanece congelado.
- Devem preservar-se as fronteiras de rádio, podcasts e reprodução externa, bem como as decisões D-045, D-050 e D-055.
- As referências `ficheiro:linha` indicam o local aproximado do achado na baseline `main` `d720c2b`; não constituem alterações propostas a esses locais.

## 2. Achados prioritários

| ID | Severidade | Defeito | Referências |
| --- | --- | --- | --- |
| P0-1 | P0 | Invalidação/reentrância prematura em `CrossfadePlayer.loadCurrent`/`performMusicSeek`: `currentIndex` muda e `loadCurrent` chama `cancelCrossfade()` → `invalidateState()` enquanto o deck activo ainda é o motor antigo e `pendingDiscontinuity` ainda não foi definido; provoca `PLAYLIST_CHANGED` espúrio, seek aninhado e ganho aplicado ao motor errado. A ordenação SEEK da 0.2.6 não o evita. | `CrossfadePlayer.kt:1523-1541`, `1868-1920`, `cancelCrossfade ~1070-1140`; `PlaybackQueue.kt:768-921` |
| P0-2 | P0 | `preloadNext` durante sobreposição/handoff activo ou com deck inactivo possuído define `other(active).playWhenReady=false` e chama `armNormalAdvance`, causando dropout do áudio que entra e auto-avanço do que sai durante o fade; é accionado por manutenção de preparação/janela. | `CrossfadePlayer.kt:1368-1377`, `1951-2073`, `1225-1241`, `1849-1859` |
| P0-3 | P0 | `retryNextCue` apaga o ganho seguinte já resolvido via `clearNextTarget`, mas a fila continua a achar `nextGain.ready=true` → fallback de ganho no handoff e contabilidade errada. | `CrossfadePlayer.kt:173-227`, `2014-2039`, `2779-2796`; `PlaybackQueue.kt:2030-2050`, `818-823`, `906-935`; `ReplayGain.kt:65-79` |
| P0-4 | P0 | Janela limitada de 3 itens no wrapper + slide assíncrono por post + identidade só por `mediaId`: após handoff ou salto duro, Seguinte pode ser no-op ou repetir-all para trás antes do slide; IDs duplicados/repeat-all quebram sincronização/current/move/replace/reconciliação; o encaminhamento `RadioSessionPlayer` recalcula next/default-seek a partir do wrapper desactualizado. | `PlaybackQueue.kt:451-453`, `768-921`, `1890-1950`, `3154+`; `CrossfadePlayer.kt:1510-1521`, `1752-1789`, `2734-2744`, `1225-1228`, `1300-1336`; `RadioSessionPlayer.kt:14-35` |
| P0-5 | P0 | Thrash remove/add em `window(preserve=true)` cancela transições, reinicia a máquina e recarrega o deck inactivo em cada passo, competindo com a aplicação de ganho. | `PlaybackQueue.kt:1902-1907`; `CrossfadePlayer.kt:1245-1284`, `1923-1952` |
| P0-6 | P0 | Rejeição de true-mix faz corte duro sem fallback adaptativo; estado preparado desactualizado/memoizado; tolerância de cauda do outgoing divergente (40 vs 90 ms); scheduler não tenta novamente quando o ganho resolve mais tarde; edições de mood/janela destroem o mix preparado com a fila ociosa. `AutomixQueueSchedulingTest.kt:1293` contradiz `DEVICE-VALIDATION.md:377`. | `PlaybackQueue.kt:4095-4112`, `4251-4317`, `4573-4595`, `2903`, `3060-3075`; `CrossfadePlayer.kt:568-690` |
| P0-7 | P0 | BUFFERING/erro da faixa que entra a meio do fade continua a levar o outgoing ao silêncio e faz handoff cegamente; focus/become-noisy só afecta o outgoing até ao handoff; parâmetros de selecção de faixa aplicados apenas ao motor activo. | `CrossfadePlayer.kt:1658-1799`, `2255-2271`, `2751-2766`, `1618-1625` |
| P1-1 | P1 | Pendente de Next/Mix: paragem de 8 s e acção engolida quando o retry devolve false/sem mudança de cue; `awaitNextReady` espera o deadline completo; cancelamento pendente por definições/externo não faz skip e pendente externo não é cancelado; buffering inválido tratado como salto duro. | `PlaybackQueue.kt:3321-3367`, `3918-3950`, `3372-3381`, `3497-3512`, `573-577`, `623-629`, `2653-2658` (eventos externos `768-772`) |
| P1-2 | P1 | Pendente de UI não observável: `isMixInteractionPending()` ad-hoc sem `StateFlow`; chaves de `remember` em `canMixNext` omitem pending; `queueRevision` não é incrementado; a UI pode ficar desactualizada. | `PlaybackQueue.kt:2162`; `SpotygramUI.kt:185-188`, `1055`; `PlayerScreen.kt:583` |
| P1-3 | P1 | Cue presa em `PREPARING` para sempre em erro/ENDED/preload bloqueado: um único retry por id, sem estado failed/stalled nem timeout. | `CrossfadePlayer.kt:158-169`, `2083-2138`; `PlaybackQueue.kt:3230-3273` |
| P1-4 | P1 | IDs de faixa duplicados na reconciliação de `PLAYLIST_CHANGED` e na identidade de ocorrência (índice vs mediaId). | `PlaybackQueue.kt:789-800`, `844-871`, `3154+`; `CrossfadePlayer.kt:2738-2747`, `1300-1336` |
| P1-5 | P1 | Alterações de velocidade só reprogramam o crossfade em filas Mix, não no crossfade normal. | `PlaybackQueue.kt:721-733` |
| P1-6 | P1 | Duplo dono de ganho: `nextGain` na fila vs `nextTargetGainDb`/effects no motor, sem reconciliação; possível ganho errado no motor durante eventos assíncronos/slide de janela. | `PlaybackQueue.kt:1961-1984`, `2030-2050`, `2456-2518`; `CrossfadePlayer.kt:1880-1912`, `1779-1782`, `2014-2039` |

### 2.1 Detalhe dos P0

**P0-1 — Invalidação prematura e reentrância.** O wrapper Media3 e a fila mantêm índices e listas próprias. Quando `currentIndex` avança antes de o novo motor ser instalado, `loadCurrent` encontra o crossfade ainda "activo" sobre o motor antigo e chama `cancelCrossfade()`, que invalida estado. Nesse intervalo, `pendingDiscontinuity` ainda não está definido, pelo que callbacks de `PLAYLIST_CHANGED`/seek podem reentrar e reaplicar ganho no motor errado. A ordenação introduzida na 0.2.6 apenas reordena a acção SEEK; não fecha a janela de reentrância.

**P0-2 — Preload a mexer em decks possuídos.** `preloadNext` parte do princípio de que o "outro" deck está livre. Durante sobreposição, handoff ou posse de um deck inactivo, esse pressuposto falha: coloca `playWhenReady=false` no deck que está a entrar e arma o avanço normal, o que pode silenciar a faixa incoming ou auto-avançar a outgoing a meio do fade. Qualquer manutenção de preparação/janela pode disparar o caminho.

**P0-3 — Ganho apagado no retry.** `retryNextCue` limpa o alvo de ganho do motor com `clearNextTarget`, mas não invalida/actualiza o registo `nextGain` da fila. A fila continua a considerar o ganho pronto; no handoff, o motor cai para fallback ou não aplica o ganho esperado, gerando desnível audível e contabilidade divergente.

**P0-4 — Janela limitada, slide assíncrono e identidade frágil.** O wrapper contém apenas três itens e é actualizado por mensagens assíncronas. Após handoff ou salto duro, um Seguinte imediato pode ser no-op ou, com repeat-all, andar para trás porque o slide ainda não ocorreu. A identidade por `mediaId` colide em duplicados/repetições, quebrando sincronização de current/move/replace/reconciliação. O `RadioSessionPlayer` recalcula next/default-seek sobre este wrapper desactualizado.

**P0-5 — Thrash de janela.** `window(preserve=true)` faz remoções e adições alternadas; cada passo cancela transições em curso, reinicia a máquina de estados e recarrega o deck inactivo, criando corridas com a aplicação de ganho e possível perda de áudio.

**P0-6 — True-mix sem degradação e estado preparado inconsistente.** Quando o plano de true-mix é rejeitado, o caminho faz corte duro em vez de cair para um MIX adaptativo. O estado preparado pode ficar memoizado/desactualizado, as tolerâncias de cauda do outgoing estão desalinhadas (40 vs 90 ms), o scheduler não repete quando o ganho só resolve depois, e edições de mood/janela com a fila ociosa destroem o mix preparado. O teste desktop (`AutomixQueueSchedulingTest.kt:1293`) contradiz o documento de validação (`DEVICE-VALIDATION.md:377`).

**P0-7 — Falhas do incoming e focus assimétricos.** Se a faixa que entra fica em BUFFERING ou falha a meio do fade, o outgoing continua a ser reduzido até ao silêncio e o handoff é feito cegamente. Focus/become-noisy só é aplicado ao outgoing até ao handoff, e os parâmetros de selecção (DSP/EQ/normalização) são aplicados apenas ao motor activo, podendo deixar o incoming com processamento diferente durante a sobreposição.

### 2.2 Detalhe dos P1

**P1-1 — Pendente de Next/Mix com paragem longa e acções engolidas.** Quando o retry devolve `false` ou não há mudança de cue, a acção pendente pode ficar 8 s à espera e ser engolida sem efeito visível. `awaitNextReady` percorre o deadline completo mesmo que o estado já seja conhecido. Cancelamentos vindos de definições ou de eventos externos não executam skip, e um pendente originado externamente não é cancelado. Buffering inválido é tratado como salto duro, ignorando a política de transição.

**P1-2 — Estado pendente não observável pela UI.** `isMixInteractionPending()` é consultado ad-hoc, sem `StateFlow` próprio; as chaves de `remember` em `canMixNext` não incluem pending e `queueRevision` não é incrementado nestas transições. A UI pode continuar a mostrar um estado antigo (botão ou cue desactualizados) enquanto o interior da fila já mudou.

**P1-3 — Cue presa em preparação.** Em erro, `ENDED` ou preload bloqueado, a cue pode permanecer `PREPARING` indefinidamente: existe apenas um retry por id e não há estado `FAILED`/`STALLED` nem timeout. Uma tentativa repetida do utilizador não obtém feedback nem fallback determinístico.

**P1-4 — Identidade de faixa duplicada.** A reconciliação de `PLAYLIST_CHANGED` e a identidade de ocorrência tratam `mediaId` como único, quando a fila pode conter duplicados/repetições. Tal afecta sincronização, cálculo de current, operações move/replace e reconciliação com a janela Media3.

**P1-5 — Velocidade não reprograma crossfade normal.** A alteração de velocidade recalcula o agendamento do crossfade apenas em filas Mix; em filas normais com crossfade activo, a duração/instante do fade pode ficar desalinhada face à nova velocidade.

**P1-6 — Duplo dono de ganho sem reconciliação.** A fila mantém `nextGain` e o motor mantém `nextTargetGainDb`/effects, sem reconciliação explícita. Durante eventos assíncronos ou slide de janela, o ganho pode ser aplicado ao motor errado ou perdido, produzindo desníveis audíveis e estado divergente.

### 2.3 Fontes de verdade acopladas (causa sistémica)

O mesmo facto de reprodução é representado em sítios diferentes, sem um dono único:

1. **Wrapper Media3:** playlist/`logicalItems` limitada a três itens e `currentIndex`.
2. **Decks:** estado activo/inactivo, `playWhenReady`, posição e motor de cada deck.
3. **Fila:** cursor, path, janela lógica e operações move/replace.
4. **Bandeiras de fase:** pending, prepared, queue-blend e handoff.
5. **Ganho:** `nextGain` na fila e `nextTargetGainDb`/effects no motor.
6. **Tempo/assincronia:** slide de janela por post, timers de fade e callbacks Media3.

Qualquer hotfix que actualize apenas uma destas fontes cria uma janela em que as restantes divergem, o que explica a recorrência dos sintomas em caminhos diferentes após cada release.

## 3. Lacuna de testes e risco de dispositivo

A suite desktop (121 suites / 1641 testes) cobre apenas a lógica partilhada/desktop e duplos de teste; o módulo `app/` não tem testes (`app/build.gradle.kts:218+`, sem `app/src/test` nem `app/src/androidTest`). Os duplos divergem do Media3 real e escondem precisamente os defeitos de dispositivo:

- Saltos duros, eventos de cue e eventos de motor são sintéticos e síncronos, ao contrário do estado assíncrono do wrapper Media3 e dos listeners reais.
- Limites de edição (`Edit`) estritos nos duplos não reproduzem janelas de playlist reais nem reconciliações tardias.
- Semântica de `playWhenReady` simplificada (não modela `false` esquecido num deck inactivo possuído, P0-2).
- Eventos assíncronos (slide por post, callbacks de erro/buffering, timers) não intercalam como no dispositivo.
- Verificações de true-mix ausentes: não cobrem rejeição, fallback, tolerância de cauda 40/90 ms, memoização nem ganho tardio (P0-6).
- Cue boolean em vez de máquina de estados com failed/stalled/timeout (P1-3).
- Sem testes de focus, DSP/EQ, Compose, Media Session, Android Auto, teclas ou dispositivo real.
- A UI testada não observa o estado pendente real (P1-2), pelo que falhas de reactividade não aparecem em testes desktop.

**Porque é que cada hotfix passou CI/testes locais e falhou em dispositivo:** os testes exercitam sequências síncronas e limpas no duplo determinístico, com uma única fonte de verdade simulada. No dispositivo, entram em jogo reentrância de callbacks, ordem e latência variáveis, `playWhenReady` real, edições de playlist do sistema, erros/buffering reais e posse de decks partilhada. Assim, cada correcção passou o caminho testado sem fechar as janelas de corrida ou os caminhos alternativos que o dispositivo percorre.

### 3.1 Porque cada hotfix recente passou testes locais

| Hotfix | Correcção sintomática | Porque não fechou o defeito de dispositivo |
| --- | --- | --- |
| 0.2.3 | Cue deixa de ficar presa em preparação; Seguinte aplica mistura rápida; botão mix-now visível nas filas aplicáveis | Testado com cue/eventos sintéticos e síncronos; não cobre preload a tocar em deck possuído nem falhas assíncronas do incoming |
| 0.2.4 | Pré-carregamento do ganho da faixa seguinte durante mix preparado e diagnósticos de cue | O retry ainda limpa o alvo sem reconciliar `nextGain`; estado preparado/memoizado e scheduler continuam sem validação real de Media3 |
| 0.2.5 | Cue/deck sempre acionável, fallback determinístico de Seguinte, espera até 8 s, retry de pré-cue e UI pendente | Pending não é observável por `StateFlow`/revisão e a espera longa pode engolir a acção sem mudança de cue |
| 0.2.6 | Cue/Seguinte após salto duro e janela lógica a acompanhar a faixa actual | Reordena SEEK mas mantém `cancelCrossfade`/invalidação prematura, janela de 3 itens com slide pós-assíncrono e identidade só por `mediaId` |
| 0.2.8 (publicada em 17-12-2026) | IDLE canónico em `publishUiState`, verificações semânticas de transição no `PlaybackQueue`, retoma de ganho/cue/pré-carregamento e botões explícitos unificados mix-first (8 s/teto 12 s) | Testes de regressão cobrem handoffs consecutivos, salto duro, cue e botões unificados no duplo; build/publish CI verificado (run 50076578445); validação em dispositivo/Android Auto/Media Session/teclas/foco ainda pendente |
| 0.2.9 (publicada em 17-12-2026) | `CrossfadePlayer.requestNext()` executa o handler mix-first/fallback diretamente via `handleSeek` sem o SEEK sintético do `SimpleBasePlayer`; `RadioSessionPlayer`/`AndroidPlayer` encaminham Next por `requestNext()`; Seguinte do `PlayerScreen`/Next do `MiniPlayer` chamam `mixNextNow()` primeiro com fallback normal só quando não elegível | Testes de regressão incluem encaminhamento real `MediaController`/`MediaSession`; app 46 testes, 121 suites / 1674 testes desktop e servidor 52 testes, 0 falhas; compilação/lint Android locais e build/publish CI verificados (run 50084873029); validação em dispositivo/Android Auto/Media Session/teclas/foco pendente |

Em todos os casos, o duplo desktop confirma o caminho síncrono corrigido, mas não reproduz as janelas de reentrância/reconciliação do Media3 nem os atrasos de callbacks do dispositivo.

**Recomendações de teste:**

- Testes ao nível de `app/` em Robolectric/JVM com Media3 real ou utilitários de teste oficiais; alternativa: extrair a máquina de estados de decks para `shared/` e testá-la isoladamente.
- Testes instrumentados de áudio/Media Session/teclas e cenários de focus e Android Auto.
- Duplo determinístico estrito, sem atalhos síncronos, com relógio virtual e controlo explícito de callbacks pendentes.
- Matriz de reprodução: filas normal/Mix/Smart DJ; crossfade 0 s e 8 s; Next, salto duro, Next repetido/rápido, mix-now, cue; slide de janela; erros/buffering; handoff; focus; Android Auto.
- Validação em dispositivo com `logcat` e verificação de eventos Media3/ganho/estado de decks.

## 4. Comparação com o MCat-Player

O MCat-Player usa dois decks sempre pré-carregados e um único fluxo `triggerDualDeckCrossfade`, com pré-cue imediato, mix-now/Seguinte manual e blend para a nova mix. A comutação é atómica e arbitrária, sem estado intermédio de playlists limitadas nem reconciliação posterior. Não tem sincronização de batida/BPM: o crossfade é equal-power.

O MLib tem análise de true-mix e phase-lock mais rica, mas essa riqueza deve ser uma melhoria opcional por cima de um fluxo de decks simples, nunca um pré-requisito que provoque corte duro. Recomenda-se adoptar o modelo de posse de decks/invariantes mais simples do MCat-Player e manter o true-mix como camada de aperfeiçoamento, com fallback adaptativo.

### 4.1 Quadro comparativo

| Aspecto | MCat-Player | MLib 0.2.6 |
| --- | --- | --- |
| Decks | Dois decks sempre pré-carregados | Dois decks com posse/inactividade gerida por várias fontes |
| Comutação | Atómica e arbitrária | Acoplada ao wrapper Media3, índice, janela e slide assíncrono |
| Fluxo de crossfade | Um único `triggerDualDeckCrossfade` | Vários caminhos (normal, Mix, smart, manual, blend) com bandeiras próprias |
| Cue | Pré-cue imediato | `PREPARING`/`READY` com retries e invalidações |
| Interacção manual | Mix-now/Seguinte directo | Política partilhada + estado pendente + fila |
| Sincronização de batida | Inexistente; equal-power apenas | True-mix/phase-lock opcional, mais rico |
| Ganho | Dono único no fluxo de decks | Fila e motor com alvos/estado de ganho separados |
| Resultado observado | Comportamento previsível | Falhas recorrentes após hotfixes sucessivos |

Conclusão: a complexidade extra do MLib deve ser isolada em camadas opcionais (true-mix/gain analysis), preservando as invariantes simples de posse e comutação de decks do MCat-Player.

## 5. Arquitectura-alvo e plano de remediação recomendados

Prioridade aos P0; congelar hotfixes de releases 0.2.x até estarem corrigidos.

1. **Máquina de estados explícita de decks** como única fonte de verdade: `active/outgoing/incoming`, IDs de ocorrência, fase e token de geração. Nenhum outro componente guarda cópias concorrentes do estado de deck.
2. **Comutação/commit atómico** com callback explícito `onDeckCommitted` para a fila; nenhuma invalidação antes do commit (resolve P0-1).
3. **`preloadNext` nunca toca num deck possuído** (activo/outgoing/incoming) e não arma avanço automático durante fade/handoff (resolve P0-2).
4. **Único dono de ganho**, reaplicado nos pontos atómicos de início/handoff, com reconciliação explícita entre fila e motor (resolve P0-3 e P1-6).
5. **Actualização lógica de janela atómica/diff** (sem thrash remove/add) e recarga apenas do deck inactivo e não possuído (resolve P0-5).
6. **Identidade por ocorrência** (não só `mediaId`) em toda a fila, wrapper e reconciliação; incluir repetição-all/repetições (resolve P0-4 e P1-4).
7. **True-mix com fallback adaptativo** para MIX antes de qualquer corte duro; estado preparado com validade/tolerâncias coincidentes e retry do scheduler (resolve P0-6).
8. **Estados assíncronos explícitos** de falha/pendente (`StateFlow`) e cue com `FAILED`/timeout; UI reactiva com revisão de fila incrementada (resolve P0-7, P1-1, P1-2, P1-3).
9. **Um único dono de AudioFocus** ou focus gerido sobre ambos os decks; tratamento simétrico de becoming-noisy/focus no incoming (resolve P0-7).
10. **Reprogramar crossfade em mudanças de velocidade** também para filas normais (resolve P1-5).
11. **Preservar** decisões D-045, D-050 e D-055 e as fronteiras rádio/podcast/externo.

### 5.1 Faseamento proposto

1. **Fase A — P0 de decks e fila (P0-1, P0-2, P0-4, P0-5).** Introduzir a máquina de estados/posse, commit atómico com `onDeckCommitted`, janela lógica atómica e identidade por ocorrência. Sem estes alicerces, os restantes P0 continuam a competir por estado.
2. **Fase B — P0 de ganho e true-mix (P0-3, P0-6).** Unificar o dono de ganho, reconciliar fila/motor e adicionar fallback adaptativo MIX com tolerâncias coerentes e retry do scheduler.
3. **Fase C — P0/P1 de falhas, focus e pendentes (P0-7, P1-1, P1-2, P1-3).** Introduzir estados assíncronos explícitos, tratamento simétrico de focus/incoming, cue com `FAILED`/timeout e pendentes observáveis.
4. **Fase D — P1 restantes (P1-4, P1-5, P1-6).** Fechar identidade duplicada, reprogramação por velocidade e reconciliação final de ganho, mantendo as fronteiras rádio/podcast/externo e as decisões D-045/D-050/D-055.

## 6. Plano de verificação e critérios de saída

1. Antes de alterar código, escrever testes que falhem para cada P0 contra o Media3/engine seam real (não apenas duplos desktop).
2. Cobrir a matriz de reprodução da secção 3 em testes de integração determinísticos com tempo virtual.
3. Compilação/lint Android local não é suficiente; exigir testes de integração e validação em dispositivo com `logcat`.
4. Considerar corrigido apenas quando a matriz P0 completa passar em testes e em dispositivo.
5. Só então preparar uma única release com changelog pequeno; não publicar hotfixes intermédios 0.2.x enquanto os P0 estiverem em aberto.

### 6.1 Matriz mínima de verificação

| Eixo | Casos obrigatórios |
| --- | --- |
| Fila | Normal, Mix, Smart DJ/Smart Mix |
| Crossfade | 0 s (salto duro), 8 s (fade normal) |
| Comandos | Seguinte, Seguinte repetido/rápido, salto duro, mix-now, cue |
| Janela | Slide de janela durante reprodução, durante consulta de cue e durante fade |
| Falhas | Buffering/erro no incoming, `ENDED`, preload bloqueado |
| Transições | Handoff, sobreposição activa, deck inactivo possuído, mudança de velocidade |
| Sistema | Focus/becoming-noisy, DSP/EQ, Media Session, Android Auto, teclas |
| Observabilidade | UI reactiva, estados pendente/falha, `logcat` e eventos Media3 |

### 6.2 Critérios de saída

- Cada P0 tem pelo menos um teste que falha na baseline `d720c2b` e passa após a correcção.
- A matriz da secção 6.1 passa em testes de integração determinísticos com tempo virtual.
- A mesma matriz passa em dispositivo Android com evidência de `logcat` e verificação de Media Session/Android Auto/teclas/focus.
- Não existem caminhos de corte duro quando um fade é pretendido e o true-mix é rejeitado.
- Existe um único dono de ganho e de posse de decks, com reconciliação verificada em mudanças de janela/velocidade.
- A UI observa explicitamente estados pendentes/falha e cue, sem depender de consultas ad-hoc.
- Só depois destes critérios é preparada uma única release com changelog pequeno.

## 7. Limitações desta revisão

- Revisão estática de código; não houve acesso a dispositivo nem a `logcat` durante esta revisão.
- As conclusões baseiam-se na leitura do código e na semântica conhecida do Media3; algumas severidades dependem de confirmação em dispositivo.
- Os números de linha referem-se à baseline `main` `d720c2b`; podem variar ligeiramente noutros ramos/commits.
- Não foram executados testes nem builds durante esta revisão; os resultados de testes citados são os registados na baseline documental.
- A confirmação de gravidade final de cada achado deve ser feita com reprodução em dispositivo e logs reais.
- Nenhuma alteração de código, versão, tag ou release foi feita; apenas documentação.
