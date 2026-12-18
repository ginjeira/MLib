# MLib Web — waves de execução

**Data de abertura:** 16-12-2026  
**Estado actual:** Wave 5 em curso\
**Baseline MLib:** branch `main`, commit `4a11b8636c7a8e7681030ca52471d27c98492756` (17-12-2026; versão `0.2.9` publicada em 17-12-2026)\
**Baseline MCat-Player:** branch `main`, commit `3dab57b397fa08abbd587c087cc53f61a1db41ef` (16-12-2026 00:16:48Z; repositório privado auditado com acesso autenticado)  
**Wave 1:** [web/wave-1-audit.md](web/wave-1-audit.md) — fechada em 16-12-2026  
**Wave 2:** [web/wave-2-spec.md](web/wave-2-spec.md) — fechada em 16-12-2026 por validação do owner  
**Wave 3:** [web/wave-3-impl.md](web/wave-3-impl.md) — fechada em 17-12-2026 por validação do owner\
**Wave 4:** [web/wave-4-plan.md](web/wave-4-plan.md) — fechada em 17-12-2026 (plano aprovado no mandato de avanço do owner)\
**Wave 5:** [web/wave-5-impl.md](web/wave-5-impl.md) — em curso (W5.0 Fundação Web concluída em 17-12-2026; W5.1a Auth/access foundation concluída em 17-12-2026; W5.1b onboarding implementada em 17-12-2026 com Server W3 – W5.1 em validação, validação real pendente; W5.2–W5.5 pendentes; W5.2 próxima, pendente do Server W4)\

## Objectivo do programa

Criar o **MLib Web** como alvo de primeira classe do MLib, com uma experiência de utilizador e gráficos inspirados no MCat-Player, mas assente no domínio Kotlin e na API do MLib. O programa deve:

1. avaliar o que no MCat-Player é inovador, diferenciador ou melhor do que o MLib;
2. decidir o que vale a pena melhorar ou implementar no MLib;
3. consolidar essas melhorias no núcleo MLib, sem duplicar regras em TypeScript;
4. planear e construir o MLib Web como aplicação React/Vite/PWA, excluindo explicitamente Android Auto e CarPlay nativos;
5. governar a evolução futura por paridade de domínio e contrato, não por duplicação manual de código.

O MCat-Player é um **doador/referência congelado após o port**. Não é um segundo produto Web vivo nem uma dependência de build ou de runtime do MLib. O MLib continua a ser o único produto e o único repositório activo.

## Decisões de referência aceites

Estão registadas em [DECISIONS.md](DECISIONS.md), em especial D-057 a D-065; D-013 e D-015 permanecem referenciadas/em aberto quanto aos detalhes que ainda não estão decididos.

| Tema | Decisão aceite |
| --- | --- |
| Produto e repositório | Um produto, um repositório. `web/` vive dentro do repositório MLib, **fora do Gradle** (`settings.gradle.kts` continua a incluir apenas `:desktop`, `:server` e `:app`). Tem toolchain Node próprio e não é um módulo Kotlin/Gradle. |
| MCat-Player | Doador/referência funcional e visual. Fica **congelado após o port**; não é dependência de runtime, build, API ou dados. Alterações futuras são feitas no MLib e propagadas por governação de paridade, não replicadas manualmente no MCat-Player. |
| Fronteira de build/runtime | `app/`, `desktop/` e `shared/` nunca dependem de `web/` ou de `server/`. O Android continua **local-first** e funcional sem servidor. O servidor é um serviço opcional para o Web e perfis centralizados, não um requisito do Android. |
| Fonte única de verdade | Domínio e regras vivem uma única vez em Kotlin (`shared/` e `server/`) e são expostos por API. É proibida a duplicação de lógica de domínio em TypeScript. Testes golden/contrato validam o domínio Kotlin e o contrato consumido pelo Web. |
| Fronteira de segurança | O browser nunca vê a sessão Telegram, `apiId`, `apiHash` ou token de stream. A sessão MLib usa cookie seguro gerido pelo servidor; o TDLib e as credenciais Telegram ficam exclusivamente no servidor; não se usa `?session=` nem sessões em `localStorage`. |
| Android Auto / CarPlay | O Web **exclui integração nativa Android Auto/CarPlay**, que exige apps Android/iOS nativos. O Android nativo continua obrigatório para Android Auto. No Web são permitidos Media Session básico (play/pause/next/prev/seek) e, opcionalmente, uma UI Web de Modo Carro não nativa. |
| Desktop | A descontinuação do Desktop é **eventual e condicionada** a paridade do Web, implantação, cópias de segurança, migração e validação do owner (ver D-060). Não é imediata; o Desktop mantém-se até à decisão da Wave 7. |
| Arquitectura MCat-Player | Rejeitar a arquitectura e os anti-padrões do MCat-Player: monólito Express/GramJS, sessão Telegram no browser, caches globais em `/tmp`, endpoints sem autenticação, estado de debug global, sessão demo, stub Android incompleto, fetch directo ao iTunes no browser e scaffolding AI Studio sem uso. |

## Arquitectura alvo

```text
web/ (React/Vite/TS/PWA, fundação W5.0 e W5.1a auth/access concluídas em 17-12-2026; W5.1b onboarding implementada em 17-12-2026 com Server W3; W5.1 em validação; W5.2–W5.5 pendentes)
  |  HTTPS + cookie de sessão; consome API; sem segredos Telegram
  v
server/ (Kotlin: API, sessões MLib, TDLib, cache/média, jobs)
  |
  v
shared/ (Kotlin: domínio, regras, modelos, playback/áudio, biblioteca, sync)

app/ (Android local-first + Android Auto nativo) --> shared/
desktop/ (mantido até decisão W7)               --> shared/

app/ e desktop/ não dependem de server/ nem de web/.
MCat-Player (congelado, só referência) não entra em nenhum build/runtime.
```

| Componente | Caminho / estado | Responsabilidade | Dependências permitidas |
| --- | --- | --- | --- |
| Shared | `shared/` — existente | Domínio Kotlin, modelos, regras de biblioteca/aquisição, playback e áudio, SmartMix, sync e textos partilhados. Fonte única das regras. | Nenhuma dependência de `web/`, `server/` ou UI Web. |
| App Android | `app/` — existente | Aplicação Android local-first, TDLib directo, Media3, Android Auto nativo, UI Compose. | `shared/`; nunca `server/` ou `web/` em runtime. |
| Desktop | `desktop/` — existente até W7 | Alvo herdado mantido compilável; não tem motor de true crossfade/Mix (D-045). Descontinuação condicionada. | `shared/`; nunca `server/` ou `web/` em runtime. |
| Server | `server/` — existente (superfície mínima actual) | API Kotlin, autenticação MLib, sessões, TDLib por perfil, cache de média, streaming autorizado, jobs e API para o Web. Evolui conforme [SERVER-WAVES.md](SERVER-WAVES.md). | `shared/`; não depende de `app/`, `desktop/` nem `web/`. |
| Web | `web/` — **fundação W5.0 e W5.1a auth/access concluídas; W5.1b onboarding implementada em 17-12-2026 (W5.1 em validação); W5.2–W5.5 pendentes** | Cliente React/Vite/TypeScript/PWA; UI/UX, PWA, Web Audio, Media Session, offline IndexedDB, Modo Carro Web opcional. | API de `server/`; sem duplicar domínio Kotlin; nunca acesso directo a Telegram/TDLib. |
| MCat-Player congelado | repositório privado auditado com acesso autenticado; baseline `3dab57b397fa08abbd587c087cc53f61a1db41ef` | Doador/referência visual e funcional durante o port; congelado depois. | Nenhuma dependência de build/runtime. |

Notas de fronteira:

- O `server/` actual já expõe uma superfície mínima (`/healthz`, `/api/version`, `/api/tracks`, `/api/stream`), sem UI, contas ou onboarding; o âmbito detalhado está em [SERVER-WAVES.md](SERVER-WAVES.md).
- O `web/` não faz parte do Gradle e não pode introduzir dependências circulares com `app/`, `desktop/` ou `shared/`.
- O Android permanece funcional e local-first quando o servidor está desligado ou inacessível.
- Nenhuma credencial Telegram, sessão ou token de stream entra no browser, em URLs, em `localStorage`, em IndexedDB ou em logs.

## Waves

| Wave | Objectivo | Estado | Evidência / documento |
| --- | --- | --- | --- |
| 1 — Inventário e avaliação MCat-Player vs MLib | Inventariar e avaliar implementações inovadoras/diferenciadoras/melhores do MCat-Player face ao MLib; classificar e levantar perguntas para a Wave 2. | **fechada** (16-12-2026; validação do owner registada) | [web/wave-1-audit.md](web/wave-1-audit.md) |
| 2 — Decidir/especificar melhorias | Decidir o que adoptar/adaptar e especificar contratos, semântica de mistura manual, cue state, limites, exclusões e âmbito Web. | **fechada** (16-12-2026; validação do owner registada) | [web/wave-2-spec.md](web/wave-2-spec.md) |
| 3 — Consolidar no núcleo MLib | Implementar no Kotlin `shared/`/`server/` as melhorias decididas, com testes golden/contrato e sem duplicação TS. | **fechada** (17-12-2026; validação do owner com ressalva Robolectric/Media3 aceite; incluída na 0.2.2, hotfix na 0.2.3, hotfix na 0.2.4, hotfix na 0.2.5, hotfix na 0.2.6, remediação mix/crossfade `f83d1cd` na 0.2.7, fix de handoff/Next e botões explícitos unificados `5e90508` na 0.2.8 e fix do Seguinte/Media Session Next `d3fff2f` na 0.2.9 publicadas em 17-12-2026; app 46 testes, 121 suites / 1674 testes desktop e servidor 7 suites / 52 testes, 0 falhas; compilação/build/lint Android e release APK verificados localmente e em CI (run 50084873029 na 0.2.9; anteriormente 50076578445 na 0.2.8, 50063279220 na 0.2.7, 49901183711, 49893169941 e 49839575756); validação física em dispositivo/Android Auto/Media Session/teclas não realizada, com ressalva Robolectric/Media3 aceite pelo owner em 17-12-2026) | [web/wave-3-impl.md](web/wave-3-impl.md) |
| 4 — Planear MLib Web | Especificar arquitectura, ecrãs, API, autenticação/perfis, PWA, offline, Media Session, segurança e critérios de aceitação do Web. | **fechada** (17-12-2026; plano aprovado no mandato de avanço do owner) | [web/wave-4-plan.md](web/wave-4-plan.md) |
| 5 — Construir/consolidar MLib Web | Criar `web/` e integrar com a API; UI/UX inspirada no MCat-Player; PWA/offline/Web Audio/Media Session; validação manual. | **em curso** (W5.0 Fundação Web concluída em 17-12-2026; W5.1a Auth/access foundation concluída em 17-12-2026; W5.1b onboarding implementada em 17-12-2026 com Server W3 — W5.1 em validação; W5.2–W5.5 pendentes) | [web/wave-5-impl.md](web/wave-5-impl.md) |
| 6 — Governação de paridade/evolução contínua | Fixar checklist de paridade, contratos, testes e processo para alterações futuras em Android/Web/Server/Shared; MCat-Player congelado. | não iniciada | — |
| 7 — Avaliação/eventual descontinuação do Desktop | Avaliar critérios de paridade Web, implantação, cópias de segurança, migração e retirada do Desktop. | não iniciada | — |

## Histórico de acompanhamento

| Data | Registo |
| --- | --- |
| 16-12-2026 | Wave 1 iniciada e primeira passagem da auditoria MCat-Player vs MLib concluída. |
| 16-12-2026 | Wave 1 fechada por validação do owner («Concordo com a matriz e classificações; fecha a Wave 1 e inicia a Wave 2»); sem alterações de código e baselines inalterados. |
| 16-12-2026 | Wave 2 iniciada; proposta inicial de especificação/decisions criada em [web/wave-2-spec.md](web/wave-2-spec.md), pendente de validação do owner. |
| 16-12-2026 | Wave 2 fechada por validação do owner (5 decisões: teto 12 s na mistura manual, “Seguinte” rápido em todas as superfícies, cue state partilhado, IndexedDB no âmbito Web, reimplementação limpa com identidade MLib); D-061 a D-065 registadas; sem alterações de código e baselines inalterados. |
| 16-12-2026 | Wave 3 iniciada — implementação do núcleo Kotlin (`shared/`) e integração Android em [web/wave-3-impl.md](web/wave-3-impl.md). |
| 16-12-2026 | Wave 3 em curso — slices 1 a 4 implementadas em working tree: política/cue partilhados e núcleo MIX-01/MIX-02/MIX-03 (slice 2; correcções de revisão incluindo segundo toque em mistura manual pendente, bypass de fallback hard-skip Android, guarda de handoff parcial/extra-skip, protecção de interacção pendente/manutenção de mood, refresh do latch de erro de cue, sanitização segura de artwork URL sem userinfo/query/fragment, predicado de elegibilidade partilhado no scheduler e teste de pausa realista). **Slice 3 (MIX-04):** blend automático da música actual para novas filas Mix/Smart DJ/Mix playlist (outgoing ausente da nova fila; instalação atómica da nova fila/persistência com índice 0; duração/curva MIX-01 com teto manual 12 s/fallback 8 s/clamp; readiness/gain limitados; fallback hard-switch; segurança de cancelamento/handoff; Desktop mantém hard-cut; caminho de continuação de mood). **Slice 4 (UI Android):** `CrossfadeUi.kt` com `NextCueCard` (estado Deck B pronto/preparando, artwork remoto seguro, acessibilidade); `PlayerScreen.kt` com botão mix-now/finish e cue card no player completo/queue sheet; `SpotygramUI.kt` com ligação `cueState`/`canMixNow`/`mixNextNow`; strings PT-PT/EN e descrições correspondentes; `Wave3UiStringsTest`. **Evidência:** suite desktop **121 suites, 1622 testes, 0 falhas, 0 erros**; suite focada Mix/Wave3 com 52 testes passou 5 execuções consecutivas. Correções de revisão aplicadas (fallback de outgoing em qualquer posição, limpeza de preparação do queue-blend, sinal de handoff parcial, restauração do predicado automático do scheduler, janela de blend random/repeat-all, âmbito do botão UI, realismo/flakiness/cobertura de strings nos testes). **Pendente antes do fecho da Wave 3:** validação física em dispositivo Android, Android Auto, Media Session e teclas pendente; validação final do owner e registo de fecho. A compilação/build/lint Android e a release APK foram verificadas em CI (run `49801790085`; baseline `49796117487`) e localmente, mas a validação física e o fecho permanecem pendentes. Wave 3 permanece **em curso** (implementação completa em desktop/shared; validação física Android pendente) e não está fechada. |
| 16-12-2026 | Wave 3 em curso — 0.2.3 publicada em 16-12-2026 (versionCode 2003; tag `v0.2.3` em/a partir de `57e2be7`, release run `49821290198`, https://github.com/ginjeira/MLib/releases/tag/v0.2.3), incluindo o hotfix de dispositivo para cue preso em PREPARING, Seguinte com salto duro e botão Mix oculto. **Evidência atual:** 121 suites, **1630 testes desktop, 0 falhas, 0 erros** (8 novos face à 0.2.2); compileDebugKotlin/assembleDebug/lintDebug Android locais passaram e o build/publish CI (APK release) foi verificado no run `49821290198`. A validação física em dispositivo Android, Android Auto, Media Session e teclas, a validação final do owner e o registo de fecho continuam pendentes; a Wave 3 permanece **em curso** e não está fechada. |
| 16-12-2026 | Wave 3 em curso — 0.2.4 publicada em 16-12-2026 (versionCode 2004; tag `v0.2.4` anotada `a1d8fbcc` a apontar para o commit de release `1d5d0a6`, release run `49839575756`, https://github.com/ginjeira/MLib/releases/tag/v0.2.4), incluindo o hotfix de dispositivo para pré-carregamento do ganho da faixa seguinte durante mix preparado e diagnósticos de cue. **Evidência atual:** 121 suites, **1631 testes desktop, 0 falhas, 0 erros** (1 novo face à 0.2.3); servidor 7 suites / 52 testes, 0 falhas; compileDebugKotlin/assembleDebug/lintDebug Android locais passaram e o build/publish CI (APK release) foi verificado no run `49839575756`. A validação física em dispositivo Android, Android Auto, Media Session e teclas, a validação final do owner e o registo de fecho continuam pendentes; a Wave 3 permanece **em curso** e não está fechada. |
| 16-12-2026 | Wave 3 em curso — 0.2.5 publicada em 16-12-2026 (versionCode 2005; tag `v0.2.5` anotada com objeto `65cb1c59a37b7c056a937c32c657950b1fd3db95` a apontar para o commit de release `a5379ffa6e8af179ddb608be45ada20037cbb926`, release run `49893169941`, https://github.com/ginjeira/MLib/releases/tag/v0.2.5), incluindo o hotfix de gestão de cue/deck sempre acionável (cartão de cue clicável, fallback determinístico de Seguinte, espera de prontidão do utilizador de 8 s, retry de pré-cue e UI pendente). **Evidência atual:** 121 suites, **1638 testes desktop, 0 falhas, 0 erros** (7 novos face à 0.2.4); servidor **7 suites / 52 testes, 0 falhas**; compileDebugKotlin/assembleDebug/lintDebug Android locais passaram e o build/publish CI (APK release) foi verificado no run `49893169941`. **Estudo MCat-Player:** o MCat-Player não tem sincronização real de BPM/batida (apenas crossfade equal-power entre dois decks); o MLib mantém o Mix verdadeiro beat-matched nas filas Mix/Smart DJ e a 0.2.5 replicou a gestão de cue/deck sempre acionável do MCat. A validação física em dispositivo Android, Android Auto, Media Session e teclas, a validação final do owner e o registo de fecho continuam pendentes; a Wave 3 permanece **em curso** e não está fechada. |
| 16-12-2026 | Wave 3 em curso — 0.2.6 publicada em 16-12-2026 (versionCode 2006; tag `v0.2.6` anotada com objeto `e5e2a946cee47a0f313ddaca981476bacb840cd4` a apontar para o commit de release `ba6024383f2e7d181fe2acb324e12e26997e965f`, release run `49901183711`, https://github.com/ginjeira/MLib/releases/tag/v0.2.6, published 2026-12-16T20:54:25Z), incluindo o hotfix de cue/Seguinte após salto duro (cartão de cue mostra a faixa seguinte, Seguinte repetido avança sem reiniciar a faixa atual, janela lógica do PlaybackQueue acompanha a nova faixa). **Evidência atual:** 121 suites, **1641 testes desktop, 0 falhas, 0 erros** (3 novos face à 0.2.5); servidor **7 suites / 52 testes, 0 falhas**; compileDebugKotlin/assembleDebug/lintDebug Android locais passaram e o build/publish CI (APK release) foi verificado no run `49901183711`. A validação física em dispositivo Android, Android Auto, Media Session e teclas, a validação final do owner e o registo de fecho continuam pendentes; a Wave 3 permanece **em curso** e não está fechada. |
| 17-12-2026 | Wave 3 em curso — 0.2.7 publicada em 17-12-2026 (versionCode 2007; tag `v0.2.7` anotada com objeto `0c819d24f3211296915172c578cf31265c18a3c1` a apontar para o commit de release `6b207bba20c76ba6916caa54a2c42828c1e36697`, release run `50063279220`, https://github.com/ginjeira/MLib/releases/tag/v0.2.7, published 2026-12-17T13:31:42Z; remediação `f83d1cd`), incluindo a remediação dos achados P0/P1 da revisão independente de mix/crossfade e testes Android Robolectric/Media3. **Evidência atual:** **app 40 testes**, **121 suites / 1670 testes desktop** e servidor **7 suites / 52 testes**, 0 falhas; compile/assemble/lint Android locais passaram e o build/publish CI (APK release) foi verificado no run `50063279220`; assets arm64 29,849,935 B, x86_64 32,082,249 B, attestation 10,992 B, spdx 6,045 B, SHA256SUMS 175 B, TOOLCHAIN 567 B. A validação física em dispositivo Android, Android Auto, Media Session e teclas/foco, a validação final do owner e o registo de fecho continuam pendentes; a Wave 3 permanece **em curso** e não está fechada. |
| 17-12-2026 | Wave 3 em curso — 0.2.8 publicada em 17-12-2026 (versionCode 2008; commit de código `5e90508`; tag `v0.2.8` anotada com objeto `3ffbbff9601721f8a1fbbb58cc4edb5b07318467` a apontar para o commit de release `3afee52dd8ee53284ebee219b98d022b33aecef3`, release run `50076578445`, https://github.com/ginjeira/MLib/releases/tag/v0.2.8, published 2026-12-17T14:37:59Z), incluindo o fix da causa raiz da falha alternada de handoff/Next (IDLE canónico, verificações semânticas de transição, limpeza/retoma de ganho/cue/pré-carregamento) e a unificação dos botões explícitos de mistura (cartão Próxima e Seguinte do transporte/Media Session/Android Auto no mesmo caminho mix-first). **Evidência atual:** **app 42 testes**, **121 suites / 1673 testes desktop** e servidor **7 suites / 52 testes**, 0 falhas; compile/assemble/lint Android locais passaram e o build/publish CI (APK release) foi verificado no run `50076578445`; assets arm64 29,849,935 B, x86_64 32,082,249 B, attestation 11,180 B, spdx 6,045 B, SHA256SUMS 175 B, TOOLCHAIN 567 B. A validação física em dispositivo Android, Android Auto, Media Session e teclas/foco, a validação final do owner e o registo de fecho continuam pendentes; a Wave 3 permanece **em curso** e não está fechada. |
| 17-12-2026 | Wave 3 em curso — 0.2.9 publicada em 17-12-2026 (versionCode 2009; commit de código `d3fff2f0b5a93f4b0f177fe0086548bd287e4f23`; tag `v0.2.9` a apontar para o commit de release `7b1b1fa750b13aeb427efd7893a2ba3b53dfbd24`, release run `50084873029`, https://github.com/ginjeira/MLib/releases/tag/v0.2.9, published 2026-12-17T15:19:12Z), incluindo o fix do Seguinte/Media Session Next (o SEEK sintético do `SimpleBasePlayer` cancelava a mistura; `CrossfadePlayer.requestNext()` executa o caminho mix-first/fallback via `handleSeek`, com `RadioSessionPlayer`/`AndroidPlayer` e Seguinte do `PlayerScreen`/Next do `MiniPlayer` no mesmo caminho). **Evidência atual:** **app 46 testes**, **121 suites / 1674 testes desktop** e servidor **7 suites / 52 testes**, 0 falhas; compile/lint Android locais passaram e o build/publish CI (APK release) foi verificado no run `50084873029`; assets arm64 29,849,935 B, x86_64 32,082,249 B, attestation 11,145 B, spdx 6,045 B, SHA256SUMS 175 B, TOOLCHAIN 567 B. A validação física em dispositivo Android, Android Auto, Media Session e teclas/foco, a validação final do owner e o registo de fecho continuam pendentes; a Wave 3 permanece **em curso** e não está fechada. |
| 17-12-2026 | Wave 3 **fechada** por validação do owner em 17-12-2026: o owner confirmou que todos os problemas de mix/crossfade/UI ficaram resolvidos na 0.2.9 («Finalmente acho que ficou tudo correcto») e aceitou a ressalva Robolectric/Media3 em vez de validação física; evidência app 46 testes, desktop 121 suites / 1674 testes, servidor 7 suites / 52 testes, compilação/lint Android e CI release run `50084873029`; registo em [web/wave-3-impl.md](web/wave-3-impl.md). |
| 17-12-2026 | Wave 4 **iniciada e fechada** com o plano [web/wave-4-plan.md](web/wave-4-plan.md), aprovado no mandato de avanço do owner; baseline 0.2.9 / `main` `4a11b86`. |
| 17-12-2026 | Wave 5 **iniciada** — scaffold `web/` (React/Vite/TypeScript/PWA) em curso em [web/wave-5-impl.md](web/wave-5-impl.md); baseline 0.2.9 / `main` `4a11b86`. |
| 17-12-2026 | Wave 5 em curso — **W5.0 Fundação Web concluída (17-12-2026)**: `web/` React 19 / Vite 8 / TypeScript strict / `react-router-dom` / `lucide-react` / `vite-plugin-pwa`; lockfile npm com Node 24 e `npm ci` de **416 packages**; `npm run typecheck` passou; `npm test -- --run` passou **6 ficheiros / 30 testes**; `npm run build` passou (manifest, service worker, Workbox e ícones MLib); proxy dev `/healthz` e `/api/version` verificado contra backend local; SW shell-only com denylist `/api` e `/healthz` e sem precache/cache de API; job CI `web` com Node 24 e actions fixadas por SHA; `.gitignore`, `docs/build.md`, `web/README.md` e `web/NOTICE`; ícones/marca MLib originais sem referências MCat/AI Studio; sem alterações Gradle. Próxima slice **W5.1 auth/onboarding** (depende do servidor W2/W3); W5.1–W5.5 pendentes, Wave 5 em curso com fecho pendente. |
| 17-12-2026 | Wave 5 em curso — **W5.1a Auth/access foundation concluída (17-12-2026)** em conjunto com a W2 do servidor (`em validação`, dependência da W5.1a): UI de login/TOTP, bootstrap admin com TOTP de uso único, convite, sessão/CSRF em memória sem segredos em storage, guards, onboarding status `pending_telegram`, admin (contas/convite listener/desativar/ativar/revogar sessões), conta/logout, PT-PT/EN e acessibilidade; `web/` 8 ficheiros / **56 testes**, `npm run typecheck` e `npm run build` verdes. Servidor W2: `ServerAuth`/`ServerAuthCrypto`/`HttpApi` `/api/auth/*`, `/api/admin/*`, `/api/onboarding/status`, Argon2id/TOTP/cookies/CSRF/rate limits/64 KB; `:server:test` **66 testes, 0 falhas** incluindo contrato HTTP live em processo (dois clientes/cookie/CSRF); desktop **1674 testes** inalterados. **W5.1b onboarding pendente (Server W3)**: Telegram/bot/destino/origens, restauro CloudSync, indexação em background, `403 setup_required` em biblioteca/stream, modelo de posse por perfil; validação do owner em ambiente real pendente. Wave 5 e W5.1 continuam em curso/não fechadas; evidência em [web/wave-5-impl.md](web/wave-5-impl.md) e [server/wave-2-closure.md](server/wave-2-closure.md). |
| 17-12-2026 | Wave 5 em curso — **Server W3 + W5.1b onboarding implementados (17-12-2026)**: servidor com diretórios por perfil `<data>/profiles/<id>/` + auth global `<data>/server.db`, migração legacy, `ProfileRuntimeManager` (runtime único serializado), `RealOnboardingRuntime` + fake provider, endpoints `/api/onboarding/*` (sessão+CSRF+`no-store`), gate `403 setup_required` em tracks/stream, routing/cache por perfil, Bearer W1 -> perfil 1 e `CloudSync.restoreOnly` read-only; Web com wizard state-driven (Telegram telefone/código/reenvio/2FA/QR/polling/cancelar, bot check/start, destino/chats `canPost`, CloudSync restaurar/saltar sem guardar código, origens multi-seleção, progresso de indexação, resumo `ready` com `AuthProvider.refresh()`), mapeamento de erros, PT-PT/EN, acessibilidade e `qrcode` 1.5.4 MIT. **Evidência:** Web **9 ficheiros / 82 testes** e typecheck/build verdes; servidor **12 suites / 87 testes, 0 falhas** incl. contrato HTTP live com cookie/CSRF/isolamento; desktop **121 suites / 1674 testes, 0 falhas** (`MixInteractionQueueTest` determinístico); compile/lint Android locais. **Estado:** W3 e W5.1 `em validação`; validação real TDLib/Telegram/browser/dispositivo/owner pendente. **Próxima slice: W5.2 Biblioteca**, pendente do Server W4; decisão de posse em D-067; evidência em [web/wave-5-impl.md](web/wave-5-impl.md) e [server/wave-3-closure.md](server/wave-3-closure.md). |

| 18-12-2026 | Wave 5 em curso — **validação real do onboarding (18-12-2026)**: owner reportou chats privados/membros e bloqueio do canal `MLib Archive`; fix no servidor (filtragem estrita owner/admin para destino/origens, `getChatMember`/creator/admin/`can_post_messages` corretos, fail-closed, `MLib Archive` permitido, revalidação em write/complete) e Web (`canPost !== true` desativa); **servidor 92 testes / Web 83 testes**, 0 falhas; CT test reimplantado preservando `/root/mlib-e2e`; owner concluiu onboarding com perfil 1 owner `GinjMusic` pronto e destino `MLib Archive`. Bug latente partilhado Android/desktop (`Telegram.rememberChat` `canPost` + `Telegram.isOwnerOrAdmin` `savedChatId`) não corrigido nesta alteração. W3/W5.1 continuam em validação; fecho não declarado. |

## Regras de gestão das waves

1. **Uma wave de cada vez.** A wave N+1 só começa depois de a wave N estar declarada `fechada`.
2. **Estados permitidos:** `não iniciada`, `em curso`, `em validação`, `fechada`. Não há percentagens nem estados ambíguos.
3. **Fecho = evidência.** Cada wave termina com: baseline SHAs registados, comandos/testes indicados e resultados, checklist manual quando aplicável, documento de evidência e validação do owner. Waves de código exigem testes re-executados; waves de auditoria documentam apenas o que foi inspeccionado.
4. **Âmbito congelado.** Pedidos novos que apareçam durante uma wave vão para o backlog da wave seguinte; não entram a meio.
5. **Sem fecho parcial.** Se a aceitação não for cumprida, a wave continua aberta e não se avança.
6. **Auditoria não mistura código.** Waves de avaliação/auditoria (como a Wave 1) não alteram código-fonte nem re-executam testes como prova de mudança; produzem documentos, classificações e perguntas para decisão.
7. **Baseline SHAs registados.** Cada wave regista o commit MLib e, quando aplicável, o commit MCat-Player usado na análise.
8. **Validação do owner.** Cada fecho é validado pelo owner no ambiente aplicável (Android/dispositivo, browser/PWA, servidor real quando existir).

## Checklist de paridade e colaboração para alterações futuras

A regra “alterações futuras devem ser reproduzidas nos dois projectos” significa **governação de paridade**, não cópia manual de código entre dois produtos vivos.

- [ ] A regra/domínio é alterada **uma única vez** em Kotlin (`shared/` e/ou `server/`), com contrato de API quando o Web precisar dela.
- [ ] A alteração tem testes Kotlin (unitários/golden) e, quando muda o contrato, testes de contrato/API consumidos pelo Web.
- [ ] O Web consome a API/contrato; não reimplementa regras de domínio, heurísticas, normalização, deduplicação, SmartMix, mood continuation ou aquisição em TypeScript.
- [ ] Alterações de UI/áudio específicas de plataforma são feitas na plataforma respectiva: Compose/Media3/Media Session nativo no Android; React/Web Audio/Media Session/PWA no Web; motor/DPC no servidor quando aplicável.
- [ ] O impacto é documentado para Android, Web, Server e Shared (matriz curta no PR/decisão): o que muda, o que não muda e que testes cobrem cada superfície.
- [ ] Não há duplicação manual de lógica entre Android, Web e servidor; se uma regra precisa de variantes visuais, a regra fica no núcleo e a variação fica na apresentação.
- [ ] O MCat-Player **não** é actualizado como segundo produto vivo; está congelado após o port. Ideias novas do doador são avaliadas no MLib e registadas em decisão/backlog.
- [ ] A alteração respeita a fronteira de segurança: browser sem sessão Telegram/`apiId`/`apiHash`/token de stream; TDLib só no servidor; cookie/sessão MLib no servidor; sem `?session=`.
- [ ] O Android continua local-first e funcional sem o servidor; nenhuma alteração torna o servidor uma dependência crítica do Android.
- [ ] Se a alteração afectar a paridade Web/Desktop ou a futura retirada do Desktop, o impacto é registado na Wave 6/7 e nos critérios de D-060.
- [ ] A documentação relevante (`DECISIONS.md`, `ARCHITECTURE.md`, `SERVER-WAVES.md`, `WEB-WAVES.md`, matriz de portagem) é actualizada e o baseline SHA é registado.

## Fora de âmbito

- Integração nativa Android Auto e CarPlay no projecto Web (exigem apps nativos Android/iOS). O Android nativo continua a ser o caminho para Android Auto; o Web pode ter Media Session básico e UI Web de Modo Carro não nativa.
- Aplicação nativa iOS.
- Alterações ao sistema MCat de produção (D-010).
- Dependência de runtime, build, API, base de dados ou sessão do MCat-Player.
- Portar `server.ts` do MCat-Player (Express/GramJS, sessões no browser, caches globais, endpoints de debug/demo).
- Quebrar o modo local-first ou a independência funcional do Android face ao servidor.
- Duplicar domínio/regras Kotlin em TypeScript no Web.
- Descontinuação imediata do Desktop (só após critérios da Wave 7/D-060).

## Documentos relacionados

- [ARCHITECTURE.md](ARCHITECTURE.md) — arquitectura herdada e fronteiras técnicas; este documento e D-057 a D-060 prevalecem para o programa Web.
- [DECISIONS.md](DECISIONS.md) — registo de decisões; D-057 a D-060 são as decisões aceites deste programa.
- [SERVER-WAVES.md](SERVER-WAVES.md) — waves do servidor MLib, dependências de autenticação, onboarding, biblioteca, player e jobs.
- [MCAT-PLAYER-PORT-STATUS.md](MCAT-PLAYER-PORT-STATUS.md) — estado anterior da portabilidade funcional do MCat-Player para o MLib.
- [SOURCE-FEATURE-MATRIX.md](SOURCE-FEATURE-MATRIX.md) — papel dos projectos de origem e regras de portabilidade.
- [web/wave-1-audit.md](web/wave-1-audit.md) — avaliação da Wave 1 (fechada em 16-12-2026).
- [web/wave-2-spec.md](web/wave-2-spec.md) — especificação/decisões da Wave 2 (MIX-01..04 e âmbito Web), fechada em 16-12-2026.
- [web/wave-3-impl.md](web/wave-3-impl.md) — registo de arranque/implementação da Wave 3 (núcleo Kotlin + Android), fechada em 17-12-2026 por validação do owner.
- [web/wave-4-plan.md](web/wave-4-plan.md) — plano da Wave 4 (MLib Web: arquitectura, API/contrato, playback/mix, auth/perfis, PWA/offline, fases MVP e slices W5), fechado em 17-12-2026.
- [web/wave-5-impl.md](web/wave-5-impl.md) — registo de kickoff da Wave 5 (scaffold `web/` React/Vite/TypeScript/PWA em curso).
