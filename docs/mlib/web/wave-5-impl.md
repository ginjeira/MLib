# Wave 5 — Implementação do MLib Web

**Estado:** em curso — **W5.0 Fundação Web concluída (17-12-2026)**; W5.1–W5.5 pendentes; fecho da Wave 5 pendente\
**Data:** 17-12-2026\
**Wave mãe:** [WEB-WAVES.md](../WEB-WAVES.md)\
**Wave anterior:** [wave-4-plan.md](wave-4-plan.md) — fechada em 17-12-2026 (plano aprovado no mandato de avanço do owner)\
**Baseline MLib:** branch `main`, commit `4a11b8636c7a8e7681030ca52471d27c98492756` (17-12-2026; versão `0.2.9` publicada em 17-12-2026)\
**Baseline MCat-Player:** branch `main`, commit `3dab57b397fa08abbd587c087cc53f61a1db41ef` (congelado como referência funcional/visual)\
**Plano de entrada:** [wave-4-plan.md](wave-4-plan.md)\
**Alterações de código:** W5.0 concluída em `web/` (scaffold React/Vite/TypeScript/PWA fora do Gradle); sem alterações Gradle e sem alterações ao comportamento das fontes Web fora do scaffold.

## 1. Objectivo

Iniciar a construção do MLib Web conforme o plano aprovado na Wave 4, começando pela **W5.0 — Fundação Web** em `web/`, sem tocar nas fronteiras do Gradle nem duplicar domínio Kotlin em TypeScript.

O owner confirmou o fecho da Wave 3 na 0.2.9 e mandou avançar com o plano e iniciar a implementação do MLib Web; esta wave arranca em 17-12-2026 sobre o baseline 0.2.9 / `main` `4a11b86`. A W5.0 foi concluída em 17-12-2026 com evidência de instalação, typecheck, testes, build/PWA e smoke do proxy contra backend local; as slices seguintes e o fecho da Wave 5 permanecem pendentes.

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

As restantes slices — auth/onboarding, biblioteca, player/mistura, PWA/offline alargado e SmartMix/rádio/podcasts/metadados/aquisição — ficam pendentes para W5.1–W5.5. O fecho da Wave 5 não é declarado.

## 3. Slices planeadas

| Slice | Âmbito | Estado |
| --- | --- | --- |
| **W5.0 — Fundação Web** | `web/` React/Vite/TS/PWA shell, identidade MLib responsiva, PT-PT/EN, tema, cliente API + smoke version/health, rotas placeholder, componentes acessíveis, Vitest, lockfile npm, job CI web, notice clean-room. | **concluída** (17-12-2026; evidência na secção 2) |
| **W5.1 — Auth/onboarding** | Login/sessão por cookie, convite/password, CSRF, logout, gate de onboarding, wizard Telegram/bot/destino/origens, restauro CloudSync, estados `pending_*`/`ready`, admin mínimo. | pendente (depende do servidor W2/W3 e da decisão de perfis) |
| **W5.2 — Biblioteca** | Início, Biblioteca, Procurar, faixas, favoritas, playlists, álbuns, artistas, fontes, paginação/ordenação, procura/filtros, artwork autorizado. | pendente (depende do servidor W3/W4) |
| **W5.3 — Player/mistura** | Web Audio dual-deck, fila de runtime, player fixo, progresso/seek, cue state, MIX-01/MIX-02/MIX-04, Media Session básico, preferências, prefetch/stream autorizado. | pendente (depende do contrato golden/política e do servidor W5) |
| **W5.4 — PWA/offline** | Service Worker shell-only, manifest/ícones/screenshots MLib, instalação/guia iOS, IndexedDB por perfil com quota/TTL/eviction/limpeza. | pendente (base shell-only entregue em W5.0; depende de W5.1/W5.3) |
| **W5.5 — SmartMix/rádio/podcasts/metadados/aquisição** | SmartMix/mood via domínio Kotlin, rádio, podcasts, metadados/conhecimento, aquisição/jobs/SSE. | pendente (depende do servidor W4/W5/W6 e W5.2/W5.3) |

## 4. Checklist desta entrada

- [x] **W5.0 — Fundação Web concluída (17-12-2026)**: React 19 + Vite 8 + TypeScript strict + `react-router-dom` + `lucide-react` + `vite-plugin-pwa`, shell responsivo com identidade MLib, PT-PT/EN, tema, cliente API com smoke `/api/version` e `/healthz` verificado contra backend local, rotas placeholder, componentes acessíveis, Vitest + Testing Library (6 ficheiros / 30 testes), `npm run typecheck` e `npm run build` passaram, `package-lock.json`/Node 24 com `npm ci` de 416 packages, SW shell-only sem cache de `/api` e `/healthz`, job CI web Node 24 com actions fixadas por SHA, `.gitignore`/`docs/build.md`/`web/README.md`/`web/NOTICE`, ícones/marca MLib originais sem referências MCat/AI Studio e sem alterações Gradle.
- [ ] **W5.1 — auth/onboarding** *(pendente)*: pré-requisitos do servidor W2/W3 e decisão do modelo de perfis fechada.
- [ ] **W5.2 — biblioteca** *(pendente)*: pré-requisitos do servidor W3/W4 e contrato v1/golden.
- [ ] **W5.3 — player/mistura** *(pendente)*: Web Audio dual-deck, cue/MIX-01/02/04, Media Session básico, contrato de política/golden e servidor W5.
- [ ] **W5.4 — PWA/offline** *(pendente)*: SW shell-only alargado, IndexedDB por perfil, quota/TTL/eviction/limpeza, instalação/guia iOS.
- [ ] **W5.5 — SmartMix/rádio/podcasts/metadados/aquisição** *(pendente)*: sem reimplementação de domínio em TypeScript.
- [ ] **Documentação e registo de fecho** *(pendente)*: evidência W5.0 registada; faltam evidência das restantes slices, validação e fecho da Wave 5.

## 5. Critérios de fecho da Wave 5 (pendentes)

A Wave 5 só pode ser declarada `fechada` quando:

- [ ] todas as slices W5.0–W5.5 previstas para o âmbito acordado estiverem concluídas e verificadas (ou o âmbito for explicitamente redefinido pelo owner);
- [ ] `npm ci`, build, lint/typecheck e testes Vitest verdes em CI, e testes Playwright/contrato/golden conforme a fase;
- [ ] critérios de aceitação globais da Wave 4 (§9 de [wave-4-plan.md](wave-4-plan.md)) cumpridos com evidência;
- [ ] validação manual em Chrome, Android, Safari e iPhone registada (PWA/instalação, áudio em background/lock screen, Media Session, offline/limpeza, segurança);
- [ ] identidade MLib clean-room e notices/licenças verificados;
- [ ] evidência (comandos, resultados, commits/baselines, CI) registada neste documento e em [WEB-WAVES.md](../WEB-WAVES.md);
- [ ] validação do owner no ambiente aplicável.

**Estado actual:** Wave 5 **em curso**; **W5.0 Fundação Web concluída em 17-12-2026**; W5.1–W5.5 pendentes (W5.1 depende do servidor W2/W3). Fecho ainda não declarado.
