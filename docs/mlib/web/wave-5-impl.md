# Wave 5 — Implementação do MLib Web

**Estado:** em curso — **W5.0 Fundação Web concluída (17-12-2026)**; **W5.1a Auth/access foundation concluída (17-12-2026)**; **W5.1b onboarding implementada (17-12-2026)**; **W5.1 em validação (W5.1a/W5.1b implementadas; validação real servidor+Telegram/browser/owner pendente)**; W5.2–W5.5 pendentes; fecho da Wave 5 pendente\
**Data:** 17-12-2026\
**Wave mãe:** [WEB-WAVES.md](../WEB-WAVES.md)\
**Wave anterior:** [wave-4-plan.md](wave-4-plan.md) — fechada em 17-12-2026 (plano aprovado no mandato de avanço do owner)\
**Baseline MLib:** branch `main`, commit `4a11b8636c7a8e7681030ca52471d27c98492756` (17-12-2026; versão `0.2.9` publicada em 17-12-2026)\
**Baseline MCat-Player:** branch `main`, commit `3dab57b397fa08abbd587c087cc53f61a1db41ef` (congelado como referência funcional/visual)\
**Plano de entrada:** [wave-4-plan.md](wave-4-plan.md)\
**Alterações de código:** W5.0, W5.1a e W5.1b implementadas em `web/` (scaffold/auth UI/wizard de onboarding fora do Gradle), W2/W3 do servidor em `server/` como dependência do Web (auth + onboarding) e `CloudSync.restoreOnly` em `shared/`; sem alterações ao comportamento Android/Desktop nem das fontes Web fora de `web/`.

## 1. Objectivo

Iniciar a construção do MLib Web conforme o plano aprovado na Wave 4, começando pela **W5.0 — Fundação Web** em `web/`, sem tocar nas fronteiras do Gradle nem duplicar domínio Kotlin em TypeScript.

O owner confirmou o fecho da Wave 3 na 0.2.9 e mandou avançar com o plano e iniciar a implementação do MLib Web; esta wave arranca em 17-12-2026 sobre o baseline 0.2.9 / `main` `4a11b86`. A W5.0 foi concluída em 17-12-2026 com evidência de instalação, typecheck, testes, build/PWA e smoke do proxy contra backend local. A **W5.1a Auth/access foundation** foi concluída em 17-12-2026 em conjunto com a W2 do servidor (em validação, dependência da W5.1a). A **W5.1b onboarding** foi implementada em 17-12-2026 em conjunto com o **Server W3** (também em validação): wizard Telegram/bot/destino/origens, restauro CloudSync opcional, indexação inicial, `403 setup_required` em biblioteca/stream e modelo de posse por perfil (D-067). A W5.1 fica em validação com W5.1a/W5.1b implementadas, sujeita a validação real do servidor+Telegram/browser/owner; W5.2–W5.5 continuam pendentes e o fecho da Wave 5 não é declarado.

## 2. Âmbito da W5.0 — Fundação Web (concluída em 17-12-2026)

- `web/` com **React 19 + Vite 8 + TypeScript strict + `react-router-dom` + `lucide-react` + `vite-plugin-pwa`**, fora do Gradle.
- **npm** com `web/package-lock.json` commitado; **Node 24** fixado (`.nvmrc`/`engines`).
- Shell responsivo com **identidade MLib** própria (tema claro/escuro, layout adaptável, ícones/assets MLib).
- **i18n PT-PT/EN** e **tema**.
- **Cliente API** same-origin (dev proxy `/api` e `/healthz` para `http://127.0.0.1:8080`, sem CORS) com smoke de `GET /api/version` e `GET /healthz`.
- **Rotas placeholder** para os ecrãs previstos (Início, Biblioteca, Procurar, Playlist, Álbum, Artista, Player, Fila, SmartMix, Rádio, Podcasts, Definições, Login/Convite/Onboarding, Admin).
- **Componentes base acessíveis** (navegação, botões, estados de carregamento/erro/vazio, foco/teclado, contraste, ARIA).
- **Vitest + Testing Library** com testes de unidade/componente do shell, i18n/tema, cliente API e smoke.
- **Job CI web** (install com `npm ci`, build, lint/typecheck e testes).
- **Notice clean-room/third-party**: sem código/assets MCat-Player nem assets AI Studio; assets MLib próprios e avisos de licenças de terceiros.

### Evidência W5.0 — Fundação Web concluída (17-12-2026)

- **Stack/scaffold:** `web/` com React 19, Vite 8, TypeScript strict (`tsc --noEmit`), `react-router-dom`, `lucide-react` e `vite-plugin-pwa`, fora do Gradle.
- **Toolchain/lockfile:** Node 24 (`.nvmrc` e `engines`) e npm com `web/package-lock.json` (lockfile v3); `npm ci` instalou **416 packages** a partir do lockfile.
- **Typecheck:** `npm run typecheck` passou.
- **Testes:** `npm test -- --run` passou **6 ficheiros / 30 testes**.
- **Build/PWA:** `npm run build` passou, gerando `dist/manifest.webmanifest`, `dist/sw.js`, `dist/workbox-*.js` e os ícones MLib em `dist/icons/`.
- **Proxy/smoke API:** proxy de desenvolvimento `/healthz` e `/api/version` verificado contra o backend local em `http://127.0.0.1:8080`, same-origin e sem CORS.
- **Service Worker shell-only:** SW shell-only (`autoUpdate`) com denylist de navegação para `/api` e `/healthz` e sem precache/cache de API (`runtimeCaching` vazio).
- **CI:** job `web` em `.github/workflows/mlib-baseline.yml` com Node 24 e actions fixadas por SHA (`actions/checkout`, `actions/setup-node`), a executar `npm ci`, `npm run typecheck`, `npm test -- --run` e `npm run build`; filtros de paths incluem `web/**`.
- **Documentação/ignorados:** `.gitignore` cobre `web/node_modules/`, `web/dist/`, `web/coverage/`, `web/.vite/`, `web/*.tsbuildinfo` e `web/.env*.local`; atualizados `docs/build.md`, `web/README.md` e `web/NOTICE`.
- **Identidade/clean-room:** ícones PWA e marca MLib próprios/originais (`web/public/icons/`), incluindo mark SVG e ícones 192/512 any/maskable e apple-touch-icon; sem referências ou assets MCat/AI Studio em `web/`; `web/NOTICE` regista o trabalho clean-room e licenças de terceiros.
- **Fronteira:** sem alterações Gradle (settings, build, lockfiles e módulos Kotlin/Android intactos) e sem alterações ao comportamento de fontes Web fora de `web/`.

A W5.1 foi dividida em **W5.1a** (concluída, secção 3) e **W5.1b** (implementada em 17-12-2026, secção 3). A W5.1 está `em validação` (W5.1a/W5.1b implementadas; validação real servidor+Telegram/browser/owner pendente). As restantes slices — biblioteca, player/mistura, PWA/offline alargado e SmartMix/rádio/podcasts/metadados/aquisição — ficam pendentes para W5.2–W5.5. O fecho da Wave 5 não é declarado.

## 3. W5.1 — Auth/onboarding (dividida)

### W5.1a — Auth/access foundation concluída (17-12-2026)

**Web (cliente `web/`):**

- Login com password e desafio TOTP; bootstrap administrativo de primeira execução com token, definição de password e exposição única do secret TOTP/URI `otpauth` (com cópia e aviso).
- Aceitação de convite com definição de password e auto-login; estados de erro `invalid_invite`/convite expirado.
- Cliente de sessão/CSRF: cookie de sessão gerido apenas pelo servidor (`credentials: 'include'`), token CSRF mantido em memória e enviado em `X-CSRF-Token` nas escritas autenticadas; **nenhum segredo de sessão, CSRF, TOTP ou convite em `localStorage`/`sessionStorage`** (apenas preferências `mlib.locale`/`mlib.theme`).
- `AuthProvider`/guards de rota: instalação sem admin → `/bootstrap`; rotas protegidas anónimas → `/login` com retorno ao caminho pedido; perfil com setup pendente → `/onboarding` (exceto `/settings`, `/account`, `/admin`, `/onboarding`); `/admin` proibido para não-admin.
- Página de estado de onboarding sobre `GET /api/onboarding/status`: mostra honestamente `pending_telegram`, passos e estados acessíveis, sem pedir credenciais Telegram no browser.
- Administração: lista de contas, criação de convite `listener` com token mostrado uma só vez e botão de cópia, desativar/ativar e revogar sessões com confirmação.
- Conta/definições/logout, identidade na navegação/topbar, PT-PT/EN e estados responsivos/acessíveis (ARIA, foco, diálogos fecháveis por teclado).
- **Testes/validação Web:** 8 ficheiros / **56 testes** Vitest passaram; `npm run typecheck` e `npm run build` passaram.

**Servidor (dependência W2, estado `em validação`):**

- `ServerAuth.kt`, `ServerAuthCrypto.kt`, `ServerConfig` (`cookieSecure`/`adminBootstrapToken`), `ServerPlatform` (esquema de autenticação) e `HttpApi` com `/api/auth/*`, `/api/admin/*`, `/api/onboarding/status`; endpoints W1 preservados.
- Segurança: Argon2id (`password4j`), TOTP RFC 6238 cifrado em repouso, tokens de sessão/CSRF/convite guardados apenas como hash SHA-256, cookie `HttpOnly; Secure (por omissão); SameSite=Lax`, CSRF em escritas, rate limits, limite de corpo 64 KB, envelopes de erro e cabeçalhos de segurança; token de bootstrap persistido `0600`.
- Alinhamento de contrato: convite apenas para `listener`, `error.field`, estado `invited` e remoção de aspas do cookie no parser do servidor.
- **Testes/validação Servidor:** `:server:test` **66 testes, 0 falhas**, incluindo `ServerAuthHttpContractTest` com fluxo HTTP real em processo (dois clientes, cookie/CSRF, bootstrap/login/convite/admin/logout); desktop **1674 testes** inalterados, 0 falhas.
- Evidência completa em [server/wave-2-closure.md](../server/wave-2-closure.md).

### W5.1b — Onboarding implementada (17-12-2026, em validação)

**Âmbito implementado (Web + Server W3):**

- **Wizard state-driven** em `/onboarding`: Telegram (start, telefone, código com contagem de reenvio, password 2FA, QR com SVG/data URL e fallback de link, polling ~1,5 s em `waiting_qr`, cancelar/voltar e reset/logout), bot (`check`/`start`), destino (pesquisa de chats com bloqueio quando `canPost=false`), CloudSync opcional (restaurar com código de recuperação ou saltar; o código nunca é guardado), origens (pesquisa/multi-seleção persistida a partir do estado do servidor), progresso de indexação (polling com backoff/erro/limpeza) e resumo `ready` com continuar para a app. O `AuthProvider.refresh()` é chamado quando o onboarding fica `ready` para libertar o route guard.
- **Contrato API completo:** cliente/tipos em `web/src/api/client.ts`/`types.ts` para todos os endpoints `/api/onboarding/*` (`status`, `chats`, `telegram/start|phone|code|code/resend|password|qr|qr/cancel|logout`, `bot/check|start`, `destination`, `cloud-sync`, `sources`, `complete`) com cookie same-origin, CSRF em memória e `no-store`/`ApiError` com `Retry-After`.
- **Mapeamento de erros e i18n:** `invalid_phone`, `invalid_code`, `invalid_password`, `flood_wait`/429 com contagem, `telegram_busy`, `expired`, `bot_not_checked`, `invalid_state`, `setup_required`, erros de rede/sessão (`401` refresca a sessão) e fallback genérico; PT-PT/EN completos; estados acessíveis (ARIA, foco, progressbar, botões desativados durante ações).
- **Sem segredos em storage:** telefone, código, password 2FA, código de recuperação e link/data URL QR ficam apenas em estado de componente, limpos após submeter/desmontar/mudar de passo; só preferências (`mlib.locale`/`mlib.theme`) vão para `localStorage`. O browser nunca vê sessão Telegram/`apiId`/`apiHash`/token de stream.
- **Dependência QR:** `qrcode` **1.5.4** (MIT) e `@types/qrcode` 1.5.6 documentados em `web/NOTICE`/`web/README.md` (`package.json`/`package-lock.json` atualizados).
- **Servidor W3 (`em validação`, D-067):** diretórios por perfil `<data>/profiles/<id>/` + auth global `<data>/server.db` com migração legacy; `ProfileRuntimeManager` com runtime único serializado; `RealOnboardingRuntime` + provider fake; Telegram telefone/código/2FA/QR e logout/guarda de conta; bot check/start; destino/chats `can_post`; origens + indexação background; CloudSync skip/`restoreOnly` read-only; gate `403 setup_required` em tracks/stream antes de runtime/cache; routing/cache por perfil; Bearer W1 -> perfil 1; endpoints `/api/onboarding/*` com sessão+CSRF+`no-store`; `ServerMain` com ativação preguiçosa (sem `telegram_connected` eager). Evidência em [server/wave-3-closure.md](../server/wave-3-closure.md).

**Evidência de validação (17-12-2026):**

- **Web:** `npm test -- --run` passou **9 ficheiros / 82 testes, 0 falhas**; `npm run typecheck` e `npm run build` passaram.
- **Servidor:** `:server:test` passou **12 suites / 87 testes, 0 falhas**, incluindo `OnboardingApiTest`, `ProfileRuntimeManagerTest`, `CloudSyncRestoreTest` e contrato HTTP live com cookie+CSRF/isolamento de perfis.
- **Desktop:** **121 suites / 1674 testes, 0 falhas** (`MixInteractionQueueTest` re-executado determinístico verde).
- **Validação real (18-12-2026):** após fix de permissões/filtragem de chats no servidor e Web (listas restritas a chats próprios/admin, `can_post_messages` correto em canais, fail-closed, `MLib Archive` permitido como destino, revalidação em write/complete e Web a desativar `canPost !== true`), servidor **92 testes** e Web **83 testes** verdes; servidor CT de teste reimplantado preservando `/root/mlib-e2e`; owner concluiu onboarding com perfil 1 `owner GinjMusic` pronto e destino `MLib Archive`. Bug latente partilhado Android/desktop (`Telegram.rememberChat`/`Telegram.isOwnerOrAdmin`) registado para correção separada.
- **Reconfiguração pós-ready (18-12-2026):** ação `POST /api/onboarding/reconfigure` exposta no Web via botão **Reconfigurar destino/origens** em Definições/Conta (`AccountDetails`, perfis `ready`) e no `ReadyPanel` de `/onboarding`; reabre destino/origens sem alterar Telegram/bot/biblioteca, com cookie same-origin/CSRF e erro `indexing_busy` mapeado (PT-PT/EN). Testes: Web **9 ficheiros / 88 testes** (`npm test -- --run`) e servidor **13 suites / 94 testes**, 0 falhas; servidor CT de teste reimplantado preservando `/root/mlib-e2e`.
- **Confirmação do owner no ambiente CT (18-12-2026):** o owner confirmou que a filtragem de chats de destino/origem está correta (apenas chats próprios/admin) e que `MLib Archive` pode ser selecionado como destino após o fix e a ação de reconfiguração. A W5.1 permanece `em validação` (não fechada): continuam pendentes os critérios reais de três perfis/contas distintas, gate de perfil incompleto/reinício, restauro CloudSync real e migração legacy do Bearer W1, conforme aplicável.
- **Android:** `:app:compileDebugKotlin` passou (com `-PmlibRequireNativeLicenses=false`, opção documentada de compile-only; faltam ficheiros de licença nativos no ambiente local) e `:app:lintDebug` concluiu com `--dependency-verification=lenient` (aviso do classpath do lint).

**Limitações/TODOs conhecidos da W5.1b/W3:**

- Validação real pendente: TDLib/Telegram reais, bot, destino `can_post`, CloudSync real, browser/dispositivo live e ambiente do owner.
- Um único runtime ativo serializado por processo (concorrência worker-por-perfil/deglobalização de `AppText`/`Knowledge` pendente na W7).
- `CloudSync.restoreOnly` não reativa o sync outbound depois do restauro.
- Alguns códigos de erro raros do servidor mapeiam para mensagem genérica na UI; estados de email-code são expostos como `waiting_code` (sem UI dedicada de email).
- Se o destino for revogado durante o `complete`, o servidor mantém `pending_sources`, mas o painel Web não volta a expor o picker de destino nesse caso.
- O migrador legacy não copia ficheiros de média legacy existentes fora de `preferences`/`telegram`/chaves.

**Limitações conhecidas da W5.1a:** contrato apenas same-origin para cookie/CSRF, sem CORS; o perfil criado no bootstrap chama-se `Owner`; na W5.1a o onboarding era apenas um estado `pending_telegram` sem credenciais Telegram no browser (substituído pelo wizard W5.1b); a UI de auto-revogação de sessões do admin volta ao estado inicial no próximo `401`.

## 4. Slices planeadas

| Slice | Âmbito | Estado |
| --- | --- | --- |
| **W5.0 — Fundação Web** | `web/` React/Vite/TS/PWA shell, identidade MLib responsiva, PT-PT/EN, tema, cliente API + smoke version/health, rotas placeholder, componentes acessíveis, Vitest, lockfile npm, job CI web, notice clean-room. | **concluída** (17-12-2026; evidência na secção 2) |
| **W5.1 — Auth/onboarding** | **W5.1a (concluída):** login/TOTP, bootstrap admin, convite, sessão/CSRF em memória, guards, onboarding status, admin, conta/logout. **W5.1b (implementada em 17-12-2026):** wizard Telegram/bot/destino/origens/QR, restauro CloudSync opcional, indexação em background, gate `setup_required`, Server W3 (D-067). | **em validação (W5.1a/W5.1b implementadas; validação real servidor+Telegram/browser/owner pendente)** |
| **W5.2 — Biblioteca** | Início, Biblioteca, Procurar, faixas, favoritas, playlists, álbuns, artistas, fontes, paginação/ordenação, procura/filtros, artwork autorizado. | pendente (próxima; depende do servidor W4 e do contrato v1/golden) |
| **W5.3 — Player/mistura** | Web Audio dual-deck, fila de runtime, player fixo, progresso/seek, cue state, MIX-01/MIX-02/MIX-04, Media Session básico, preferências, prefetch/stream autorizado. | pendente (depende do contrato golden/política e do servidor W5) |
| **W5.4 — PWA/offline** | Service Worker shell-only, manifest/ícones/screenshots MLib, instalação/guia iOS, IndexedDB por perfil com quota/TTL/eviction/limpeza. | pendente (base shell-only entregue em W5.0; depende de W5.1/W5.3) |
| **W5.5 — SmartMix/rádio/podcasts/metadados/aquisição** | SmartMix/mood via domínio Kotlin, rádio, podcasts, metadados/conhecimento, aquisição/jobs/SSE. | pendente (depende do servidor W4/W5/W6 e W5.2/W5.3) |

## 5. Checklist desta entrada

- [x] **W5.0 — Fundação Web concluída (17-12-2026)**: React 19 + Vite 8 + TypeScript strict + `react-router-dom` + `lucide-react` + `vite-plugin-pwa`, shell responsivo com identidade MLib, PT-PT/EN, tema, cliente API com smoke `/api/version` e `/healthz` verificado contra backend local, rotas placeholder, componentes acessíveis, Vitest + Testing Library (6 ficheiros / 30 testes), `npm run typecheck` e `npm run build` passaram, `package-lock.json`/Node 24 com `npm ci` de 416 packages, SW shell-only sem cache de `/api` e `/healthz`, job CI web Node 24 com actions fixadas por SHA, `.gitignore`/`docs/build.md`/`web/README.md`/`web/NOTICE`, ícones/marca MLib originais sem referências MCat/AI Studio e sem alterações Gradle.
- [x] **W5.1a — auth/access foundation concluída (17-12-2026)**: login/TOTP, bootstrap admin com secret/URI TOTP de uso único, convite, cliente de sessão/cookie/CSRF em memória sem segredos em storage, guards de rota, onboarding status `pending_telegram` sem credenciais Telegram no browser, admin (lista/criar listener/desativar/ativar/revogar sessões), conta/definições/logout, PT-PT/EN e acessibilidade; 8 ficheiros / 56 testes, `npm run typecheck` e `npm run build` passaram; servidor W2 em validação com 66 testes/0 falhas incl. contrato HTTP live, desktop 1674 inalterado; evidência em [server/wave-2-closure.md](../server/wave-2-closure.md).
- [x] **W5.1b — onboarding implementada (17-12-2026)**: wizard Telegram (telefone/código/reenvio/2FA/QR/polling/cancelar)/bot (check/start)/destino (chats/`canPost`)/CloudSync opcional (restaurar ou saltar; código nunca guardado)/origens (pesquisa/multi-seleção)/progresso de indexação/resumo `ready` com `AuthProvider.refresh()`; cliente/tipos para todos os endpoints `/api/onboarding/*`; mapeamento de erros flood/429/estado; PT-PT/EN e acessibilidade; `qrcode` 1.5.4 MIT em NOTICE/README; sem segredos em storage. **Validação:** Web 9 ficheiros / **82 testes, 0 falhas**, typecheck/build verdes; servidor W3 **12 suites / 87 testes, 0 falhas** incl. contrato HTTP live com cookie+CSRF/isolamento; desktop **121 suites / 1674 testes, 0 falhas**; compile/lint Android locais. Server W3 e W5.1 `em validação` (validação real TDLib/Telegram/browser/owner pendente).
- [ ] **W5.2 — biblioteca** *(pendente; próxima)*: pré-requisitos do servidor W4 e contrato v1/golden.
- [ ] **W5.3 — player/mistura** *(pendente)*: Web Audio dual-deck, cue/MIX-01/02/04, Media Session básico, contrato de política/golden e servidor W5.
- [ ] **W5.4 — PWA/offline** *(pendente)*: SW shell-only alargado, IndexedDB por perfil, quota/TTL/eviction/limpeza, instalação/guia iOS.
- [ ] **W5.5 — SmartMix/rádio/podcasts/metadados/aquisição** *(pendente)*: sem reimplementação de domínio em TypeScript.
- [ ] **Documentação e registo de fecho** *(pendente)*: evidência W5.0, W5.1a e W5.1b registada; faltam evidência das restantes slices, validação real e fecho da Wave 5.

## 6. Critérios de fecho da Wave 5 (pendentes)

A Wave 5 só pode ser declarada `fechada` quando:

- [ ] todas as slices W5.0–W5.5 previstas para o âmbito acordado estiverem concluídas e verificadas (ou o âmbito for explicitamente redefinido pelo owner);
- [ ] `npm ci`, build, lint/typecheck e testes Vitest verdes em CI, e testes Playwright/contrato/golden conforme a fase;
- [ ] critérios de aceitação globais da Wave 4 (§9 de [wave-4-plan.md](wave-4-plan.md)) cumpridos com evidência;
- [ ] validação manual em Chrome, Android, Safari e iPhone registada (PWA/instalação, áudio em background/lock screen, Media Session, offline/limpeza, segurança);
- [ ] identidade MLib clean-room e notices/licenças verificados;
- [ ] evidência (comandos, resultados, commits/baselines, CI) registada neste documento e em [WEB-WAVES.md](../WEB-WAVES.md);
- [ ] validação do owner no ambiente aplicável.

**Estado actual:** Wave 5 **em curso**; **W5.0 Fundação Web concluída em 17-12-2026**; **W5.1a Auth/access foundation concluída em 17-12-2026**; **W5.1b onboarding implementada em 17-12-2026**; **W5.1 em validação (W5.1a/W5.1b implementadas; validação real servidor+Telegram/browser/owner pendente)**. **Próxima slice: W5.2 — Biblioteca**, pendente do **Server W4** (e do contrato v1/golden). W5.2–W5.5 pendentes; fecho ainda não declarado.
