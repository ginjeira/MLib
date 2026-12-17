# Wave 3 — Implementação no núcleo Kotlin e Android

**Estado:** em curso — slices 1 a 4 implementadas e incluídas na 0.2.2 publicada em 16-12-2026, com hotfix incluído na 0.2.3 publicada em 16-12-2026 (tag `v0.2.3` em/a partir de `57e2be7`, release run `49821290198`), hotfix incluído na 0.2.4 publicada em 16-12-2026 (versionCode 2004; tag `v0.2.4` anotada `a1d8fbcc` a apontar para `1d5d0a6`, release run `49839575756`), hotfix incluído na 0.2.5 publicada em 16-12-2026 (versionCode 2005; tag `v0.2.5` anotada com objeto `65cb1c59a37b7c056a937c32c657950b1fd3db95` a apontar para `a5379ffa6e8af179ddb608be45ada20037cbb926`, release run `49893169941`) e hotfix incluído na 0.2.6 publicada em 16-12-2026 (versionCode 2006; tag `v0.2.6` anotada com objeto `e5e2a946cee47a0f313ddaca981476bacb840cd4` a apontar para `ba6024383f2e7d181fe2acb324e12e26997e965f`, release run `49901183711`); 121 suites / 1641 testes desktop, 0 falhas; servidor 7 suites / 52 testes (52 testes), 0 falhas; compilação/build/lint Android e release APK verificados localmente e em CI (run `49901183711`; anteriormente `49893169941` e `49839575756`); validação física em dispositivo/Android Auto/Media Session/teclas e registo de fecho pendentes
**Data:** 16-12-2026  
**Wave mãe:** [WEB-WAVES.md](../WEB-WAVES.md)  
**Wave anterior:** [wave-2-spec.md](wave-2-spec.md) — fechada em 16-12-2026 por validação do owner  
**Baseline MLib:** branch `main`, commit `c4dc42884cddc72cf0c47cf4d83f00c99a817efd` (16-12-2026 01:21:29Z, 1 commit após a tag `v0.2.1`; versão `0.2.1`)  
**Baseline MCat-Player:** branch `main`, commit `3dab57b397fa08abbd587c087cc53f61a1db41ef` (16-12-2026 00:16:48Z); repositório privado congelado como referência  
**Especificação de entrada:** [wave-2-spec.md](wave-2-spec.md) e decisões D-061 a D-065 em [DECISIONS.md](../DECISIONS.md)  
**Remediação implementada (0.2.7 em preparação):** o commit `f83d1cd` em `main` endereça os achados P0/P1 da revisão independente de mix/crossfade (sem tag/release/commit de release nesta preparação), com **app 40 testes, 0 falhas**, **121 suites / 1670 testes desktop, 0 falhas** e servidor inalterado 7 suites / 52 testes, 0 falhas; compile/assemble/lint Android locais passaram com flags do SDK. Foi adicionada infraestrutura de testes Android em `app/` (Robolectric/Media3, ExoPlayer com guião e semântica real do wrapper Media3, nos testes unitários da app em CI), que não substitui áudio/foco/Android Auto reais. **A validação em dispositivo físico/Android Auto/Media Session/teclas/foco e o fecho da Wave 3 permanecem pendentes; a Wave 3 continua em curso.**

**Alterações de código:** slices 1 (política/cue partilhados), 2 (núcleo MIX-01/MIX-02/MIX-03), 3 (MIX-04) e 4 (UI Android) — incluídas na 0.2.2 publicada em 16-12-2026, com hotfix de cue/mistura/botão Mix incluído na 0.2.3 publicada em 16-12-2026 (run `49821290198`), hotfix de pré-carregamento do ganho seguinte durante mix preparado e diagnósticos de cue incluído na 0.2.4 publicada em 16-12-2026 (run `49839575756`) hotfix de gestão de cue/deck sempre acionável incluído na 0.2.5 publicada em 16-12-2026 (run `49893169941`) e hotfix de cue/Seguinte após salto duro incluído na 0.2.6 publicada em 16-12-2026 (run `49901183711`); compilação/build/lint Android e release APK verificados localmente e em CI; validação física em dispositivo/Android Auto/Media Session/teclas pendente

## 1. Objectivo

Implementar no núcleo Kotlin (`shared/`) e na integração Android (`app/`) as melhorias MIX-01 a MIX-04 validadas na Wave 2, com a política partilhada e testes, sem duplicar regras em TypeScript e sem alterar o comportamento do Desktop, rádio, podcasts ou reprodução externa.

## 2. Âmbito

**Incluído:**

- W2-MIX-01 — comando explícito “Misturar Próxima Agora”: mistura manual imediata baseada em tempo, curva MIX, duração `min(configurado > 0 ? configurado : DEFAULT_MIX_CROSSFADE_SECONDS=8s, 12s)` com clamp ao restante/speed via `trueCrossfadeFadeMs`; segundo toque termina/salta sem fade; espera de ganho limitada a 750 ms com fallback de skip normal.
- W2-MIX-02 — “Seguinte” como mistura rápida 2–4 s nas superfícies UI, teclas multimédia/hardware, Media Session e Android Auto, com política partilhada, curvas EQUAL_POWER/MIX, fade 0 = skip duro, transição activa = cancelar + skip imediato, fallback normal e D-055 preservado.
- W2-MIX-03 — estado partilhado só-de-leitura de cue da próxima faixa (`UNAVAILABLE`/`PREPARING`/`READY`, metadata, flag opcional de true-mix, invalidações), consumido por Android e Web (Web em W5); Desktop `UNAVAILABLE`.
- W2-MIX-04 — blend da faixa actual para a primeira faixa de uma nova fila Mix/Smart DJ/Smart Mix com duração/curva de MIX-01 (teto 12 s), instalação atómica da nova fila (outgoing fora da nova fila, índice 0, D-050) e fallback para início normal.
- Núcleo Kotlin em `shared/` e ligação/UI/strings/testes em `app/`.
- Reexecução das suites desktop existentes e novos testes de política/fila.

**Excluído desta wave:**

- mistura/crossfade no Desktop (comandos MIX-01/04 inactivos, cue `UNAVAILABLE`, “Seguinte” mantém skip simples);
- runtime de servidor ou Web nesta wave (contrato/API e cliente Web ficam para W4/W5);
- integração nativa Android Auto/CarPlay no Web (D-059);
- alterações ao MCat-Player (congelado);
- descontinuação do Desktop (W7/D-060).

## 3. Expectativa de testes baseline

Os documentos de release de 0.2.1 registam **1570 testes desktop, 0 falhas** (D-056; release run `49690886903`) como baseline de referência. Na Wave 3, a suite desktop foi re-executada com os novos testes de política, fila, MIX-04 e UI/strings: **121 suites, 1641 testes, 0 falhas, 0 erros** (1622 na 0.2.2, 8 novos no hotfix 0.2.3, 1 novo no hotfix 0.2.4, 7 novos no hotfix 0.2.5 e 3 novos no hotfix 0.2.6) via `JAVA_HOME=/opt/jdk ./gradlew :desktop:test --offline --console=plain`, e a suite de servidor com **7 suites / 52 testes, 0 falhas**; a suite focada Mix/Wave3 (52 testes) passou 5 execuções consecutivas (ver secção 5). A baseline Android (`app/`) não foi compilada inicialmente por ausência de Android SDK/toolchain; posteriormente, a compilação/build/lint Android local (compileDebugKotlin/assembleDebug/lintDebug) e o build/publish CI com APK release (run `49901183711` na 0.2.6; anteriormente `49893169941` na 0.2.5, `49839575756` na 0.2.4 e `49821290198` na 0.2.3) foram verificados, mas a validação física em dispositivo Android, Android Auto, Media Session e teclas e o fecho da Wave 3 continuam pendentes.

## 4. Trabalho planeado

- [x] **Predicado/política partilhada (`shared/`):** elegibilidade “mixável” (música, a tocar, próximo lógico, repeat-one off, motor com sobreposição, próxima reproduzível) e prontidão de cue separada, sem duplicação em UI/TS.
- [x] **Comando de mistura manual (MIX-01):** operação de domínio `PlaybackQueue`/controlador exposta ao `Player` compósito; curva MIX; duração com teto 12 s e clamp via `trueCrossfadeFadeMs`; preferência preservada; segundo toque = hard finish; espera de ganho ≤750 ms e fallback skip normal; estado de transição sem resíduos.
- [x] **Política “Seguinte” (MIX-02) em todas as superfícies:** mesma decisão para UI, teclas multimédia/hardware, Media Session e Android Auto; EQUAL_POWER em fila normal, MIX em fila Mix; quick fade 2–4 s; fade 0, transição activa, repeat-one, rádio/podcast/externo e fim de fila conforme especificação; D-055 preservado.
- [x] **Estado de cue (MIX-03):** estado derivado só-de-leitura em `shared/` com `UNAVAILABLE`/`PREPARING`/`READY`, metadata, `trueMixPlanAvailable` opcional e invalidações consistentes com prefetch/scheduler; sem segredos nem alteração audível; Desktop `UNAVAILABLE`; exposição para Android/Web.
- [x] **Blend para nova fila Mix/Smart DJ (MIX-04):** blend automático da música actual para uma nova fila Mix/Smart DJ/Mix playlist (outgoing ausente da nova fila; instalação atómica da nova fila/índice 0 com persistência; duração/curva de MIX-01 com teto manual de 12 s, fallback 8 s e clamp; readiness/gain limitados; fallback hard-switch; segurança de cancelamento/handoff; Desktop mantém hard-cut; caminho de continuação de mood).
- [ ] **Android (`app/`):** botão “Misturar Próxima Agora” e acção MIX-04, deck B/badge de cue, textos/acessibilidade PT-PT/EN, ligação a `CrossfadePlayer`/`PlaybackService`/Media Session/AA/teclas sem override AA-específico que duplique política. *(Slice 4 feita: `CrossfadeUi.kt` com `NextCueCard` — estado do Deck B pronto/preparando e artwork remoto seguro/acessibilidade; `PlayerScreen.kt` com botão mix-now/finish e cue card no player completo/queue sheet; `SpotygramUI.kt` com ligação `cueState`/`canMixNow`/`mixNextNow`; strings PT-PT/EN e descrições correspondentes; `Wave3UiStringsTest`. Build/lint Android local e build/publish CI com APK release verificados (run `49901183711`; anteriormente `49893169941` na 0.2.5, `49839575756` na 0.2.4 e `49821290198` na 0.2.3); incluído na 0.2.3, 0.2.4, 0.2.5 e 0.2.6 publicadas em 16-12-2026; falta validação física em dispositivo Android.)*
- [ ] **Testes:** testes puros de política/elegibilidade/cue/invalidações, testes de fila com `Player` falso para MIX-01..04, regressão das suites desktop existentes e build/lint Android. *(Feitos: política/cue, fila MIX-01..04, MIX-04 e UI/strings com teste desktop; suite desktop com 121 suites/1641 testes/0 falhas/0 erros (8 novos na 0.2.3, 1 novo na 0.2.4, 7 novos na 0.2.5 e 3 novos na 0.2.6), servidor 7 suites/52 testes/0 falhas e suite focada Mix/Wave3 com 52 testes em 5 execuções consecutivas. Compilação/build/lint Android local e build/publish CI com APK release verificados (run 49901183711; anteriormente 49893169941 na 0.2.5, 49839575756 na 0.2.4 e 49821290198 na 0.2.3); falta validação física Android/dispositivo.)*
- [ ] **Documentação:** actualizar decisões/estado e registar comandos, resultados, validação manual e evidência de fecho em [WEB-WAVES.md](../WEB-WAVES.md) e neste documento. *(Progresso registado até à 0.2.6 publicada em 16-12-2026; validação física Android/dispositivo/Android Auto/Media Session/teclas e fecho da Wave 3 pendentes.)*

## 5. Progresso e evidência — 16-12-2026

**Slice 1 — política e cue partilhados (concluída):**
- Adicionados `shared/src/main/kotlin/app/spotygram/MixInteractionPolicy.kt`, `PlaybackCueState.kt` e `desktop/src/test/kotlin/app/spotygram/MixInteractionPolicyTest.kt`.
- 14 novos testes de política/cue.
- Suite desktop completa executada aquando da slice: 1584 testes, 0 falhas.

**Slice 2 — núcleo MIX-01/MIX-02/MIX-03 (concluída no núcleo/ligação):**
- Modificados `Player.kt`, `SpotygramApp.kt`, `PlaybackQueue.kt`, `app/src/main/java/app/spotygram/{CrossfadePlayer,AndroidPlayer,PlaybackService}.kt`.
- Adicionado `desktop/src/test/kotlin/app/spotygram/MixInteractionQueueTest.kt`.
- Mistura manual (MIX-01): teto 12 s, fallback 8 s, clamp ao restante/speed, preferência inalterada, espera de ganho limitada a 750 ms, segundo toque termina/salta sem fade (hard finish) com fallback.
- “Seguinte” (MIX-02): quick mix 2–4 s com curva EQUAL_POWER/MIX conforme superfície/fila; handler ligado através de serviço/sessão.
- Cue state (MIX-03): estado partilhado saneado, artwork, invalidação e tratamento de erros.
- Achados de revisão corrigidos: segundo toque em mistura manual pendente, bypass de fallback hard-skip Android, guarda de handoff parcial/extra-skip, protecção de interacção pendente/manutenção de mood, refresh do latch de erro de cue, sanitização segura de artwork URL (sem userinfo/query/fragment), predicado de elegibilidade partilhado no scheduler e teste de pausa realista.
- Suite desktop final: **120 suites, 1608 testes, 0 falhas** (38 novos testes face à baseline 1570 da release) via `JAVA_HOME=/opt/jdk ./gradlew :desktop:test --offline --console=plain`.

**Slice 3 — MIX-04 (concluída):**
- Implementado blend automático da música actual para novas filas Mix/Smart DJ/Mix playlist.
- A faixa outgoing fica ausente da nova fila; instalação atómica da nova fila/persistência com índice 0.
- Duração/curva de MIX-01: teto manual de 12 s, fallback 8 s e clamp; readiness/gain limitados; fallback para hard-switch; segurança de cancelamento/handoff.
- Desktop mantém hard-cut; caminho de continuação de mood coberto.

**Slice 4 — UI Android (implementada; build/lint e release APK verificados em CI/localmente, validação física pendente):**
- `CrossfadeUi.kt`: `NextCueCard` com estado do Deck B (pronto/ready/preparing), artwork remoto seguro e acessibilidade.
- `PlayerScreen.kt`: botão mix-now/finish e cue card no player completo e no queue sheet.
- `SpotygramUI.kt`: ligação de `cueState`/`canMixNow`/`mixNextNow`.
- Strings PT-PT/EN e descrições correspondentes; `Wave3UiStringsTest`.

**Evidência e revisão:**
- Suite desktop final na 0.2.6 publicada: **121 suites, 1641 testes, 0 falhas, 0 erros** (1622 na 0.2.2; 8 novos no hotfix 0.2.3; 1 novo no hotfix 0.2.4; 7 novos no hotfix 0.2.5; 3 novos no hotfix 0.2.6; 121 suites / 1638 na 0.2.5). Servidor: **7 suites, 52 testes, 0 falhas**.
- Suite focada Mix/Wave3: **52 testes** passaram **5 execuções consecutivas**.
- Correções de revisão aplicadas: fallback de outgoing em qualquer posição, limpeza de preparação do queue-blend, sinal de handoff parcial, restauração do predicado automático do scheduler, janela de blend random/repeat-all, âmbito do botão UI e realismo/flakiness/cobertura de strings nos testes.
- Hotfix 0.2.3: cue card deixa de ficar preso em PREPARING, “Seguinte” aplica a mistura rápida em vez de salto duro e o botão “Misturar Próxima Agora” fica visível nas filas aplicáveis; ganho/pré-carregamento e prontidão do motor seguinte reforçados.
- Hotfix 0.2.4 (publicada em 16-12-2026, versionCode 2004; tag `v0.2.4` anotada `a1d8fbcc` a apontar para `1d5d0a6`, release run `49839575756`): pré-carregamento do ganho da faixa seguinte durante um mix preparado e diagnósticos de cue; suite desktop **121 suites / 1631 testes, 0 falhas** e servidor **7 suites / 52 testes, 0 falhas**; compileDebugKotlin/assembleDebug/lintDebug Android locais e build/publish CI com APK release verificados no run `49839575756`.
- Hotfix 0.2.5 (publicada em 16-12-2026, versionCode 2005; tag `v0.2.5` anotada com objeto `65cb1c59a37b7c056a937c32c657950b1fd3db95` a apontar para `a5379ffa6e8af179ddb608be45ada20037cbb926`, release run `49893169941`, https://github.com/ginjeira/MLib/releases/tag/v0.2.5): gestão de cue/deck sempre acionável (cartão de cue clicável, fallback determinístico de Seguinte, espera de prontidão do utilizador até 8 s, retry de pré-cue e UI pendente); suite desktop **121 suites / 1638 testes, 0 falhas** e servidor **7 suites / 52 testes, 0 falhas**; compileDebugKotlin/assembleDebug/lintDebug Android locais e build/publish CI com APK release verificados no run `49893169941`.
- Hotfix 0.2.6 (publicada em 16-12-2026, versionCode 2006; tag `v0.2.6` anotada com objeto `e5e2a946cee47a0f313ddaca981476bacb840cd4` a apontar para `ba6024383f2e7d181fe2acb324e12e26997e965f`, release run `49901183711`, https://github.com/ginjeira/MLib/releases/tag/v0.2.6, published 2026-12-16T20:54:25Z): cue/Seguinte após salto duro (cartão de cue mostra a faixa seguinte, Seguinte repetido avança sem reiniciar a faixa atual, janela lógica do PlaybackQueue acompanha a nova faixa); suite desktop **121 suites / 1641 testes, 0 falhas** e servidor **7 suites / 52 testes, 0 falhas**; compileDebugKotlin/assembleDebug/lintDebug Android locais e build/publish CI com APK release verificados no run `49901183711`.
- **Estudo MCat-Player:** o MCat-Player não tem sincronização real de BPM/batida (apenas crossfade equal-power entre dois decks); o MLib mantém o Mix verdadeiro beat-matched nas filas Mix/Smart DJ. A 0.2.5 replicou a gestão de cue/deck sempre acionável do MCat (cartão de cue clicável, fallback determinístico de Next, espera de prontidão do utilizador de 8 s, retry de pré-cue e UI pendente).

**Limitações e trabalho pendente:**
- A compilação/build/lint Android local (compileDebugKotlin/assembleDebug/lintDebug) e o build/publish CI com APK release (run `49901183711`; 0.2.6 publicada em 16-12-2026; anteriormente run `49893169941` na 0.2.5, `49839575756` na 0.2.4 e `49821290198` na 0.2.3) foram verificados. A validação física em dispositivo Android, Android Auto, Media Session e teclas continua pendente.
- A Wave 3 permanece **em curso** e não está fechada; faltam a validação final do owner e o registo de fecho. O trabalho Web (W4/W5) fica para as waves seguintes.

## 6. Revisão independente (22-12-2026)

Revisão independente ao processo de mix e crossfade contra a baseline 0.2.6 (`main` `d720c2b`), documentada em [MIX-CROSSFADE-REVIEW.md](../MIX-CROSSFADE-REVIEW.md): identifica problemas sistémicos de desenho (fontes de verdade acopladas, posse de decks, duplo dono de ganho, assincronia) traduzidos em achados P0/P1, lacunas de testes de `app/`/dispositivo e um plano de remediação. A remediação dos P0/P1 foi implementada no commit `f83d1cd` em `main` (0.2.7 em preparação; app 40 testes e desktop 121 suites / 1670 testes, 0 falhas; infraestrutura de testes Android Robolectric/Media3 adicionada; sem tag/release). A Wave 3 permanece **em curso**; a validação em dispositivo físico/Android Auto/Media Session/teclas/foco e o registo de fecho continuam pendentes.

## 7. Estado desta entrada

**Wave 3 em curso; não fechada.** As slices 1 a 4 estão implementadas e incluídas na 0.2.2 publicada em 16-12-2026, com o hotfix incluído na 0.2.3 publicada em 16-12-2026, o hotfix incluído na 0.2.4 publicada em 16-12-2026 (versionCode 2004; tag `v0.2.4` anotada `a1d8fbcc` a apontar para `1d5d0a6`, release run `49839575756`), o hotfix incluído na 0.2.5 publicada em 16-12-2026 (versionCode 2005; tag `v0.2.5` anotada com objeto `65cb1c59a37b7c056a937c32c657950b1fd3db95` a apontar para `a5379ffa6e8af179ddb608be45ada20037cbb926`, release run `49893169941`) e o hotfix incluído na 0.2.6 publicada em 16-12-2026 (versionCode 2006; tag `v0.2.6` anotada com objeto `e5e2a946cee47a0f313ddaca981476bacb840cd4` a apontar para `ba6024383f2e7d181fe2acb324e12e26997e965f`, release run `49901183711`), e testes desktop verdes (**121 suites, 1641 testes, 0 falhas, 0 erros**; servidor **7 suites, 52 testes, 0 falhas**; suite focada Mix/Wave3 com 52 testes em 5 execuções consecutivas). A implementação desktop/shared está completa e a compilação/build/lint Android local (compileDebugKotlin/assembleDebug/lintDebug) e o build/publish CI com APK release foram verificados (run `49901183711`; anteriormente `49893169941` e `49839575756`), mas a validação física em dispositivo Android (UI, Android Auto, Media Session, teclas) e o registo final de fecho/validação do owner continuam pendentes; não se declara a Wave 3 fechada.
