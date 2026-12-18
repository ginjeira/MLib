# Wave 5 — Implementação do MLib Web

**Estado:** em curso — **W5.0 Fundação Web concluída (17-12-2026)**; **W5.1a Auth/access foundation concluída (17-12-2026)**; **W5.1b onboarding implementada (17-12-2026)**; **W5.1 em validação (W5.1a/W5.1b implementadas; validação real servidor+Telegram/browser/owner pendente)**; **W5.2 Biblioteca implementada (18-12-2026) e em validação (Server W4 em validação; validação real do owner pendente)**; **W5.2b CloudSync + artwork implementado (18-12-2026) e em validação (validação real Android↔Web/sync/thumbnails do owner pendente)**; **W5.3 Player/mistura implementada (18-12-2026) e em validação (validação real browser/áudio/Chrome/Android/Safari/iPhone pendente; Server W5/true beat plan pendente)**; W5.4 próxima; W5.4–W5.5 pendentes; fecho da Wave 5 pendente\
**Data:** 17-12-2026 (actualizado 18-12-2026)\
**Wave mãe:** [WEB-WAVES.md](../WEB-WAVES.md)\
**Wave anterior:** [wave-4-plan.md](wave-4-plan.md) — fechada em 17-12-2026 (plano aprovado no mandato de avanço do owner)\
**Baseline MLib:** branch `main`, commit `4a11b8636c7a8e7681030ca52471d27c98492756` (17-12-2026; versão `0.2.9` publicada em 17-12-2026)\
**Baseline MCat-Player:** branch `main`, commit `3dab57b397fa08abbd587c087cc53f61a1db41ef` (congelado como referência funcional/visual)\
**Plano de entrada:** [wave-4-plan.md](wave-4-plan.md)\
**Alterações de código:** W5.0, W5.1a, W5.1b, W5.2, W5.2b e W5.3 implementadas em `web/` (scaffold/auth UI/wizard de onboarding/biblioteca/CloudSync+artwork/player Web Audio, fila e Media Session fora do Gradle), W2/W3/W4 do servidor em `server/` como dependência do Web (auth + onboarding + biblioteca + controlo CloudSync/artwork lazy) e alterações partilhadas em `shared/` (`CloudSync` com enabled/restore-only persistidos e erros tipados, `pendingCount`/retry/flood, `ensureArtwork`/coalescing/cache negativo de miniaturas); Server W5 não implementado; comportamento Android preservado (sync ativo por omissão) e sem alterações às fontes Web fora de `web/`.

## 1. Objectivo

Iniciar a construção do MLib Web conforme o plano aprovado na Wave 4, começando pela **W5.0 — Fundação Web** em `web/`, sem tocar nas fronteiras do Gradle nem duplicar domínio Kotlin em TypeScript.

O owner confirmou o fecho da Wave 3 na 0.2.9 e mandou avançar com o plano e iniciar a implementação do MLib Web; esta wave arranca em 17-12-2026 sobre o baseline 0.2.9 / `main` `4a11b86`. A W5.0 foi concluída em 17-12-2026 com evidência de instalação, typecheck, testes, build/PWA e smoke do proxy contra backend local. A **W5.1a Auth/access foundation** foi concluída em 17-12-2026 em conjunto com a W2 do servidor (em validação, dependência da W5.1a). A **W5.1b onboarding** foi implementada em 17-12-2026 em conjunto com o **Server W3** (também em validação): wizard Telegram/bot/destino/origens, restauro CloudSync opcional, indexação inicial, `403 setup_required` em biblioteca/stream e modelo de posse por perfil (D-067). A W5.1 fica em validação com W5.1a/W5.1b implementadas, sujeita a validação real do servidor+Telegram/browser/owner. A **W5.2 Biblioteca** foi implementada em 18-12-2026 em conjunto com o **Server W4** (em validação; secção 4) e fica em validação até à validação real do owner. A **W5.3 Player/mistura** foi implementada no Web em 18-12-2026 (secção 5) e fica em validação até à validação real do owner em browser/áudio/Chrome/Android/Safari/iPhone, com o Server W5/true beat plan ainda pendente; a lacuna de **CloudSync entre dispositivos** e de artwork Telegram foi coberta pela **W5.2b/CloudSync + artwork** implementada em 18-12-2026 (secção 5b), também em validação até à validação real do owner; W5.4–W5.5 continuam pendentes e o fecho da Wave 5 não é declarado.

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

A W5.1 foi dividida em **W5.1a** (concluída, secção 3) e **W5.1b** (implementada em 17-12-2026, secção 3). A W5.1 está `em validação` (W5.1a/W5.1b implementadas; validação real servidor+Telegram/browser/owner pendente). A **W5.2 — Biblioteca** foi implementada em 18-12-2026 em conjunto com o **Server W4** (também `em validação`; secção 4) e fica `em validação` até à validação real do owner. A **W5.3 — Player/mistura** foi implementada no Web em 18-12-2026 (secção 5) e fica `em validação` até à validação real do owner (browser/áudio/Chrome/Android/Safari/iPhone), com Server W5/true beat plan pendente; a **W5.4 — PWA/offline** é a próxima slice. As restantes slices — PWA/offline alargado e SmartMix/rádio/podcasts/metadados/aquisição — ficam pendentes para W5.4–W5.5. O fecho da Wave 5 não é declarado.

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

## 4. W5.2 — Biblioteca implementada (18-12-2026, em validação)

**Âmbito implementado (Web + Server W4):**

- **Início (`HomePage`):** overview do perfil (`GET /api/library/overview`) com contagens de faixas/favoritas/playlists/álbuns/artistas/fontes, faixas recentes, playlists, álbuns e fontes em ordem do servidor, links para os separadores e estados de loading/erro/vazio.
- **Biblioteca (`LibraryPage`):** separadores **Faixas, Favoritas, Playlists, Álbuns, Artistas, Fontes**; paginação server-side, ordenação/direção por separador, procura com debounce, filtros por fonte/offline/favoritas, parâmetros sincronizados com a URL e preservação da ordem devolvida pelo servidor (sem reordenação em TS).
- **Procurar (`SearchPage`):** pesquisa agrupada por faixas/álbuns/artistas/playlists (`GET /api/library/search`), URL `q` sincronizado, debounce/submit, cancelamento de pedidos obsoletos e estados vazios/erro.
- **Playlist (`PlaylistDetailPage`):** cabeçalho com capa/metadados/mix, faixas paginadas na ordem de associação, criar/editar/eliminar com confirmação, adicionar faixas com pesquisa/fonte/paginação, remover faixa/seleção, reordenar via `PUT .../order`, favoritas e URL de capa https/data URI base64 (upload de ficheiro pequeno convertido para data URL base64 no browser).
- **Álbum (`AlbumDetailPage`) e Artista (`ArtistDetailPage`):** detalhe com artwork, contagens, álbuns/faixas paginadas, favoritas, adicionar a playlist, ligações de artista/álbum e edição de metadados de álbum (`PATCH /api/library/albums/{id}`).
- **Fontes (`LibrarySourcesPanel`/`SourceList`):** lista determinística com tipo, contagem, indexação parcial/total e ligação de reconfiguração.
- **Favoritas idempotentes:** `PUT /api/library/tracks/{id}/favorite` com atualização otimista e rollback em erro; o servidor não reescreve quando o estado já coincide.
- **Artwork e falhas:** `Artwork` com lazy loading/alt, fallback MLib em URL inválida (`http://`, esquemas inseguros) ou `onError`, aceitando `/api/library/artwork/*`, `https://` e `data:image/...`; obras remotas diretas e endpoint autorizado confinado ao perfil.
- **PT-PT/EN e acessibilidade:** traduções completas, `aria-sort`, tablist com teclado, labels, `aria-pressed` nas favoritas, diálogos acessíveis, estados `role=status/alert`, foco e botões desativados durante operações.
- **Sem segredos/domínio duplicado:** cookie same-origin e CSRF apenas em memória (sem tokens/dados de biblioteca em storage); ordenação/filtragem/paginação/procura são do servidor Kotlin; o cliente apenas transporta parâmetros e preserva a ordem.

**Contrato API consumido (`web/src/api/types.ts`/`client.ts`):**

- `GET /api/library/overview`, `GET /api/library/tracks`, `GET /api/library/tracks/{id}`, `PUT /api/library/tracks/{id}/favorite`;
- `GET/POST /api/library/playlists`, `GET/PATCH/DELETE /api/library/playlists/{id}`, `POST/DELETE /api/library/playlists/{id}/tracks`, `PUT /api/library/playlists/{id}/order`;
- `GET /api/library/albums`, `GET/PATCH /api/library/albums/{id}`, `GET /api/library/artists`, `GET /api/library/artists/{id}`;
- `GET /api/library/sources`, `GET /api/library/search`, `GET /api/library/artwork/{kind}/{id}`.
- Envelopes de erro `{"error":{"code","message","field"?}}` com `ApiError` (`status`, `code`, `field`, `retryAfter`); `401` estruturado em `/api/library/*` e `Cache-Control: no-store`; escritas exigem sessão+CSRF e perfil `ready` (`403 setup_required` caso contrário).

**Evidência de validação (18-12-2026):**

- **Web:** `npm run typecheck` passou; `npm test -- --run` passou **16 ficheiros / 131 testes, 0 falhas**; `npm run build` passou (Vite/PWA com manifest e service worker).
- **Servidor:** `:server:test` (re-execução forçada) passou **15 suites / 108 testes, 0 falhas** (`ServerLibraryTest`, `LibraryApiTest` incluídos; contrato HTTP live com duas sessões/perfis, cookie/CSRF, gate `setup_required`, 404 cruzado, persistência real após reinício e artwork confinado).
- **Desktop:** `:desktop:test` passou **121 suites / 1674 testes, 0 falhas** (inalterado).
- **Alinhamento de contrato:** 401 estruturado em `/api/library/*`; limite de `coverUrl` alinhado em **40 000 caracteres** no servidor e no Web (o Web usava 40×1024); `data:image` limitado a base64 em ambos; DTOs/query params/ordenação preservados; sem divergências residuais conhecidas de forma.
- **CT/deploy:** `:server:installDist` reconstruído e servidor CT de teste reiniciado via `/root/mlib-e2e/stop-test.sh`/`start-test.sh` preservando `/root/mlib-e2e`; `/healthz` direto e via proxy Vite `/healthz` responderam `{"status":"ok"}`; index Web servido em `:5173`; `GET /api/library/overview` anónimo devolveu `401` com envelope estruturado e `Cache-Control: no-store`; ficheiros do perfil 1 em `/root/mlib-e2e/profiles/1/*` mantiveram os hashes (dados live não mutados; `server.db` apenas checkpoint WAL no arranque).
- **Estado:** **W5.2 implementada em 18-12-2026 e `em validação`**, pendente da validação real do owner (perfil `ready` real no browser/CT, dados reais, 1 000+ faixas e persistência de favoritas/capas). **Próxima slice: W5.3 — Player/mistura.**

**Limitações conhecidas (Server W4/W5.2, registadas para o fecho):**

- **Metadados em branco de álbum:** `Library.updateAlbumMetadata` preserva `year`/`genre`/`coverUrl` quando recebe string vazia (SQL `CASE WHEN ?='' THEN campo ELSE ? END`); limpar esses campos no formulário não apaga o valor existente (semântica partilhada com Android/desktop).
- **Data URI apenas base64:** capas `data:image/...` suportadas apenas em base64 (`data:image/<tipo>;base64,...`) até 40 000 caracteres; não há endpoint de upload de capa em binário — só `coverUrl` https ou data URI base64.
- **Runtime não-real/ready:** se o runtime ativo não for `RealOnboardingRuntime`, a leitura da biblioteca devolve `503 runtime_unavailable` (proteção para adapters/fakes; em produção o `ProfileRuntimeManager` cria o runtime real).
- **Capas remotas:** `coverUrl` remoto `https://` é devolvido diretamente em `artworkUrl`, enquanto `/api/library/artwork/...` devolve `404` para arte remota (só serve data/local confinado); o Web rejeita `http://` e usa fallback em erro.
- **Capas locais/data existentes:** no formulário de edição, um `artworkUrl` do endpoint `/api/library/artwork/...` aparece como campo vazio e é preservado se não for alterado; limpar/substituir capas antigas exige introduzir novo URL/data URI.
- **Paginação na reordenação:** reordenar na página de playlist envia os IDs da página visível; o servidor faz merge com os restantes membros (aproximado em playlists com várias páginas).
- **Runtime único/global lock:** um único runtime ativo por processo e mutações serializadas; worker-por-perfil/deglobalização de `AppText`/`Knowledge`/TDLib fica para a **W7**.
- **Validação real pendente:** perfil real `ready`, browser/CT, dados reais e matriz manual de acesso cruzado; a W5.2 não é declarada fechada.

**Atualização 18-12-2026 — W5.2b:** a lacuna de artwork Telegram/CloudSync entre dispositivos registada nesta secção foi implementada na W5.2b (secção 5b), ainda em validação real do owner.

## 5. W5.3 — Player/mistura implementado (18-12-2026, em validação)

**Âmbito implementado (Web; Server W5 não implementado):**

- **Política/áudio (`web/src/audio/policy.ts`):** matemática MLib exacta em TypeScript — curvas equal-power e MIX, tabela de valores de crossfade permitidos, fallback manual de 8 s, teto de 12 s, clamp à duração restante em tempo de parede e avaliação de elegibilidade de cue/mistura; testes golden contra os vectores do núcleo Kotlin.
- **Dual-deck Web Audio (`web/src/audio/decks.ts`):** grafo de dois decks com `AudioContext` criado de forma preguiçosa, stream same-origin autenticado por cookie em `/api/stream/{id}`, ganhos por deck/master, reprodução/agendamento e fakes/injecção para testes; `decks`/`engine` são destruídos de forma limpa.
- **Motor (`web/src/audio/engine.ts`):** fila de runtime (play, next/prev, repeat off/all/one, shuffle, add-next/append, remover, saltar, limpar), estado de cue `PREPARING`/`READY`/`FAILED`/`STALLED`/`UNAVAILABLE` com timeout/retry/invalidação, **MIX-01/02** unificado em Next/`mixNow` mix-first com espera até 8 s, segundo toque como salto duro, cancelamento (pause/seek) e fallback por timeout/erro, crossfade automático com curva equal-power ou MIX (quando mixEnabled) e handoff por tempo de parede mesmo em background, **MIX-04** `playlist mixEnabled` com blend atómico para nova fila, Media Session básico (metadata, acções play/pause/next/prev/seek e limpeza) e preferências por perfil em `localStorage` (`mlib.player.<profileId>`: volume, muted, crossfadeSeconds, repeat, shuffle; sem segredos).
- **UI (`PlayerProvider`/`usePlayer`, `MiniPlayer`, `PlayerPanel`, `QueuePanel`, `PlayerProgress`, `PlayerVolume`, `PlayerMixButton`):** provider ligado ao perfil autenticado com destruição no logout/unmount; mini-player activo com progresso/seek, play/pause, prev/next, mix/cue pendente/finish, mute/volume, repeat/shuffle e acesso a fila/player completo; painel de player com cue/transição/fila; fila com jump/remove/clear; botões de reprodução em Biblioteca (Faixas/Favoritas/Playlists), Álbum, Artista, Procurar e Início (recentes); linhas de faixa com Play/indicador actual/Adicionar à fila/Reproduzir a seguir; cabeçalho de playlist com Play respeitando `mixEnabled`/blend; Definições → Reprodução com selector de crossfade (0 off/fallback 8 s/teto 12 s) e volume/mute; PT-PT/EN, acessibilidade e CSS responsivo.
- **Sem alterações de servidor:** o stream usa o endpoint existente `/api/stream/{id}` com cookie same-origin; não foi implementado Server W5 nem true beat plan/match de batida — a mistura MIX/automática é adaptativa por tempo (timed adaptive MIX).

**Evidência de validação (18-12-2026):**

- **Web:** `npm run typecheck` passou; `npm test -- --run` passou **22 ficheiros / 211 testes, 0 falhas** (188 existentes + 23 novos); `npm run build` passou (Vite/PWA com manifest e service worker; aviso de chunk >500 kB mantido).
- **CT/smoke:** servidor inalterado; Web servida pelo Vite automático; `GET http://127.0.0.1:8080/healthz` devolveu `200 {"status":"ok"}`, o proxy Vite `GET http://127.0.0.1:5173/healthz` devolveu `200 {"status":"ok"}` e `HEAD http://127.0.0.1:5173/` devolveu `200` com HTML; dados de perfil em `/root/mlib-e2e` não foram tocados.
- **Estado:** **W5.3 implementada em 18-12-2026 e `em validação`**; validação real em browser/áudio (Chrome, Android, Safari, iPhone), autoplay/AudioContext e Media Session real pendente; Server W5/true beat plan pendente; sincronização CloudSync entre dispositivos ainda em falta. **Próxima slice: W5.4 — PWA/offline.**

**Limitações conhecidas (W5.3):**

- **Sem true beat match:** o servidor W5/plano de batida verdadeiro não existe; o MIX e o crossfade automático usam curvas e temporização adaptativa por tempo (timed adaptive MIX), não alinhamento de BPM/batida.
- **Preferências locais por perfil:** guardadas só em `localStorage` do browser (`mlib.player.<profileId>`); sem sincronização entre dispositivos/perfis.
- **Fila apenas em memória:** a fila de runtime não persiste entre recargas/fechos do browser.
- **Áudio/autoplay/iOS não validados em real:** `AudioContext` preguiçoso, bloqueio de autoplay (`autoplay_blocked`), reprodução em background/lock screen, Safari/iPhone e Media Session básico carecem de validação real em dispositivo; comportamento pode variar por browser/OS.
- **Media Session básico:** apenas metadata e acções standard; sem integração nativa Android Auto/CarPlay (fora de âmbito Web).
- **CloudSync entre dispositivos:** a lacuna registada na W5.3 foi coberta pela **W5.2b/CloudSync + artwork** (18-12-2026, secção 5b): a sincronização entre dispositivos e o artwork Telegram lazy estão implementados e em validação real do owner; a fila/preferências locais do player continuam locais por desenho.

## 5b. W5.2b/CloudSync + artwork — implementado (18-12-2026, em validação)

**Âmbito implementado (Shared + Server + Web):**

- **Artwork Telegram lazy:** `SpotygramApp.ensureArtwork` com single-flight por faixa, coalescing por miniatura, cache negativo `NoThumbnail` com TTL e reconciliação de conclusão após timeout/erro; `RealOnboardingRuntime.prepareTrackArtwork` com semáforo de 2 descargas, timeout de 8 s, path confinado ao perfil e `supportsTelegramArtwork`; DTOs de faixas/playlists/álbuns/artistas devolvem URL `/api/library/artwork/...` para Telegram elegível sem arte, e o endpoint faz preparação lazy apenas em `GET` com lease de runtime (`withRuntimeLease`), `HEAD` apenas fast path; o Web mostra o artwork automaticamente através do URL existente, sem lógica de domínio em TypeScript.
- **CloudSync entre dispositivos:** `CloudSync` partilha o estado persistido `enabled`/`restore-only` (preferências, omissão `enabled=true` preserva Android), criação/importação estrita com erros tipados (`SyncKeyConflictException`/`SyncInvalidRecoveryCodeException`), `pendingCount()`, retry/backoff e flood deadline; `restoreOnly` desativa o outbound de forma persistida e `enable` limpa restore-only; `LibrarySync.pendingCount` inclui edições `account=0`.
- **Servidor:** endpoints `GET /api/library/cloud-sync/status` (`GET/HEAD`, sessão com gate setup ou Bearer read-only, `no-store`, fallback sem criar runtime e contagem pending somente de leitura), `POST /api/library/cloud-sync/recovery-code` (`201`, código devolvido apenas uma vez), `POST /api/library/cloud-sync/import` (normaliza/valida, `400 invalid_recovery_code`/`409 recovery_key_conflict`, nunca ecoa o código), `POST /api/library/cloud-sync/enable` (`409 sync_key_required`/`telegram_required`, limpa restore-only), `POST /api/library/cloud-sync/retry` (`409 sync_disabled`, `429 flood_wait`/`rate_limited` com `Retry-After`) e `POST /api/onboarding/cloud-sync/enable` (onboarding restore-only/desativado + enable com estado `enabled`); erros/status sanitizados sem paths/segredos/códigos, CSRF/auth/gate de setup/isolamento entre perfis preservados.
- **Web:** painel **CloudSync** em Definições (estado/fase/última sincronização/pending/chave, criar código com confirmação e aviso de uso único, copiar/fechar limpando o código, importar código Android, ativar, retry com contagem `Retry-After`, polling até estado terminal, avisos restore-only/desativado, limpeza de erros e refresh `mlib:library-changed` quando a biblioteca muda); onboarding com aviso restore-only/desativado e botão **Ativar sincronização** com polling; normalização aditiva de `cloudsync` (inclui estado `enabled` do onboarding) e mapeamento PT-PT/EN de erros seguros do servidor; cliente API sem métodos duplicados.
- **Android:** comportamento preservado (CloudSync ativo por omissão; `createRecoveryCode` existente idempotente mantém-se).

**Evidência de validação (18-12-2026):**

- **Servidor:** `JAVA_HOME=/opt/jdk ./gradlew :server:test --offline --console=plain` passou **17 ficheiros / 131 testes, 0 falhas** (inclui `CloudSyncApiTest`, `CloudSyncLifecycleTest`, os testes de artwork em `LibraryApiTest`/`OnboardingAdapterTest` e os testes de lease em `ProfileRuntimeManagerTest`).
- **Desktop:** `JAVA_HOME=/opt/jdk ./gradlew :desktop:test --offline --console=plain` passou **122 ficheiros / 1680 testes, 0 falhas** (execução forçada após um timeout intermitente conhecido de `MixInteractionQueueTest`; `ArtworkResolutionTest` incluído).
- **Web:** `npm run typecheck` passou; `npm test -- --run` passou **25 ficheiros / 232 testes, 0 falhas**; `npm run build` passou (Vite/PWA; aviso de chunk >500 kB mantido).
- **Android:** `:app:compileDebugKotlin` passou com o comando indicado (`-x :app:verifyNativeLicenses -x :app:generateOssNotice`, offline); `:app:lintDebug` passou com `--dependency-verification=lenient`; no comando exato sem lenient o `lintAnalyzeDebug` falha apenas na verificação offline dos artefactos de lint (`lint-32.1.1`/`groovy`/`uast` não fixados no metadata, limitação pré-existente; sem falha de licenças nativas por `-x`).
- **CT/deploy:** `:server:installDist` reconstruído; servidor de teste reiniciado via `/root/mlib-e2e/stop-test.sh`/`start-test.sh` preservando `/root/mlib-e2e`; `/healthz` direto e via proxy Vite `200`, index Web `200`, `GET /api/library/cloud-sync/status` anónimo `401` com `Cache-Control: no-store`; dados do perfil 1 preservados (`library.db`, `library.db-wal`, preferências e chaves com hashes inalterados; `library.db-shm` é índice WAL transitório atualizado pela leitura read-only do `pendingCount`); owner ainda não importou o código de recuperação (`keyConfigured=false`, fase `key_required`), pelo que o artwork Telegram populará lazy quando pedido.
- **Alinhamentos corrigidos:** normalização Web do estado `enabled` do onboarding + aviso próprio; mapeamento Web das mensagens seguras de erro do status (servidor devolve mensagem sanitizada, não código); remoção de métodos duplicados no cliente Web; `retry` do servidor valida o modo persistido desativado antes de invocar o runtime; `error` de status apenas em fase `error`.
- **Estado:** **W5.2b implementado em 18-12-2026 e `em validação`**, pendente da validação real do owner (sincronização real Android↔Web com código de recuperação, criação/importação/ativação/retry e descarregamento de miniaturas Telegram reais). **Próxima slice: W5.4 — PWA/offline.**

**Limitações conhecidas (W5.2b):**

- **Runtime único:** um só runtime ativo por processo; trocar de perfil fecha o runtime e o sync pára, retomando/flush na próxima abertura do perfil (sem worker paralelo por perfil; W7).
- **Testes de ciclo de vida com TDLib fake:** `CloudSyncLifecycleTest`/`CloudSyncRestoreTest` usam `FakeTdClient`; a validação real Telegram/TDLib e Android↔Web continua pendente.
- **Código de recuperação:** só é mostrado uma vez na criação; não existe endpoint para revelar/exportar novamente a chave existente (importação aceita o mesmo código de forma idempotente; conflito devolve `409`).
- **Artwork lazy, não eager:** os DTOs anunciam o URL e a descarga só ocorre no `GET` do artwork; não há prefetch/background de miniaturas.
- **`HEAD` apenas fast path:** `HEAD /api/library/artwork/...` devolve `404` enquanto a arte não estiver em cache e nunca dispara descarga Telegram.

## 6. Slices planeadas

| Slice | Âmbito | Estado |
| --- | --- | --- |
| **W5.0 — Fundação Web** | `web/` React/Vite/TS/PWA shell, identidade MLib responsiva, PT-PT/EN, tema, cliente API + smoke version/health, rotas placeholder, componentes acessíveis, Vitest, lockfile npm, job CI web, notice clean-room. | **concluída** (17-12-2026; evidência na secção 2) |
| **W5.1 — Auth/onboarding** | **W5.1a (concluída):** login/TOTP, bootstrap admin, convite, sessão/CSRF em memória, guards, onboarding status, admin, conta/logout. **W5.1b (implementada em 17-12-2026):** wizard Telegram/bot/destino/origens/QR, restauro CloudSync opcional, indexação em background, gate `setup_required`, Server W3 (D-067). | **em validação (W5.1a/W5.1b implementadas; validação real servidor+Telegram/browser/owner pendente)** |
| **W5.2 — Biblioteca** | Início, Biblioteca, Procurar, faixas, favoritas, playlists, álbuns, artistas, fontes, paginação/ordenação, procura/filtros, artwork autorizado; Server W4 (`/api/library/*`). | **implementada (18-12-2026) — em validação (depende do Server W4 em validação; validação real do owner pendente; evidência na secção 4)** |
| **W5.2b — CloudSync + artwork** | Controlo CloudSync entre dispositivos e artwork Telegram lazy: `CloudSync` enabled/restore-only persistidos, erros tipados, pending/retry/flood; endpoints server status/create/import/enable/retry + onboarding enable; artwork lazy partilhado/servidor e DTO URLs; painel CloudSync/onboarding no Web. | **implementada (18-12-2026) — em validação (validação real Android↔Web/sync/thumbnails do owner pendente; evidência na secção 5b)** |
| **W5.3 — Player/mistura** | Web Audio dual-deck, fila de runtime, player fixo, progresso/seek, cue state, MIX-01/MIX-02/MIX-04, Media Session básico, preferências, stream autorizado por cookie; sem Server W5/true beat plan. | **implementada (18-12-2026) — em validação (validação real browser/áudio/Chrome/Android/Safari/iPhone e Server W5/true beat plan pendentes; evidência na secção 5)** |
| **W5.4 — PWA/offline** | Service Worker shell-only, manifest/ícones/screenshots MLib, instalação/guia iOS, IndexedDB por perfil com quota/TTL/eviction/limpeza. | pendente (próxima; base shell-only entregue em W5.0; depende de W5.1/W5.3) |
| **W5.5 — SmartMix/rádio/podcasts/metadados/aquisição** | SmartMix/mood via domínio Kotlin, rádio, podcasts, metadados/conhecimento, aquisição/jobs/SSE. | pendente (depende do servidor W4/W5/W6 e W5.2/W5.3) |

## 7. Checklist desta entrada

- [x] **W5.0 — Fundação Web concluída (17-12-2026)**: React 19 + Vite 8 + TypeScript strict + `react-router-dom` + `lucide-react` + `vite-plugin-pwa`, shell responsivo com identidade MLib, PT-PT/EN, tema, cliente API com smoke `/api/version` e `/healthz` verificado contra backend local, rotas placeholder, componentes acessíveis, Vitest + Testing Library (6 ficheiros / 30 testes), `npm run typecheck` e `npm run build` passaram, `package-lock.json`/Node 24 com `npm ci` de 416 packages, SW shell-only sem cache de `/api` e `/healthz`, job CI web Node 24 com actions fixadas por SHA, `.gitignore`/`docs/build.md`/`web/README.md`/`web/NOTICE`, ícones/marca MLib originais sem referências MCat/AI Studio e sem alterações Gradle.
- [x] **W5.1a — auth/access foundation concluída (17-12-2026)**: login/TOTP, bootstrap admin com secret/URI TOTP de uso único, convite, cliente de sessão/cookie/CSRF em memória sem segredos em storage, guards de rota, onboarding status `pending_telegram` sem credenciais Telegram no browser, admin (lista/criar listener/desativar/ativar/revogar sessões), conta/definições/logout, PT-PT/EN e acessibilidade; 8 ficheiros / 56 testes, `npm run typecheck` e `npm run build` passaram; servidor W2 em validação com 66 testes/0 falhas incl. contrato HTTP live, desktop 1674 inalterado; evidência em [server/wave-2-closure.md](../server/wave-2-closure.md).
- [x] **W5.1b — onboarding implementada (17-12-2026)**: wizard Telegram (telefone/código/reenvio/2FA/QR/polling/cancelar)/bot (check/start)/destino (chats/`canPost`)/CloudSync opcional (restaurar ou saltar; código nunca guardado)/origens (pesquisa/multi-seleção)/progresso de indexação/resumo `ready` com `AuthProvider.refresh()`; cliente/tipos para todos os endpoints `/api/onboarding/*`; mapeamento de erros flood/429/estado; PT-PT/EN e acessibilidade; `qrcode` 1.5.4 MIT em NOTICE/README; sem segredos em storage. **Validação:** Web 9 ficheiros / **82 testes, 0 falhas**, typecheck/build verdes; servidor W3 **12 suites / 87 testes, 0 falhas** incl. contrato HTTP live com cookie+CSRF/isolamento; desktop **121 suites / 1674 testes, 0 falhas**; compile/lint Android locais. Server W3 e W5.1 `em validação` (validação real TDLib/Telegram/browser/owner pendente).
- [x] **W5.2 — biblioteca implementada (18-12-2026, em validação)**: Home/Library/Search/Playlist/Album/Artist/Sources/Favorites, paginação/ordenação/filtros, favoritas idempotentes, CRUD/itens/ordem/cover URL de playlists, detalhes de álbum/artista, artwork/estados de falha, PT-PT/EN e acessibilidade; **Web 16 ficheiros / 131 testes, 0 falhas**, `npm run typecheck` e `npm run build` passaram; **servidor W4 15 suites / 108 testes, 0 falhas**, desktop 121/1674; CT reimplantado com smoke `/healthz`/proxy/401 anónimo no-store e dados live preservados; 401 estruturado e limite/base64 de capa alinhados; evidência em [server/wave-4-closure.md](../server/wave-4-closure.md). **W5.2/Server W4 `em validação`** (validação real do owner pendente; limitações na secção 4).
- [x] **W5.3 — player/mistura implementada (18-12-2026, em validação)**: política/curvas MLib (`policy.ts`), dual-deck Web Audio com stream por cookie e fakes (`decks.ts`), motor (`engine.ts`) com fila de runtime, cue PREPARING/READY/FAILED/STALLED/UNAVAILABLE, MIX-01/02 mix-first com espera 8 s/segundo toque/salto duro/fallback, crossfade automático equal/MIX e handoff por tempo de parede, MIX-04 blend atómico de playlist, Media Session básico e preferências por perfil sem segredos; UI integrada (MiniPlayer/PlayerPanel/QueuePanel/botões de biblioteca/Definições, PT-PT/EN/acessibilidade/CSS). **Evidência:** `npm run typecheck` passou; `npm test -- --run` **22 ficheiros / 211 testes, 0 falhas** (188 existentes + 23 novos); `npm run build` passou; CT inalterado com `/healthz` direto e via proxy Vite `200` e index Web `200` sem tocar dados de perfil; limitações: sem true beat match (timed adaptive MIX), prefs locais, fila em memória, validação real browser/áudio/iOS pendente, CloudSync entre dispositivos em falta, Server W5 não implementado. **W5.3 `em validação`**.
- [x] **W5.2b — CloudSync + artwork implementado (18-12-2026, em validação)**: artwork Telegram lazy (`ensureArtwork`/coalescing/cache negativo; runtime lease/semáforo/timeout/path confinado; DTO URLs e `GET` lazy com `HEAD` fast path; Web automático); CloudSync cross-device (`enabled`/`restore-only` persistidos, criação/importação estrita com erros tipados, `pendingCount`/retry/flood; endpoints server status/create/import/enable/retry + onboarding restore-only desativado + enable + erros seguros/fallback inativo; painel CloudSync em Definições/onboarding Web; Android preservado). **Evidência:** servidor **17 ficheiros / 131 testes**, desktop **122/1680**, Web **25/232** + typecheck/build, Android compile; CT reimplantado preservando dados; **validação real Android↔Web/sync/thumbnails do owner pendente**; limitações: runtime único, testes TDLib fake, código só mostrado uma vez, artwork lazy, `HEAD` fast path apenas. Lacuna CloudSync das limitações anteriores W5.2/W5.3 coberta. **W5.2b `em validação`**.
- [ ] **W5.4 — PWA/offline** *(pendente; próxima)*: SW shell-only alargado, IndexedDB por perfil, quota/TTL/eviction/limpeza, instalação/guia iOS.
- [ ] **W5.5 — SmartMix/rádio/podcasts/metadados/aquisição** *(pendente)*: sem reimplementação de domínio em TypeScript.
- [ ] **Documentação e registo de fecho** *(pendente)*: evidência W5.0, W5.1a, W5.1b, W5.2, W5.2b e W5.3 registada; faltam evidência das restantes slices, validação real e fecho da Wave 5.

## 8. Critérios de fecho da Wave 5 (pendentes)

A Wave 5 só pode ser declarada `fechada` quando:

- [ ] todas as slices W5.0–W5.5 previstas para o âmbito acordado estiverem concluídas e verificadas (ou o âmbito for explicitamente redefinido pelo owner);
- [ ] `npm ci`, build, lint/typecheck e testes Vitest verdes em CI, e testes Playwright/contrato/golden conforme a fase;
- [ ] critérios de aceitação globais da Wave 4 (§9 de [wave-4-plan.md](wave-4-plan.md)) cumpridos com evidência;
- [ ] validação manual em Chrome, Android, Safari e iPhone registada (PWA/instalação, áudio em background/lock screen, Media Session, offline/limpeza, segurança);
- [ ] identidade MLib clean-room e notices/licenças verificados;
- [ ] evidência (comandos, resultados, commits/baselines, CI) registada neste documento e em [WEB-WAVES.md](../WEB-WAVES.md);
- [ ] validação do owner no ambiente aplicável.

**Estado actual:** Wave 5 **em curso**; **W5.0 Fundação Web concluída em 17-12-2026**; **W5.1a Auth/access foundation concluída em 17-12-2026**; **W5.1b onboarding implementada em 17-12-2026**; **W5.1 em validação (W5.1a/W5.1b implementadas; validação real servidor+Telegram/browser/owner pendente)**; **W5.2 Biblioteca implementada em 18-12-2026 em conjunto com o Server W4 — `em validação` (validação real do owner pendente)**; **W5.2b CloudSync + artwork implementado em 18-12-2026 — `em validação` (validação real Android↔Web/sync/thumbnails do owner pendente)**; **W5.3 Player/mistura implementada em 18-12-2026 — `em validação` (validação real browser/áudio/Chrome/Android/Safari/iPhone pendente; Server W5/true beat plan pendente)**. **Próxima slice: W5.4 — PWA/offline.** W5.4–W5.5 pendentes; fecho da Wave 5 ainda não declarado.
