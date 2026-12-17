# Wave 4 — Plano do MLib Web

**Estado:** fechada — plano aprovado no mandato de avanço do owner em 17-12-2026\
**Data:** 17-12-2026\
**Wave mãe:** [WEB-WAVES.md](../WEB-WAVES.md)\
**Wave anterior:** [wave-3-impl.md](wave-3-impl.md) — fechada em 17-12-2026 por validação do owner\
**Baseline MLib:** branch `main`, commit `4a11b8636c7a8e7681030ca52471d27c98492756` (17-12-2026; versão `0.2.9` publicada em 17-12-2026)\
**Baseline MCat-Player:** branch `main`, commit `3dab57b397fa08abbd587c087cc53f61a1db41ef` (congelado como referência funcional/visual)\
**Entrada:** [WEB-WAVES.md](../WEB-WAVES.md), [SERVER-WAVES.md](../SERVER-WAVES.md), [SERVER-PROPOSAL.md](../SERVER-PROPOSAL.md), [wave-1-audit.md](wave-1-audit.md), [wave-2-spec.md](wave-2-spec.md) e [wave-3-impl.md](wave-3-impl.md)\
**Alterações de código:** nenhuma — wave exclusivamente documental\
**Testes:** não executados nesta wave; os testes de contrato/golden e de UI/Web pertencem à Wave 5 e às waves do servidor

## 1. Objectivo

Definir o plano de execução do MLib Web sobre o baseline 0.2.9 / `main` `4a11b86`, depois de o owner ter confirmado o fecho da Wave 3 («Finalmente acho que ficou tudo correcto») e mandado avançar com o plano e iniciar a implementação Web.

O plano fixa:

- a arquitectura e as fronteiras de `web/` no repositório MLib, fora do Gradle;
- o contrato de API e as regras de compatibilidade/versionamento;
- a divisão de responsabilidades entre Kotlin (domínio/fonte de verdade) e browser (Web Audio/fila de execução);
- os pré-requisitos de autenticação, onboarding e perfis do servidor;
- o desenho de segurança, offline e PWA;
- as fases de funcionalidades (MVP vs. posterior), as slices W5.0–W5.5, os critérios de aceitação, a estratégia de testes e os riscos/decisões abertas.

O MCat-Player continua **congelado** como referência funcional/visual. Não há cópia de código, assets, dados ou marca do MCat-Player; qualquer reutilização futura exigiria verificação de licença e notice explícito.

## 2. Âmbito e arquitectura

### 2.1 Decisões estruturais

| Tema | Decisão |
| --- | --- |
| Localização | `web/` vive no mesmo repositório MLib, **fora do Gradle** (`settings.gradle.kts` continua só com `:desktop`, `:server` e `:app`). |
| Stack | **React 19 + Vite + TypeScript + `vite-plugin-pwa`**. |
| Gestor de pacotes | **npm** com `web/package-lock.json` commitado; instalação reprodutível com `npm ci`. |
| Toolchain Node | **Node 24** fixado (`.nvmrc`/engines e CI); toolchain própria do Web, independente do JDK/Gradle. |
| Testes de unidade/componente | **Vitest + Testing Library**; Playwright numa fase posterior (ver §10). |
| Desenvolvimento local | Vite dev server com proxy de `/api` e `/healthz` para `http://127.0.0.1:8080`; **sem CORS inicialmente**. |
| Produção | Mesma origem que o servidor: `web/dist` servido pelo `server/` com fallback SPA (fase posterior do servidor) ou atrás de reverse proxy que encaminha `/api`/`/healthz` e o SPA. Sem CORS entre origens distintas no MVP. |
| Identidade | Reimplementação limpa com identidade MLib: ícones, ilustrações, fontes/logótipo e assets próprios ou com licença verificada; **nenhum código/asset MCat-Player** e **nenhum asset AI Studio**; avisos de terceiros (`third-party`/notices) no repositório Web. |
| Fronteira Android/Desktop | `app/`, `desktop/` e `shared/` nunca dependem de `web/` ou de `server/`. O Android mantém-se local-first e funcional sem servidor. |
| Fonte de verdade | Domínio e regras vivem uma única vez em Kotlin (`shared/`/`server/`) e são consumidos por API/contrato; proibida a reimplementação de SmartMix, mood continuation, ordenação, metadados, deduplicação ou aquisição em TypeScript. |

### 2.2 Estrutura prevista de `web/`

```text
web/
  package.json / package-lock.json
  .nvmrc
  index.html
  vite.config.ts
  tsconfig*.json
  public/ (ícones/manifest MLib)
  src/
    app/ (shell, rotas, providers, tema, i18n PT-PT/EN)
    api/ (cliente HTTP, tipos de contrato, erros, CSRF)
    audio/ (Web Audio dual-deck, fila de runtime, Media Session)
    policy/ (contrato/vectors golden consumidos, sem reimplementar domínio)
    features/ (auth, onboarding, biblioteca, procura, playlists, álbuns, artistas, player, smartmix, rádio, podcasts, aquisição, definições)
    offline/ (IndexedDB por perfil, quota/TTL, limpeza)
    components/ (componentes acessíveis e reutilizáveis)
  tests/ (unit/component, contract/golden, e2e Playwright posterior)
```

### 2.3 Relação com o servidor

- O servidor Kotlin (`server/`) é o único ponto de contacto com Telegram/TDLib, sessões MLib, cache de média e jobs.
- O browser nunca recebe `apiId`, `apiHash`, sessão Telegram/string de sessão nem token de stream em URL/storage.
- O streaming usa o cookie de sessão MLib e pedidos autorizados por perfil com `Range`/`HEAD`.
- `web/` não introduz dependências circulares nem altera o Gradle.

## 3. API e contrato

### 3.1 Baseline actual do servidor

O baseline `main` `4a11b86` tem o servidor apenas na **Wave 1** do servidor: `GET /healthz`, `GET /api/version`, `GET /api/tracks` e `GET /api/stream/{trackId}`, com autenticação por `Authorization: Bearer` de serviço, cache temporário e `Range`/`HEAD`/`206`/`416`. **Não existem ainda** contas, sessões de utilizador, onboarding, perfis operacionais, biblioteca multi-perfil, player/preferências, SmartMix, rádio, podcasts, metadados ou aquisição na API. Esses endpoints são pré-requisitos das waves W2–W6 do servidor (ver [SERVER-WAVES.md](../SERVER-WAVES.md)).

### 3.2 Decisões de contrato

1. **Prefixo `/api` mantido**, preservando a compatibilidade com a Wave 1 do servidor: `GET /api/version`, `GET /api/tracks` e `GET /api/stream/{trackId}` (além de `GET /healthz`).
2. **Formato v1 explícito:** respostas JSON (`Content-Type: application/json; charset=utf-8`), formas de erro estáveis (`{ "error": { "code": "...", "message": "..." } }`), paginação consistente (`items`, `nextCursor`/`total` conforme decisão W2 do servidor), datas em ISO-8601 UTC, identificadores opacos e sem campos internos/segredos.
3. **Contrato testado:** testes de contrato/golden no Kotlin e no Web sobre fixtures versionadas; o contrato faz parte do repositório e qualquer alteração de forma exige actualização de fixtures/testes.
4. **Compatibilidade:** o prefixo `/api` v1 é aditivo dentro da mesma versão. Qualquer alteração breaking exige **versão explícita** (ex.: `/api/v2` ou negociação/cabeçalho versionado documentado), nunca quebra silenciosa.
5. **Autenticação de utilizadores** segue [SERVER-WAVES.md](../SERVER-WAVES.md) W2: sessão em cookie `HttpOnly; Secure; SameSite=Lax`, rotação, CSRF em escritas, rate limits, Argon2id, TOTP para admin, convites de uso único. O Bearer de serviço da W1 não é exposto ao browser.
6. **Gate de onboarding** segue W3: antes de `telegram_linked`, biblioteca/stream/aquisição devolvem `403 setup_required`; o perfil tem estados retomáveis `pending_telegram → pending_destination → pending_sources → ready`.
7. **Isolamento por perfil:** cada endpoint valida o perfil da sessão; acesso cruzado devolve `403`/`404` sem revelar existência; o Web nunca aceita `profile_id` arbitrário do cliente como autorização.
8. **Fronteira de segredos:** o browser nunca recebe sessão Telegram, `apiId`, `apiHash`, token de stream ou credenciais TDLib; erros/logs não expõem PII/segredos.

### 3.3 Endpoints necessários para o Web MVP, por área

| Área | Endpoints/operações previstas (contrato a fechar nas waves do servidor) |
| --- | --- |
| Versão/saúde | `GET /healthz` (liveness), `GET /api/version` (versão/commit/capabilities públicas do servidor), `about`. |
| Autenticação/admin | Login/logout, sessão actual (`/api/auth/session`), CSRF, convite (definir password), recuperação/rotação de sessão; admin: criar conta/convite, listar estado, desactivar, revogar sessões (W2). |
| Onboarding | Estado do perfil, Telegram (telefone/código/2FA/QR no contexto autenticado), bot, destino (`can_post`), origens, restauro CloudSync opcional, progresso de indexação inicial, conclusão `ready` (W3). |
| Biblioteca/procura | Faixas, filtros por fonte/offline, ordenação, paginação; procura por título/artista/álbum; favoritas (adicionar/remover); playlists e itens; álbuns; artistas; fontes; capas de faixa/playlist/álbum; artwork servido com autorização/isolamento (W4). |
| Streaming | `GET /api/stream/{trackId}` com cookie de sessão, `Range`, `HEAD`, `206`/`416`, `ETag`/validação condicional e `Accept-Ranges`; sem token de stream no browser; autorização antes de cache/leitura (W1/W2/W4). |
| Player/estado | Estado de reprodução, fila por perfil, posição/progresso, prefetch controlado (1–2 faixas seguintes), política de mix/cue, preferências de reprodução (W5 do servidor). |
| SmartMix/mood | Geração/consulta SmartMix, continuação de mood e acções de top-up via domínio Kotlin (sem heurística TS). |
| Rádio | Diretório/pesquisa, favoritas, recentes e reprodução externa (stream live, sem crossfade) via domínio Kotlin. |
| Podcasts | Subscrições, refeições/feed, episódios, progresso e reprodução (fase P1). |
| Metadados/conhecimento | Enriquecimento, sugestões de capa (roteadas pelo servidor), completude de álbum, conhecimento/artistas (fase P1). |
| Aquisição/jobs | Pesquisa no bot, revisão, commit, jobs por perfil, progresso SSE/cancelamento/retoma (W6 do servidor; fase P1). |
| Definições | Preferências de UI/tema/idioma e definições de reprodução por perfil. |

Os nomes finais de rotas e payloads são propriedade do contrato do servidor; o Web consome-os sem duplicar regras. `GET /api/tracks` e `GET /api/stream/{trackId}` mantêm compatibilidade de formato/range na medida do possível, com evolução aditiva e testes de contrato.

## 4. Reprodução, fila e mistura no Web

### 4.1 Fronteira de responsabilidade

- **Browser:** pose e tempo-real do **Web Audio dual-deck** (`HTMLAudioElement`/`MediaElementSource`, `GainNode` por deck, master gain, curvas), fila de execução local da sessão, controlos de transporte, `Media Session` básico e cache/offline.
- **Kotlin (`shared/`/`server/`):** fonte de verdade para biblioteca, SmartMix, mood, ordenação, metadados, preferências, análise/plano de transição e regras de elegibilidade; o Web não reimplementa domínio.

### 4.2 Contrato de política de reprodução/mistura e golden vectors

Extrair de Kotlin um **contrato puro de política de playback/mistura** com vectores golden partilhados e testados em ambos os lados, cobrindo pelo menos:

- curvas `EQUAL_POWER` e `MIX`;
- `trueCrossfadeFadeMs` e clamp ao tempo restante/speed;
- mistura manual MIX-01: duração efectiva `min(configurado > 0 ? configurado : 8 s, 12 s)` (fallback 8 s, teto 12 s);
- espera de prontidão do utilizador de **8 s** (fluxo de cue/deck acionável) e espera de ganho automático de **750 ms**;
- estados de cue `UNAVAILABLE`/`PREPARING`/`READY` e invalidações;
- matriz de decisão de “Seguinte” MIX-02 (fade 0 = skip duro, transição activa = cancelar + skip, fallback, repeat-one, rádio/podcast/externo, fim de fila) e duração rápida 2–4 s;
- MIX-04 (blend para nova fila, outgoing fora da fila, índice 0, fallback).

O Web consome estes vectores/fixtures em testes golden; não há reimplementação TS de SmartMix, mood, ordenação, deduplicação, normalização ou aquisição. Fica aberta a opção futura de um **módulo de política Kotlin/JS ou Kotlin/Wasm** gerado a partir do mesmo código-fonte, substituindo o consumo de fixtures por execução directa sem duplicação.

### 4.3 Web Audio e Media Session

- Implementar o grafo dual-deck Web Audio com as curvas/ganhos do contrato MLib.
- `Media Session` básico: metadados (título, artista, álbum, artwork autorizado) e acções play/pause/next/prev/seek; o handler `nexttrack` mapeia para o mesmo contrato MIX-02.
- Web Audio implementa as curvas/ganhos e a política de cue; o servidor fornece o stream autorizado e, quando disponível, a análise/plano de transição.
- **True beat-matched Mix** no Web: consome a análise/plano de transição do servidor quando disponível; caso contrário usa fallback adaptativo `MIX`/`EQUAL_POWER` baseado em tempo, com a mesma semântica de limites/fallback.
- Não há integração nativa **Android Auto/CarPlay** no Web (D-059); apenas Media Session básico. Um **Modo Carro Web** não nativo pode ser adicionado como UI opcional posteriormente.
- Autoplay/`AudioContext.resume`, buffering, suspensão/retoma e comportamento em background/iOS Safari são validados cedo (ver riscos).

## 5. Autenticação, onboarding e perfis (pré-requisitos do servidor)

O Web depende explicitamente das waves **W2 (Acesso/administração)**, **W3 (Onboarding)** e **W4 (Biblioteca/procura)** do servidor. No baseline actual o servidor só tem a W1 (Bearer de serviço); estas waves do servidor devem ser implementadas **em paralelo como pré-requisito**, sem declarar o Web MVP operacional antes de existirem.

- **W2:** `accounts`/`sessions`/`profiles`, Argon2id, convites de uso único (48 h), login/logout, cookie `HttpOnly; Secure; SameSite=Lax`, rotação, CSRF, rate limit, papéis `admin`/`listener`, TOTP obrigatório para admin, página/API de administração.
- **W3:** onboarding Telegram por perfil no contexto autenticado (telefone/código/2FA ou QR, bot, destino `can_post`, origens), estados retomáveis `pending_telegram → pending_destination → pending_sources → ready`, `403 setup_required` antes de `telegram_linked`, restauro CloudSync opcional, indexação inicial em background.
- **W4:** biblioteca/procura/paginação/favoritas/capas/playlists/álbuns/artistas/fontes com isolamento por perfil e matriz de acesso cruzado.

### 5.1 Modelo de posse de perfis (decisão bloqueante do servidor W2)

Está aberta no servidor a escolha entre:

- **BD partilhada com `profile_id`** em todas as tabelas de perfil (modelo previsto em [SERVER-PROPOSAL.md](../SERVER-PROPOSAL.md)); ou
- **por perfil: app/data-dir próprio** (processo ou diretório isolado por perfil).

**Recomendação:** adoptar **um único modelo autoritativo** — preferencialmente a BD partilhada com `profile_id` e filtragem obrigatória por sessão/perfil, salvo se a validação técnica do dispatcher TDLib/singletons obrigar ao fallback de processo por perfil. É obrigatório **rejeitar um modelo misto ambíguo** (parte dos dados globais, parte por perfil, sem regra única): a decisão tem de estar fechada na W2 do servidor **antes** da implementação do Web de biblioteca/player, com testes de isolamento por perfil. O Web trata o perfil como derivado exclusivamente da sessão autenticada.

**Nota de fecho (17-12-2026):** decisão resolvida em **D-067** — diretórios por perfil `<data>/profiles/<id>/` + base de dados global de autenticação `<data>/server.db`, com `profile_id` legado/inerte, um único runtime ativo serializado por processo na W3 (worker-por-perfil/deglobalização na W7), Bearer W1 -> perfil 1, migração legacy preservada, `CloudSync.restoreOnly` apenas de leitura e nenhuma autorização por `profile_id` do cliente. Evidência em [server/wave-3-closure.md](../server/wave-3-closure.md). O texto original acima mantém-se como histórico.

## 6. Segurança, offline e PWA

### 6.1 Segurança Web/servidor

- Cookie de sessão **`HttpOnly; Secure; SameSite=Lax`** (rotação no login/TOTP, 30 dias); sem tokens/sessões em `localStorage`, `sessionStorage`, URLs ou logs.
- **CSRF** em todos os pedidos de escrita (token/sincronizador conforme decisão do servidor W2).
- **Rate limits** por IP/conta e respostas de login que não revelam existência de conta.
- **Cabeçalhos de segurança/CSP** na entrega do SPA: `Content-Security-Policy` restritiva (sem `unsafe-eval`; scripts/estilos/connect-src/media-src controlados; `object-src 'none'`, `frame-ancestors`), `X-Content-Type-Options: nosniff`, `Referrer-Policy`, `Permissions-Policy` mínima e HSTS quando atrás de TLS/reverse proxy.
- Sem endpoints de debug/demo, sem credenciais/segredos no cliente, sem fetch directo do browser a serviços externos de metadados/iTunes (tudo roteado pelo servidor).
- Cache de média autorizado **antes** de servir; sem cache público de respostas autenticadas; isolamento por perfil também em `ETag`/`Range`.

### 6.2 Offline, IndexedDB e Service Worker

- **Service Worker inicialmente shell-only:** pré-cache do shell/app assets; **nunca** cachear `/api/*`, respostas autenticadas ou streams por omissão (excepto estratégia explícita autorizada na fase offline).
- **IndexedDB em fase posterior (W5.4):** âmbito **por perfil**, quota por origem, TTL e eviction (LRU/limites), versão de esquema e migração; **limpar no logout e na troca de conta**; não guardar cookies/tokens em storage exportável; metadados mínimos necessários; compatibilidade com browser privado/partilhado.
- Limites do **iOS Safari**: quota/eviction agressiva, áudio em background, persistência do cookie na PWA e limitações de instalação — validar cedo em iPhone real; sem promessas de offline "ilimitado".
- **PWA instalável:** manifest MLib (nome/ícones/screenshots próprios), modo `standalone`, guia de instalação iOS (Partilhar → Ecrã Principal) e PT-PT/EN; sem AA/CarPlay nativo prometido.
- **Sem instalador/updater nativo** no Web; actualizações são entrega do SPA/Service Worker.

## 7. Fases de funcionalidades (MVP vs. posterior)

| Fase | Funcionalidades | Notas |
| --- | --- | --- |
| **P0 — MVP Web** | Shell, tema/idioma PT-PT/EN, login/sessão/convite, onboarding, Início, Biblioteca, Procurar, favoritas, playlists, álbuns, artistas, player fixo, fila, cue, mix manual/Seguinte, Media Session básico, PWA instalável + guia iOS, definições. | Depende do servidor W2/W3/W4/W5 e do contrato de política/stream. |
| **P1 — Paridade alargada** | Offline/downloads e prefetch, rádio, podcasts, SmartMix/mood, metadados/conhecimento, aquisição/jobs (SSE). | Offline sujeito ao desenho de segurança; aquisição depende do servidor W6. |
| **P2 — Operação/backlog** | Saúde/diagnóstico (sem segredos), duplicados, gestão de fontes, upload/importação local (se aprovado), Modo Carro Web não nativo. | Sem prometer AA/CarPlay nativos. |
| **N/A no Web** | Android Auto/CarPlay nativos, autenticação Telegram no browser (apiId/apiHash/sessão Telegram), instalador/updater nativo. | Mantidos no Android nativo ou fora de âmbito por D-059/segurança. |

## 8. Slices de implementação da Wave 5

| Slice | Objectivo e entregáveis | Critérios de aceitação | Dependências |
| --- | --- | --- | --- |
| **W5.0 — Fundação/scaffold** *(iniciado em 17-12-2026; em curso)* | `web/` React 19 + Vite + TypeScript + `vite-plugin-pwa`; React Router/estado/tema; i18n PT-PT/EN; identidade MLib e assets próprios; `package-lock.json` commitado; Node 24 pin; cliente API com base same-origin/proxy `/api`+`/healthz`; smoke `version`/`healthz`; rotas placeholder acessíveis; componentes base acessíveis; Vitest + Testing Library; job CI web; notice clean-room/third-party. | `npm ci`, `npm run build`, lint/typecheck e Vitest verdes em CI; app arranca em dev com proxy para `127.0.0.1:8080` sem CORS; smoke de `/api/version` e `/healthz`; PT-PT/EN e tema funcionais; nenhum asset/código MCat ou AI Studio; rotas placeholder navegáveis/acessíveis. | Nenhuma dependência de servidor W2; apenas W1 para smoke/version. |
| **W5.1 — Auth/onboarding** | Login, sessão, convite/password, CSRF, logout, gate de onboarding, wizard Telegram/bot/destino/origens, restauro CloudSync, estados `pending_*`/`ready`, página admin mínima. | Sem auto-registo; sessão por cookie; CSRF/rate limit validados; onboarding retomável; `403 setup_required` respeitado; isolamento por perfil. | Servidor W2/W3 e modelo de perfis fechado. |
| **W5.2 — Biblioteca** | Início, Biblioteca, Procurar, faixas, favoritas, playlists, álbuns, artistas, fontes, paginação/ordenação, artwork autorizado, procura/filtros. | Listas 1000+ com paginação fluida; favoritas/capas persistem; acesso cruzado 403/404; nenhuma regra de domínio em TS. | Servidor W3/W4, contrato v1/golden, W5.1. |
| **W5.3 — Player/mistura** | Web Audio dual-deck, fila de runtime, player fixo, progresso/seek, cue state, MIX-01/MIX-02/MIX-04, Media Session básico, preferências, prefetch/stream autorizado. | Curvas/ganhos/clamp iguais aos golden Kotlin; mix manual/Seguinte/segundo toque/fallback; cue `UNAVAILABLE/PREPARING/READY`; sem regressão de rádio/podcast/externo/repeat; áudio em background validado em Chrome/Android/Safari/iPhone. | Servidor W5 (stream/estado/fila/preferências), contrato golden/política, W5.2. |
| **W5.4 — PWA/offline** | Service Worker shell-only, manifest/ícones/screenshots MLib, instalação/guia iOS, IndexedDB por perfil com quota/TTL/eviction/limpeza, gestão de armazenamento. | SW não cacheia `/api/*`/streams por omissão; logout/troca de conta limpa dados; sem tokens/cookies em storage; quota/eviction/iOS documentados e testados; PWA instalável. | W5.0/W5.1/W5.3; decisão de política offline. |
| **W5.5 — SmartMix/rádio/podcasts/metadados/aquisição** | SmartMix/mood (domínio Kotlin), rádio, podcasts, metadados/conhecimento, aquisição/jobs/SSE. | Resultados determinísticos/contrato; sem reimplementação TS; exclusões de mix em rádio/podcast; jobs isolados por perfil e retomáveis. | Servidor W4/W5/W6 e endpoints correspondentes; W5.2/W5.3. |

## 9. Critérios de aceitação globais do MLib Web (W5)

- [ ] `web/` fora do Gradle, npm lockfile commitado, Node 24 fixado, CI web verde (install/build/lint/typecheck/testes).
- [ ] Identidade MLib clean-room: sem código/assets MCat-Player ou AI Studio; notices de terceiros e licenças verificadas.
- [ ] Contrato `/api` v1 estável com testes golden/contrato; breaking changes exigem versão explícita.
- [ ] Autenticação por cookie/CSRF/rate limit, onboarding `403 setup_required`, isolamento por perfil; browser sem segredos Telegram/token de stream.
- [ ] Reprodução Web Audio dual-deck com política/golden MLib, cue states, MIX-01/02/04 e Media Session básico; true beat-matched Mix consome plano do servidor quando disponível.
- [ ] Shell-only SW por omissão; offline IndexedDB por perfil com quota/TTL/eviction/limpeza no logout/troca de conta.
- [ ] PWA instalável + guia iOS; sem instalador/updater nativo e sem AA/CarPlay nativo.
- [ ] Testes Vitest/Testing Library, contrato/golden e Playwright (browser/PWA/áudio/segurança) verdes conforme fase; validação manual em Chrome, Android, Safari e iPhone registada.
- [ ] Sem duplicação de domínio Kotlin em TypeScript; matriz de impacto/paridade documentada.

## 10. Estratégia de testes

| Nível | Ferramenta | Âmbito |
| --- | --- | --- |
| Unidade/componente | **Vitest + Testing Library** | Componentes acessíveis, hooks, cliente API/erros, i18n PT-PT/EN, tema, reducers/estado de UI, formatação, validações de formulário. |
| Contrato/golden | Vitest + fixtures Kotlin | Forma de respostas/erros/paginação/versionamento; vectores de curvas/fades/clamp/cue/MIX-01..04; paridade com os testes golden Kotlin. |
| Integração/browser | **Playwright** (fase posterior) | Rotas SPA, auth/CSRF, fluxos de biblioteca/player, PWA/Service Worker, offline/limpeza, segurança (CSP/cookies/storage), permissões e teclado/foco. |
| Áudio | Playwright + validação manual | Autoplay/`AudioContext`, crossfade/ganhos, seek/progresso, background/Media Session; comparação com golden e audição manual. |
| Manual/dispositivo | Chrome, Android, Safari, iPhone | Instalação PWA/guia iOS, áudio em background/lock screen, cookie persistente, limites de armazenamento iOS, Media Session/lock screen, responsividade e acessibilidade. |

Os testes de áudio real/background e PWA em iOS não são substituíveis apenas por testes unitários; a validação manual em dispositivo real faz parte da aceitação.

## 11. Dependências, riscos e decisões abertas

### 11.1 Dependências

- Servidor W2 (contas/sessões/CSRF/rate limits/admin/TOTP + modelo de perfis) e W3 (onboarding/Telegram/TDLib por perfil/`setup_required`).
- Servidor W4 (biblioteca/procura/favoritas/capas) e W5 (player/fila/progresso/prefetch/preferências).
- Servidor W6 (aquisição/jobs/SSE) para P1; servidor W7 (TLS/Tunnel/headers/backups/operação) para exposição real.
- Contrato de streaming autorizado com `Range`/`HEAD`/`206`/`416`/`ETag` e autorização por perfil.
- Fixtures golden Kotlin para curvas/política/cue/MIX-01..04.
- Validação iOS/Safari precoce (áudio em background, cookie em PWA, armazenamento) com plano B se falhar.

### 11.2 Riscos

| Risco | Impacto | Mitigação |
| --- | --- | --- |
| Servidor W2–W5 atrasado | Web MVP bloqueado | Implementar waves do servidor em paralelo; definir contrato/fixtures cedo; W5.0 não depende de W2. |
| Modelo de perfis ambíguo | Fugas de dados/acesso cruzado | Fechar decisão única na W2 do servidor antes da biblioteca/player; matriz de isolamento e testes 403/404. |
| iOS Safari background/PWA | Player inutilizável em iPhone | Validar cedo em dispositivo real; Media Session/fallback; documentar limites. |
| Duplicação de domínio em TS | Divergência Android/Web | Contrato/golden Kotlin; proibir reimplementação; opção Kotlin/JS/Wasm. |
| Offline com dados sensíveis/quota | Fuga entre perfis/armazenamento cheio | SW shell-only; IndexedDB por perfil; limpeza no logout; TTL/eviction; sem tokens/cookies. |
| CSP/Service Worker/integração same-origin | Quebra de media/streams | Desenhar cabeçalhos e origem única cedo; testes Playwright de segurança/stream. |
| Licenciamento/identidade | Contaminação de licença | Clean-room, assets próprios, notices; revisão antes de merge. |
| Autoplay/buffering Web Audio | UX quebrada | Gestos do utilizador, `AudioContext.resume`, estados de buffering/erro e testes manuais. |

### 11.3 Decisões abertas (a fechar antes das slices dependentes)

1. **Modelo de posse de perfis (servidor W2, bloqueante):** BD partilhada com `profile_id` vs. app/data-dir por perfil; recomendação: modelo único partilhado com filtragem por sessão, rejeitando mistura ambígua.
2. **Entrega same-origin em produção:** static/SPA fallback no `server/` vs. reverse proxy; decisão do servidor W7/operação.
3. **Mecanismo CSRF:** cabeçalho token/sincronizador vs. cookie double-submit; alinhar com W2 do servidor.
4. **Formato dos golden/vectors de política:** JSON versionado no repositório e/ou módulo Kotlin/JS/Wasm futuro.
5. **Contrato de análise/plano true-mix para o Web:** endpoints/campos e disponibilidade por faixa; fallback MIX/equal-power quando ausente.
6. **Política offline/quota/TTL:** limites por origem/dispositivo, conteúdo cacheable e estratégia de eviction em iOS.
7. **Rate limits/limites de API** por conta/IP e comportamento de erros/retry no cliente.
8. **Âmbito de P1/P2** (rádio, podcasts, SmartMix, metadados, aquisição, Modo Carro Web) e ordem face à validação iOS.

## 12. Registo de fecho da Wave 4

**Data:** 17-12-2026\
**Estado:** fechada — plano aprovado no mandato de avanço do owner em 17-12-2026\
**Validação do owner:** o owner confirmou o fecho da Wave 3 na 0.2.9 («Finalmente acho que ficou tudo correcto») e mandou avançar com o plano e iniciar a implementação do MLib Web; o plano desta wave fica aprovado nesse mandato.\
**Alterações de código:** nenhumas — wave exclusivamente documental.\
**Testes:** não executados nesta wave; aceitação e testes ficam definidos para a Wave 5 e waves do servidor.\
**Seguimento:** Wave 5 iniciada com o scaffold/fundação `web/` em curso em [wave-5-impl.md](wave-5-impl.md).
