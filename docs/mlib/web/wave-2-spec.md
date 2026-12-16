# Wave 2 — Especificação e decisões das melhorias MIX e âmbito Web

**Estado:** fechada — validada pelo owner em 16-12-2026  
**Data:** 16-12-2026  
**Wave mãe:** [WEB-WAVES.md](../WEB-WAVES.md)  
**Wave anterior:** [wave-1-audit.md](wave-1-audit.md) — fechada em 16-12-2026 por validação do owner  
**Baseline MLib:** branch `main`, commit `c4dc42884cddc72cf0c47cf4d83f00c99a817efd` (16-12-2026 01:21:29Z, 1 commit após a tag `v0.2.1`; versão `0.2.1`)  
**Baseline MCat-Player:** branch `main`, commit `3dab57b397fa08abbd587c087cc53f61a1db41ef` (16-12-2026 00:16:48Z); repositório privado congelado como referência  
**Alterações de código:** nenhuma — wave exclusivamente documental  
**Testes:** não executados nesta wave; os testes indicados em §11 são o âmbito previsto para a Wave 3

## 1. Objectivo

Converter a matriz da Wave 1 em especificações implementáveis e decisões explícitas para a Wave 3 (núcleo Kotlin `shared/` e integração Android) e para o planeamento/construção do MLib Web (Waves 4/5), sem alterar código-fonte nem testes nesta wave.

Em particular, esta especificação:

- fecha a semântica dos itens MIX-01 a MIX-04 (mistura manual imediata, “Seguinte” com mistura rápida, estado de cue da próxima faixa e mistura para nova fila Mix/Smart DJ);
- fixa o predicado partilhado de “mixável/elegível” e separa a prontidão de cue;
- adopta o âmbito Web/segurança/licenciamento como requisitos/referências para W4/W5;
- registra as decisões do owner de 16-12-2026 que fecham a Wave 2 e congelam o âmbito para a Wave 3.

Tudo o que aqui aparece como contrato/API nova foi validado para implementação na Wave 3; nenhuma API proposta é apresentada como existente no baseline.

## 2. Âmbito

**Incluído:**

- MIX-01 — comando explícito “Misturar Próxima Agora” com mistura manual imediata baseada em tempo;
- MIX-02 — botão/comando “Seguinte” como mistura rápida (2–4 s) quando aplicável, incluindo UI, teclas multimédia, Media Session e Android Auto;
- MIX-03 — estado partilhado, só-de-leitura, de cue da próxima faixa lógica;
- MIX-04 — início de nova fila Mix/Smart DJ/Smart Mix com mistura da faixa actual para a primeira faixa da nova fila;
- WEB-01 a WEB-07 — requisitos/referências de stack, identidade, PWA, Web Audio/Media Session, offline, Modo Carro Web e autenticação/API/segurança;
- decisões de licenciamento/notices e API/contrato;
- matriz de impacto por alvo e critérios/testes exigidos na Wave 3.

**Excluído desta wave:**

- implementação de código ou alteração de testes (Wave 3 ou posterior);
- design detalhado de ecrãs/API/offline do Web (Wave 4; construção em W5);
- integração nativa Android Auto/CarPlay no Web (D-059);
- alterações ao MCat-Player (congelado);
- descontinuação do Desktop (W7/D-060).

## 3. Factos do baseline que enquadram a especificação

Verificados estaticamente no baseline `c4dc42884cddc72cf0c47cf4d83f00c99a817efd`:

### 3.1 Núcleo de áudio/crossfade (`shared/src/main/kotlin/app/spotygram/Crossfade.kt`)

- `ALLOWED_CROSSFADE_SECONDS = [0, 2, 4, 6, 8, 12, 15, 20, 30, 45, 60]` (`Crossfade.kt:12`), com normalização por `allowedCrossfadeSeconds()`.
- Preferência de crossfade persistida tem defeito `0` (`SpotygramApp.kt:261-263`).
- `TrueCrossfadeMachine.begin` recusa sobreposição activa, ausência de próximo, entrada não pronta, repeat-one e fade `<= 0` (`Crossfade.kt:204-211`).
- Curvas `EQUAL_POWER` e `MIX` (ganhos DJ em `mixGains`, com plateau de 0,85).
- `trueCrossfadeFadeMs` faz clamp da duração ao tempo restante da faixa/speed (`Crossfade.kt:144-156`).
- `CrossfadeUiState` publica `active`, `phase`, `progress`, `fadeMs`, metadata/artwork de `outgoing`/`incoming`, `gains`, ids, `startedAtMs` e `kind`; `CrossfadePhase`, `CrossfadeCurve`, `CrossfadeMode`, `CrossfadeBadge` existem.
- Não existe actualmente comando manual de transição nem estado de cue de próxima faixa.

### 3.2 Fila e agendamento (`shared/src/main/kotlin/app/spotygram/PlaybackQueue.kt`)

- `DEFAULT_MIX_CROSSFADE_SECONDS = 8` (`PlaybackQueue.kt:27`).
- O fade efectivo usa os segundos configurados; numa fila Mix com preferência `<= 0` usa 8 s sem alterar a preferência (`PlaybackQueue.kt:1580-1584`).
- Mix activo por `mixOverride` ou `playlist.mixEnabled` (`PlaybackQueue.kt:161-170`, `isMixQueueActive()`).
- `CrossfadeTransitionTarget`; `transitionBusy() = crossfadeActive() || preparedTrueMix`; `resolveCrossfadeTransition` planeia true mix quando as análises são válidas, senão fallback adaptativo/temporizado com curva MIX.
- O scheduler recusa modo externo, fade `<= 0`, motor sem `supportsTrueCrossfade`, edição/restauro, fila vazia, repeat-one, não a tocar, duração desconhecida e ausência de próximo (`PlaybackQueue.kt:2517-2564`).
- `PlaybackQueue` não tem comando de próximo/anterior; `seekToNextMediaItem` pertence ao `Player`/motor.
- `start*` → `startInternal` cancela transição e troca de fila com corte duro (`PlaybackQueue.kt:1006-1060`, `1061-1170`); não existe caminho de blend a partir da faixa actual.
- Edições de fila (`addNext`/remover/mover/limpar/`setMode`/seleccionar) cancelam transições (`PlaybackQueue.kt:3266`, `3321`, `3382`, `3415`, `3440`, `2452`).
- Prefetch aquece actual+seguintes (5), envelopes dos próximos 2 e análises Mix da actual+próximas 3 em fila Mix activa (`PlaybackQueue.kt:1602-1671`).
- Espera de ganho limitada por `CROSSFADE_GAIN_WAIT_MS = 750L` (`PlaybackQueue.kt:17`); handoff com estabilidade de ganho D-050; o handoff de entrada completa a troca de motor e actualização de cursor.
- Não existe estado de cue visível ao utilizador.

### 3.3 UI/controlos e plataformas

- `Player.seekToPreviousMediaItem()`/`seekToNextMediaItem()` (`Player.kt:57-58`); capacidades de crossfade: `supportsTrueCrossfade`, `beginCrossfade`, `beginMixCrossfade`, `prepareTrueMix`, `beginTrueMix`, `cancelCrossfade`.
- Android: `AndroidPlayer`/`CrossfadePlayer` compósito dual-exo; UI telefone em `PlayerScreen.kt:303` e `SpotygramUI.kt:1111-1112` chama `seekToNextMediaItem`; não existe botão Mix-now.
- Superfícies existentes: `CrossfadeCard`, `CrossfadeMiniBadge`, `QueueCrossfadeStatus`, `CrossfadeUiState`.
- Desktop: `MpvPlayer` só tem próximo simples e `supportsTrueCrossfade=false`; não há crossfade/Mix no Desktop.
- Android Auto/Media Session: em `PlaybackService` o player de sessão envolve `RadioSessionPlayer` → `AndroidPlayer` → `CrossfadePlayer`; não há override de `onSkipToNext`; o “next” de AA/Media Session/Bluetooth usa o mesmo caminho de `seekToNextMediaItem()` do `CrossfadePlayer`, que faz hard-skip (cancelar crossfade e trocar). D-055: arranques transitórios ordered/repeat-off para AA, preservando o modo guardado do telefone; rádio/podcast excluídos; protecção de sincronização do controlador.
- Rádio/podcast/externo: caminho `playExternal`/`CrossfadePlayer.enterExternal`; rádio/podcast excluídos de crossfade/prefetch; repeat-one bloqueia sobreposição em todas as camadas.

### 3.4 Testes existentes relevantes (`desktop/src/test/kotlin/app/spotygram/`)

`CrossfadeTest`, `TrueCrossfadeTest`, `CrossfadeAdaptiveTest`, `CrossfadeSchedulingTest`, `CrossfadeUiStateTest`, `MixTransitionTest`, `MixAnalysisTest`, `MixPhaseLockTest`, `AutomixSchedulingTest`, `AutomixQueueSchedulingTest`, `PlaybackQueuePrefetchTest`, `PlaybackQueueHandoffGainTest`, `SmartMixTest`, `CarPlaybackPolicyTest` — testes puros e `Player` falsos.

## 4. Decisões validadas (resumo)

| ID | Decisão validada | Superfície / plataforma | Referência Wave 1 |
| --- | --- | --- | --- |
| W2-MIX-01 | Comando explícito “Misturar Próxima Agora”: mistura manual imediata baseada em tempo, curva MIX, duração efectiva `min(configurado > 0 ? configurado : DEFAULT_MIX_CROSSFADE_SECONDS=8s, 12s)` com clamp ao restante/speed via `trueCrossfadeFadeMs`; não altera preferência/automatismo; segundo toque termina/salta sem fade; filas de música; Desktop desactivado/oculto. | `shared/` (comando/estado) + UI Android + UI Web (W4/W5) | MIX-01 |
| W2-MIX-02 | “Seguinte” como mistura rápida 2–4 s quando elegível, com curva EQUAL_POWER (fila normal) ou MIX (Mix/Smart DJ/playlist mix); fade 0 = skip duro; em transição = cancelar e skip imediato; fallback para skip normal; mesma política em UI, teclas, Media Session e Android Auto (D-055). | `shared/` (política/comando) + Android (UI, Media Session, AA, teclas) + Web (mapeamento Media Session em W5) | MIX-02 |
| W2-MIX-03 | Estado partilhado só-de-leitura de cue da próxima faixa lógica (`UNAVAILABLE`/`PREPARING`/`READY`, metadata, flag opcional de plano true-mix), derivado de fila/preload/ganho; invalidações definidas; sem segredos; UI deck B/badge; Desktop `UNAVAILABLE`. | `shared/` (estado derivado) + UI Android + UI Web (W5) | MIX-03 |
| W2-MIX-04 | Iniciar nova fila Mix/Smart DJ/Smart Mix enquanto toca música mixável sem transição: blend da faixa actual (outgoing) para a primeira faixa da nova fila (incoming) com duração/curva de MIX-01 (teto 12 s), instalação atómica da nova fila e handoff para o índice 0 com D-050; fallback para início normal; Desktop inactivo. | `shared/` (`PlaybackQueue`) + UI Android + Web (W5) | MIX-04 |
| W2-WEB-01 | Stack React/Vite/TypeScript/PWA em `web/` fora do Gradle (D-057). | `web/` (W5) | WEB-01 |
| W2-WEB-02 | Reimplementação limpa com identidade/gráficos MLib; MCat-Player apenas referência funcional/visual; sem código/assets copiados (assets AI Studio excluídos). | `web/` (W4/W5) + docs/licenças | WEB-01, REJ-07 |
| W2-WEB-03 | PWA instalável + guia iOS em âmbito. | `web/` (W4/W5) | WEB-02 |
| W2-WEB-04 | Web Audio dual-deck a implementar as curvas/estado do MLib + Media Session básico em âmbito. | `web/` (W5) | WEB-03, MIX-05 |
| W2-WEB-05 | Offline IndexedDB em âmbito sujeito ao design de segurança da W4 (cookie, isolamento por perfil, quota/eviction/TTL, limpeza no logout, sem tokens em URLs/storage, regras de service worker, limites iOS). | `web/` (W4/W5) + `server/` | WEB-04, REJ-01/REJ-03/REJ-04 |
| W2-WEB-06 | Modo Carro Web opcional mais tarde; nunca AA/CarPlay nativo. | `web/` (pós-W5 opcional) | WEB-05, D-059 |
| W2-WEB-07 | Auth/sessão conforme SERVER-WAVES (cookie, CSRF/rate limits, TDLib no servidor); padrões MCat rejeitados mantêm-se rejeitados; contrato/versionamento de API e domínio Kotlin como fonte única. | `server/` + `web/` + `shared/` | WEB-08, REJ-01..REJ-06 |
| W2-WEB-08 | Reimplementação limpa com identidade MLib: MCat-Player é apenas referência funcional/visual e não tem `LICENSE`; nenhum código/asset MCat-Player é copiado (assets AI Studio excluídos); qualquer reutilização futura exige licença/notice explícito no MLib. | `web/` + licenças/notices MLib | REJ-07, §5.3 |

## 5. Predicado partilhado “mixável/elegível” e prontidão de cue

### 5.1 Predicado de elegibilidade (domínio partilhado)

Proposta: um único predicado em `shared/` (usado por MIX-01/02/04, pelo cue e pelo scheduler, sem duplicação em UI/TS) que considera uma transição/faixa seguinte **mixável/elegível** quando **todas** as condições se verificam:

| Condição | Regra |
| --- | --- |
| Tipo de conteúdo | Música apenas; exclui rádio em direto, podcasts e reprodução externa (`playExternal`/modo externo). |
| Reprodução actual | Faixa actual a tocar (`isPlaying`) e não em restauro/edição. |
| Próximo lógico | Existe próximo item lógico na fila (respeitando ordem/repeat-all; não no fim sem próximo). |
| Repeat-one | Desligado (`REPEAT_MODE_ONE` bloqueia sobreposição, consistente com `TrueCrossfadeMachine.begin` e scheduler). |
| Motor | Suporta sobreposição: Android compósito sim; Desktop não (`supportsTrueCrossfade=false`); Web implementará o seu motor (W5). |
| Próxima reproduzível | O item seguinte é reproduzível (id resolúvel, não bloqueado por erro permanente). |

Notas:

- O predicado é independente da prontidão de cue: “elegível” não implica “pronta”.
- Repeat-one activo continua a permitir o skip normal mas não mistura/overlap; rádio/podcast/externo mantêm o comportamento próprio existente.
- Em Desktop o predicado é falso (sem suporte) e os comandos ficam desactivados/ocultos sem alterar o skip normal.

### 5.2 Prontidão de cue (separada)

O estado de cue (§8) é uma camada derivada e só-de-leitura sobre:

1. janela da fila (próximo item lógico, metadata);
2. preload/estado do motor de entrada (incoming pronto ou não);
3. prontidão de ganho/loudness da próxima faixa (já aquecida pelo prefetch/espera limitada existente);
4. opcionalmente, existência de plano true-mix válido a partir das análises disponíveis.

O estado de cue nunca substitui as verificações de segurança no arranque da transição: mesmo `READY` é revalidado no momento do comando (id, fila, modo, motor, repeat, still playing).

## 6. MIX-01 — “Misturar Próxima Agora” (especificação detalhada)

### 6.1 Comando e superfícies

- Novo comando explícito no limite partilhado de reprodução/fila (`shared/`), proposto como operação de domínio na `PlaybackQueue`/controlador de reprodução, exposto ao `Player` compósito existente (nomes concretos de API a fixar na implementação W3; não existe hoje comando equivalente).
- UI Android: botão “Misturar Próxima Agora” nas superfícies de reprodução/fila/SmartMix onde faça sentido, visível/activo apenas quando o predicado (§5.1) é verdadeiro e não há transição activa; durante transição de mistura activa, o mesmo controlo funciona como “terminar/saltar”.
- UI Web (W4/W5): mesma acção/estado consumidos via contrato; sem lógica de decisão em TypeScript.
- Desktop: não suportado — comando desactivado/oculto.

### 6.2 Semântica de execução

Quando invocado e elegível:

1. **Blend imediato baseado em tempo** para a próxima faixa lógica. Não espera por análise de batida nem por um plano true-mix completo.
2. **Curva:** `MIX` (curva DJ de `mixGains`) — não `EQUAL_POWER`.
3. **Duração efectiva:** `min(configurado > 0 ? configurado : DEFAULT_MIX_CROSSFADE_SECONDS=8s, 12s)` — isto é, teto de 12 s validado pelo owner. Aplicar depois o clamp ao tempo restante da faixa actual/speed através do helper existente `trueCrossfadeFadeMs`.
4. **Preferência preservada:** não alterar `crossfadeSeconds` persistido, nem o comportamento automático, nem a duração efectiva de filas Mix existentes.
5. **Opção true-mix preparada:** pode usar um plano true-mix já preparado **apenas** se o arranque estiver dentro da tolerância existente e sem atrasar a acção; caso contrário usa a mistura MIX baseada em tempo.
6. **Ganho/loudness/handoff:** reutilizar a maquinaria existente de próximo ganho/loudness e handoff; a espera de ganho é limitada (≤ `CROSSFADE_GAIN_WAIT_MS = 750L`), após a qual se faz fallback para o próximo imediato normal (skip duro), sem deixar estado de transição parcial.
7. **Segundo toque durante transição manual activa:** termina/salta imediatamente para a faixa de entrada (incoming) sem fade (hard finish/handoff), sem reiniciar outra mistura.
8. **Filas:** aplica-se apenas a filas de música (incluindo fila Mix/Smart DJ/playlist com mix activo). Rádio/podcast/externo: indisponível.
9. **Settings:** inalteradas (crossfade, loudness, EQ, modo de repetição).

### 6.3 Exclusões e falhas

- Sem próximo lógico, repeat-one, fila vazia, a pausar, modo externo/edição/restauro, motor sem sobreposição ou Desktop: comando indisponível/não inicia transição; nenhuma alteração de estado audível.
- Próxima não pronta ou recusada na espera limitada: fallback para skip imediato normal (o mesmo caminho de `seekToNextMediaItem`), sem mistura parcial.
- Erro de stream/preparo da entrada: cancelar preparação e aplicar fallback; não alterar a fila nem a preferência.
- Edições de fila/modo durante a mistura seguem as regras existentes de cancelamento de transição (`PlaybackQueue`); o cancelamento não pode deixar ganhos/estado presos.

### 6.4 Critérios de aceitação (para W3)

- [ ] Comando disponível só quando o predicado é verdadeiro; inactivo em Desktop/rádio/podcast/externo/repeat-one.
- [ ] Mistura MIX com duração `min(configurado > 0 ? configurado : DEFAULT_MIX_CROSSFADE_SECONDS=8s, 12s)` e clamp ao restante/speed via `trueCrossfadeFadeMs`; preferência persistida e comportamento automático inalterados.
- [ ] Não espera por análises; não atrasa por falta de plano true-mix; pode reutilizar plano já dentro da tolerância sem atraso.
- [ ] Espera de ganho ≤750 ms e fallback para skip imediato normal; nenhum estado parcial.
- [ ] Segundo toque durante transição termina para incoming imediatamente sem fade.
- [ ] Testes puros de política e testes de fila com `Player` falso cobrem todos os ramos; sem regressões nas suites existentes.

## 7. MIX-02 — “Seguinte” como mistura rápida

### 7.1 Política partilhada

O comando “Seguinte” (transporte) passa a aplicar uma política partilhada, desde que:

- música a tocar; sem transição activa;
- fade efectivo `> 0` (incluindo o defeito de 8 s em fila Mix quando a preferência é 0);
- próximo mixável/elegível (§5.1) e pronto (ou preparável dentro da espera limitada);
- repeat-one desligado.

Então:

1. **Duração rápida:** `quickFade = clamp(fadeEfectivo, 2 s, 4 s)` (ou seja, `max(2 s, min(fadeEfectivo, 4 s))`), depois clamp ao tempo restante/speed via `trueCrossfadeFadeMs`.
2. **Curva:** `EQUAL_POWER` em fila normal; `MIX` quando `isMixQueueActive()` (Smart DJ/`mixOverride` ou playlist com `mixEnabled`).
3. **Fade efectivo 0:** manter o skip duro existente (sem mistura).
4. **Já em transição:** cancelar a transição e saltar de imediato (hard skip) para a faixa de entrada/next, sem fade.
5. **Próxima não pronta/recusada após espera limitada:** fallback para skip imediato normal.
6. **Rádio/podcast/externo:** comportamento actual inalterado.
7. **Sem próximo/fim de fila:** comportamento actual inalterado.
8. **Sem estado novo persistido:** nenhuma preferência ou estado de sessão novo.

### 7.2 Matriz de acção

| Estado no momento do “Seguinte” | Acção |
| --- | --- |
| Música, fila normal, fade efectivo `> 0`, sem transição, próximo pronto | Mistura rápida 2–4 s com curva `EQUAL_POWER`, clamp ao restante |
| Música, fila Mix/Smart DJ/playlist mix, fade efectivo `> 0`, sem transição, próximo pronto | Mistura rápida 2–4 s com curva `MIX`, clamp ao restante (fade efectivo 8 s se configurado 0) |
| Música, fade efectivo `0` | Skip duro existente |
| Música, transição activa (automática, manual ou outra) | Cancelar transição + hard skip imediato para incoming/next |
| Música, próximo não pronto/recusado após espera limitada | Fallback: skip imediato normal |
| Repeat-one activo | Sem mistura; comportamento de skip normal existente (sem sobreposição) |
| Rádio em direto / podcast / externo | Inalterado (sem mistura) |
| Sem próximo / fim de fila | Inalterado |
| Desktop (`supportsTrueCrossfade=false`) | Skip simples existente, inalterado |

### 7.3 Consistência entre superfícies

- A mesma política aplica-se a: botão/transporte na UI Android, teclas multimédia/hardware, Media Session e comando next do Android Auto.
- Android Auto continua a usar o mesmo caminho `CrossfadePlayer`/`seekToNextMediaItem` (sem override AA-específico de `onSkipToNext` que duplique política).
- D-055 preservado: arranques transitórios ordered/repeat-off para AA, sem gravar por cima do modo guardado do telefone, rádio/podcast excluídos, protecção de sincronização do controlador existente.
- Web (W5): o handler `nexttrack` da Media Session mapeia para o mesmo contrato/domínio; a decisão não é reimplementada em TypeScript.

### 7.4 Critérios de aceitação (para W3)

- [ ] UI, teclas, Media Session e AA produzem a mesma decisão para os mesmos estados.
- [ ] Mistura rápida limitada a 2–4 s e ao restante; curva EQUAL_POWER vs MIX conforme fila.
- [ ] Fade 0 mantém skip duro; transição activa cancela e salta imediatamente; falha de prontidão faz fallback.
- [ ] Rádio/podcast/externo, repeat-one, fim de fila e Desktop inalterados.
- [ ] D-055 e testes de política de carro existentes passam sem alterações de preferências guardadas.

## 8. MIX-03 — Estado partilhado de cue da próxima faixa

### 8.1 Estado proposto

Estado de domínio **só-de-leitura** para a próxima faixa lógica, proposto em `shared/` e publicado para as superfícies:

| Campo | Descrição |
| --- | --- |
| `status` | `UNAVAILABLE` \| `PREPARING` \| `READY` |
| `nextId` / metadata | id da próxima faixa; título, artista, álbum, artwork (quando disponíveis e sem segredos) |
| `trueMixPlanAvailable` (opcional) | flag booleana indicando se existe plano true-mix válido a partir das análises já disponíveis |

Derivação:

- `UNAVAILABLE`: sem próximo lógico, repeat-one, rádio/podcast/externo, fila vazia, Desktop (sem suporte) ou erro permanente na próxima.
- `PREPARING`: próximo lógico mixável existe, mas preload/estado do motor de entrada e/ou prontidão de ganho ainda não estão completos.
- `READY`: próximo lógico mixável, entrada pronta no motor e ganho pronto; `trueMixPlanAvailable` reflecte apenas o que já foi analisado/preparado.

### 8.2 Invalidações

O estado é recalculado/invalidado em: seek; edição da fila (adicionar próximo/remover/mover/limpar); mudança de modo/repeat; mudança de fila/fonte; erro de stream; handoff/conclusão de transição; fim de fila. Deve ser consistente com as chaves/janelas já usadas pelo prefetch/scheduler, sem criar um segundo estado de verdade concorrente.

### 8.3 Apresentação e limites

- UI Android: deck B / badge de cue com texto “Próxima pronta (Cue ✓)” e “A preparar...”; acessibilidade em PT-PT e EN (texto e semântica, não apenas cor).
- Desktop: `UNAVAILABLE`.
- Web (W5): mapeamento a partir do estado partilhado/API; Android video e outros mapeamentos ficam para depois.
- Sem segredos: não incluir sessões, tokens, URLs assinadas permanentes ou dados sensíveis; artwork deve seguir a política de mídia existente.
- O prefetch continua a ser o mecanismo existente (actual+5, envelopes dos próximos 2, análises Mix actual+3 em Mix activo); o cue é observação e **não produz alteração audível** nem inicia reprodução.
- Não há gatilho manual de pré-cue audível nesta wave.

### 8.4 Critérios de aceitação (para W3)

- [ ] Estado derivado cobre `UNAVAILABLE`/`PREPARING`/`READY`, metadata e flag opcional de true-mix.
- [ ] Invalidações acima testadas (seek, edição, modo/repeat, fonte, erro, handoff, fim).
- [ ] Desktop reporta `UNAVAILABLE`; rádio/podcast/externo e repeat-one também.
- [ ] Prefetch/cue não alteram som, fila, preferências nem disparam rede não prevista.
- [ ] Sem tokens/segredos no estado; textos/acessibilidade PT-PT/EN validados nos testes de UI/estado.

## 9. MIX-04 — Misturar faixa actual para nova fila Mix/Smart DJ/Smart Mix

### 9.1 Pré-condições

Aplica-se ao iniciar uma nova fila Mix/Smart DJ/Smart Mix (`mixOverride = true` ou playlist de origem com `mixEnabled`) quando:

- está a tocar música mixável;
- não há transição activa (`!transitionBusy()`);
- o motor suporta sobreposição (Android sim; Desktop não);
- a primeira faixa da nova fila é mixável, reproduzível e diferente da faixa actual.

### 9.2 Comportamento

1. A faixa actual é a **outgoing**; a primeira faixa da nova fila é a **incoming**.
2. Mistura com a duração/curva de MIX-01: curva `MIX`, duração efectiva = `min(crossfade configurado > 0 ? configurado : DEFAULT_MIX_CROSSFADE_SECONDS=8s, 12s)` (teto de 12 s), com clamp ao restante/speed via `trueCrossfadeFadeMs`; pode reutilizar plano true-mix já preparado dentro da tolerância sem atrasar.
3. A nova fila é construída e instalada **atomicamente**: ordem, índice inicial 0, repeat, `mixOverride`, estado de mood/continuação solicitados; a faixa actual (outgoing) **não** é inserida na nova fila.
4. O handoff de entrada completa a troca de motor e actualiza o cursor para a nova fila no índice 0, com a estabilidade de ganho D-050 existente.
5. Se a primeira faixa for a mesma que a actual, não mixável, não suportada ou ocorrer erro: usar o início normal existente (corte duro), sem instalação parcial nem transição parcial.
6. Edições durante o blend seguem as regras existentes de cancelamento de transição; a fila instalada permanece íntegra (sem estado duplicado/meio-instalado).
7. Persistência/recuperação: a fila persistida deve ser a nova fila; não pode existir duplicação da outgoing nem estado parcial após crash/restart.
8. Desktop: inactivo (início normal existente). Web: mesma semântica no contrato/motor W5.

### 9.3 Critérios de aceitação (para W3)

- [ ] Mistura MIX da faixa actual para a primeira faixa da nova fila com duração/clamp de MIX-01; outgoing ausente da nova fila.
- [ ] Instalação atómica: ordem/índice/repeat/mixOverride/mood conforme pedido; cursor 0 após handoff com D-050.
- [ ] Fallback para início normal quando primeira = actual/não mixável/sem suporte/erro, sem estado parcial.
- [ ] Edições durante blend: cancelamento consistente; fila e persistência consistentes após crash/restart.
- [ ] Desktop sem regressão; testes de fila com `Player` falso cobrem sucesso, fallbacks e cancelamento.

## 10. Âmbito Web (requisitos/referências para W4/W5)

| ID | Requisito/decisão | Fase |
| --- | --- | --- |
| W2-WEB-01 / WEB-01 | React + Vite + TypeScript + PWA em `web/` dentro do repositório MLib, fora do Gradle (D-057); toolchain Node própria. | W4 planear / W5 construir |
| W2-WEB-02 / WEB-01 | Reimplementação limpa com identidade visual e gráficos MLib; MCat-Player é apenas referência funcional/visual; sem cópia de código/assets (assets AI Studio excluídos; sem `@google/genai`/metadados AI Studio). | W4/W5 |
| W2-WEB-03 / WEB-02 | PWA instalável e guia de instalação iOS (Partilhar → Ecrã Principal) em âmbito, com manifest/ícones/textos MLib (PT-PT/EN), sem prometer AA/CarPlay nativo. | W4/W5 |
| W2-WEB-04 / WEB-03 | Web Audio dual-deck a implementar as curvas/estado do MLib (`EQUAL_POWER`/`MIX`, fade/clamp, cue) e Media Session básico (metadados, play/pause/next/prev/seek) em âmbito; sem duplicar regras em TS; stream autorizado pelo servidor. | W4/W5 |
| W2-WEB-05 / WEB-04 | Offline em IndexedDB em âmbito, sujeito ao design de segurança da W4: sessão por cookie seguro, autorização por perfil, isolamento entre perfis, quota, eviction, TTL, limpeza no logout/troca de conta, comportamento em browser partilhado/privado e limites iOS, sem tokens/sessão em URLs ou storage, regras de cache do service worker (nunca cachear respostas autenticadas sensíveis sem autorização/isolamento). | W4/W5 |
| W2-WEB-06 / WEB-05 | Modo Carro Web opcional mais tarde (UI Web full-screen não nativa); nunca apresentado como Android Auto/CarPlay nativo (D-059). | Pós-W5 opcional |
| W2-WEB-07 / WEB-08 | Auth/sessão conforme [SERVER-WAVES.md](../SERVER-WAVES.md): contas/convites/sessão MLib em cookie, CSRF/rate limits, TDLib e credenciais Telegram apenas no servidor, estados `pending_*`/`ready`, sem auto-registo/ecrãs de credenciais Telegram no Web; padrões MCat rejeitados (sessão Telegram no browser, `?session=`, `x-telegram-session`, demo, debug endpoints, caches globais `/tmp`, fetch directo ao iTunes) permanecem rejeitados. API versionada/contratada com o domínio Kotlin como fonte única e testes golden/contrato; Web não reimplementa SmartMix/mood/dedup/sanitização/Jobs. | W4/W5 + server W2/W3 |
| W2-WEB-08 | Reimplementação limpa com identidade MLib e licenciamento/notices: o MCat-Player não tem ficheiro `LICENSE` e os assets (incluindo `public/assets/aistudio/`) têm proveniência/licença não verificada; nenhum código/asset MCat-Player é copiado (referência funcional/visual apenas); excluir assets AI Studio; qualquer reutilização futura exige licença/notice explícito no MLib; a licença MIT do MLib não se estende automaticamente a material sem licença. | W4 (política) / W5 (execução) |

## 11. Impacto por alvo e testes exigidos para a Wave 3

### 11.1 Matriz de impacto

| Alvo | Impacto esperado | Não muda |
| --- | --- | --- |
| `shared/` | Predicado de elegibilidade, política de MIX-01/02, estado derivado de cue MIX-03, caminho de início com blend MIX-04 em `PlaybackQueue`; contratos internos testáveis. | Curvas `EQUAL_POWER`/`MIX`, valores permitidos de crossfade, D-024 clamp, D-050 handoff, prefetch existente, exclusões rádio/podcast/externo/repeat-one. |
| `app/` Android | Superfícies UI (botão “Misturar Próxima Agora”, deck B/badge de cue), acção MIX-04, ligação ao compósito `CrossfadePlayer`/`PlaybackService`/Media Session/AA/teclas com a política partilhada; D-055 preservado. | Preferências guardadas de crossfade/modo do telefone; comportamento de rádio/podcast/externo; sem estado AA-específico novo. |
| `desktop/` | `supportsTrueCrossfade=false`: comandos MIX-01/04 inactivos, cue `UNAVAILABLE`, “Seguinte” mantém skip simples. | `MpvPlayer`, motor de áudio e comportamento existente. |
| `server/` | Sem alteração de runtime em W3; exposição futura de contrato/API (W4/W5) para comandos/cue conforme domínio Kotlin e SERVER-WAVES. | Superfície mínima actual; segurança/padrões rejeitados. |
| `web/` | Não existe em W3; W4 especifica e W5 constrói React/Vite/TS/PWA, Web Audio dual-deck, Media Session, offline e UI, consumindo contrato do servidor/domínio. | Nada em W3. |
| `docs/decisions` | Actualizar `DECISIONS.md` com as decisões validadas (W2-MIX-* e W2-WEB-*), registar baseline e referências cruzadas em `WEB-WAVES.md`/README. | Decisões D-057..D-060 e D-013/D-015/D-024/D-045/D-050/D-055. |

### 11.2 Testes e validação exigidos na Wave 3

- **Testes puros de política:** elegibilidade mista, selecção de curva/fade, quick-fade 2–4 s, clamps, estado de cue e invalidações, matriz de decisão MIX-02.
- **Testes de fila com `Player` falso:** MIX-01 (sucesso/segundo toque/espera de ganho/fallback), MIX-02 (fade 0/transição activa/fallback/repeat/rádio/fim), MIX-03 (stream de estado e invalidações), MIX-04 (blend atómico/fallback/cancelamento/persistência), sem regressão em prefetch/handoff.
- **Suites de regressão existentes** em `desktop/src/test/kotlin/app/spotygram/`: `CrossfadeTest`, `TrueCrossfadeTest`, `CrossfadeAdaptiveTest`, `CrossfadeSchedulingTest`, `CrossfadeUiStateTest`, `MixTransitionTest`, `MixAnalysisTest`, `MixPhaseLockTest`, `AutomixSchedulingTest`, `AutomixQueueSchedulingTest`, `PlaybackQueuePrefetchTest`, `PlaybackQueueHandoffGainTest`, `SmartMixTest`, `CarPlaybackPolicyTest` — todas sem falhas.
- **Android:** build + lint sem erros; validação em dispositivo (UI, teclas, Media Session, Android Auto) fica pendente/registada como validação manual do owner.
- **Desktop:** testes desktop sem falhas; sem suporte de mistura.
- **Web:** validação apenas em W5 (fora do âmbito de W3).
- Nenhuma alteração de fonte/testes nesta wave Wave 2; os comandos e resultados de W3 serão registados no documento de fecho da Wave 3.

## 12. Pontos para validação do owner

Validação do owner em 16-12-2026:

| # | Questão | Proposta recomendada | Alternativa fácil | Decisão do owner (16-12-2026) |
| --- | --- | --- | --- | --- |
| 1 | Duração da mistura manual MIX-01/MIX-04 | Configurado `> 0`, senão 8 s, com clamp ao restante/speed; sem limite máximo adicional (respeita `ALLOWED_CROSSFADE_SECONDS` até 60 s) | Aplicar teto adicional de 12 s à mistura manual | **Teto de 12 s**: duração efectiva `min(configurado > 0 ? configurado : DEFAULT_MIX_CROSSFADE_SECONDS=8s, 12s)`, depois clamp ao restante/speed via `trueCrossfadeFadeMs`. Aplicado a MIX-01 e MIX-04; crossfade automático/Mix existente inalterados; “Seguinte” rápido mantém 2–4 s. |
| 2 | “Seguinte” rápido (MIX-02) em teclas multimédia/Media Session/Android Auto | Sim — mesma política em todas as superfícies, preservando D-055 | Aplicar apenas à UI (Android/Web) e manter skip duro em AA/teclas | **Todas as superfícies**: UI, teclas multimédia/hardware, Media Session e Android Auto, preservando D-055. |
| 3 | Estado de cue (MIX-03) | Estado partilhado em `shared/` consumido por Android/Web (Desktop `UNAVAILABLE`) | Estado apenas de apresentação na UI | **Estado partilhado `shared/` consumido por Android e Web**; Desktop `UNAVAILABLE`. |
| 4 | Offline IndexedDB (W2-WEB-05) no primeiro marco Web | Em âmbito, sujeito ao design de segurança da W4; implementação faseada em W5 | Adiar offline para depois da primeira versão Web | **IndexedDB incluído no âmbito Web**, sujeito ao design de segurança da W4 (cookie por perfil, isolamento, quota/TTL/eviction, limpeza no logout, sem tokens em URLs/storage, regras de service worker, limites iOS). |
| 5 | Política de licenciamento/assets (W2-WEB-08) | Reimplementação limpa com identidade MLib; sem copiar código/assets sem licença/notice; excluir assets AI Studio sem proveniência documentada | Permitir adaptação pontual de código MCat-Player com notice explícito, caso a licença seja confirmada | **Reimplementação limpa com identidade MLib**: sem código/assets MCat-Player copiados; MCat-Player apenas referência funcional/visual; assets AI Studio excluídos; qualquer reutilização futura exige verificação de licença e notice explícito. |

Com estas decisões, o âmbito da Wave 2 está **fechado e congelado** para a Wave 3.

## 13. Critérios de fecho da Wave 2

- [x] O owner valida esta especificação e as decisões propostas (W2-MIX-01..04, W2-WEB-01..08 e pontos de §12) — validado em 16-12-2026.
- [x] O âmbito fica congelado para a Wave 3; novos pedidos vão para o backlog da wave seguinte.
- [x] Nenhum código-fonte ou teste alterado na Wave 2.
- [x] Baselines registados e decisões validadas reflectidas em `DECISIONS.md`/`WEB-WAVES.md` (sem segredos) — D-061 a D-065.
- [x] A Wave 3 só começa depois de a Wave 2 estar declarada `fechada` — Wave 3 iniciada em 16-12-2026 após validação do owner.

## 14. Registo de fecho

**Data:** 16-12-2026  
**Estado:** fechada — validada pelo owner em 16-12-2026  
**Validação do owner:** 5 decisões aceites em §12 — (1) teto de 12 s na mistura manual MIX-01/MIX-04; (2) “Seguinte” rápido MIX-02 em todas as superfícies (UI, teclas multimédia/hardware, Media Session, Android Auto); (3) estado de cue MIX-03 partilhado em `shared/` consumido por Android/Web; (4) offline IndexedDB incluído no âmbito Web sujeito ao design de segurança da W4; (5) reimplementação limpa com identidade MLib, sem código/assets MCat-Player copiados (referência funcional/visual apenas; qualquer reutilização futura exige licença/notice).  
**Decisões registadas:** D-061 a D-065 em [DECISIONS.md](../DECISIONS.md).  
**Alterações de código:** nenhumas — Wave 2 exclusivamente documental; nenhum ficheiro de código-fonte ou teste alterado.  
**Baselines:** inalterados — MLib `c4dc42884cddc72cf0c47cf4d83f00c99a817efd` (branch `main`, 1 commit após `v0.2.1`, versão `0.2.1`); MCat-Player `3dab57b397fa08abbd587c087cc53f61a1db41ef`.  
**Testes:** não executados nesta wave; Wave 3 re-executa a baseline (1570 testes desktop registados em 0.2.1) com os novos testes.

**Estado actual:** **fechada — validada pelo owner em 16-12-2026.**
