# Wave 4 — Biblioteca e procura

**Estado:** `em validação` (18-12-2026; adenda 19-12-2026)
**Regra:** só passa a `fechada` depois da validação do owner no ambiente real (perfil `ready` real, browser/Web no CT e dados reais).
**Release Android associada:** **0.2.12 publicada em 19-12-2026** (versionCode 2012; code commit `e0225154c8aed44c57dbf9c944c2548605b34ed2`; tag `v0.2.12` annotated object `763d99bed59161743a3d98e476dcce75c5a48dc5` -> release commit `43fb6a025df5184b59932a28a9fd72f718dade81`; release run 50496645018; https://github.com/ginjeira/MLib/releases/tag/v0.2.12, published 2026-12-19T14:11:31Z); **0.2.11 publicada em 18-12-2026** (versionCode 2011; code commit `7ab1158`; tag `v0.2.11` annotated object `b140f7bf7d00cc0af2161d126e567809fabbbe23` -> release commit `bce4a31a64e6831444310c0e00c6ba6652aa3b50`; release run 50333614940; https://github.com/ginjeira/MLib/releases/tag/v0.2.11, published 2026-12-18T16:11:02Z); **0.2.10 publicada em 18-12-2026** (https://github.com/ginjeira/MLib/releases/tag/v0.2.10); W4 permanece `em validação` e a validação real do owner/Android 0.2.12 continua pendente.
**Dependência:** implementada em 18-12-2026 em conjunto com a **W5.2** do MLib Web.

## Objetivo e âmbito entregue

Navegar a biblioteca de cada perfil na web, com contrato v1 estável e sem duplicar regras de domínio em TypeScript:

- **Início/overview:** perfil, contagens (`tracks`, `favorites`, `playlists`, `albums`, `artists`, `sources`), faixas recentes (24), playlists/álbuns (12) e fontes.
- **Faixas:** paginação (`limit`/`offset`, omissão 50, máximo 200), ordenação (`date`, `title`, `artist`, `album`, `duration`, `year`, `source`; `order=asc|desc`, omissão `date desc`), procura por título/artista/álbum (`q`) e filtros por fonte (`source`, id opaco base64url), favoritas (`favorite`), offline (`offline`), álbum (`album`) e artista (`artist`, nome normalizado ou id opaco). O servidor usa `LibrarySort` (mesma ordenação do domínio Kotlin) e devolve `items`, `total`, `limit`, `offset`, `nextCursor`.
- **Favoritas:** `PUT /api/library/tracks/{id}/favorite` idempotente (`liked` booleano obrigatório); repetir o mesmo estado não reescreve a biblioteca; persiste em `library.db` e sobrevive a reinício.
- **Playlists:** CRUD (`GET/POST /api/library/playlists`, `GET/PATCH/DELETE /api/library/playlists/{id}`), itens (`POST/DELETE /api/library/playlists/{id}/tracks`), ordem (`PUT /api/library/playlists/{id}/order` com merge determinístico dos restantes membros), `name` 1–80, `description` ≤512, `coverUrl` https/data URI base64 ≤40 000 caracteres, `mixEnabled`, validação de `trackIds` e preservação da ordem de associação no detalhe.
- **Álbuns:** lista/detalhe/paginação, ordenação (`title`, `artist`, `year`, `date`, `created`, `tracks`), procura e edição de metadados (`PATCH /api/library/albums/{id}`) com validação de `title`/`artist` não vazios e `coverUrl`.
- **Artistas:** lista/detalhe com ids opacos base64url, contagens, álbuns e faixas paginadas; detalhe preserva a ordem do catálogo Kotlin.
- **Fontes:** lista determinística de fontes `chat` e `profile` selecionadas, com contagem, `indexed`/`fullyIndexed` e ids opacos; sem interiores/segredos.
- **Procura:** `GET /api/library/search?q=&limit=` devolve grupos `tracks`, `albums`, `artists`, `playlists` (`items`+`total`), limite máximo 50 e teto de 20 itens por grupo; `q` vazia devolve grupos vazios.
- **Artwork:** `GET /api/library/artwork/{kind}/{id}` para `track`, `playlist` e `album`; serve data URIs base64 e ficheiros locais confinados ao `profileRoot` do perfil da sessão, com sniff de tipo, deteção de SVG/HEIC/AVIF, limite de 2 MiB e 404 uniforme para remotos/fora do perfil/inválidos.

## Endpoints

| Método e caminho | Finalidade |
| --- | --- |
| `GET /api/library/overview` | Perfil, contagens e fatias recentes/coleções/fontes (topo: 24/12/12). |
| `GET /api/library/tracks` | Lista paginada/ordenada/filtrada de faixas da biblioteca do perfil. |
| `GET /api/library/tracks/{id}` | Detalhe da faixa (`{track}`). |
| `DELETE /api/library/tracks` | Elimina faixas da biblioteca em lote (`{trackIds, deleteFromTelegram?}`; `deleteFromTelegram=false` por omissão; máximo 500 ids únicos). |
| `DELETE /api/library/tracks/{id}` | Elimina uma faixa da biblioteca (`{deleteFromTelegram?}`; `deleteFromTelegram=false` por omissão). |
| `PUT /api/library/tracks/{id}/favorite` | Marca/desmarca favorita de forma idempotente (`{trackId, liked}`). |
| `GET /api/library/playlists` | Lista paginada/ordenada/procurada de playlists. |
| `POST /api/library/playlists` | Cria playlist (201) com metadados e `trackIds` opcionais. |
| `GET /api/library/playlists/{id}` | Playlist + faixas paginadas na ordem de associação. |
| `PATCH /api/library/playlists/{id}` | Atualiza subconjunto `name`/`description`/`coverUrl`/`mixEnabled`. |
| `DELETE /api/library/playlists/{id}` | Elimina playlist (`{ok:true}`). |
| `POST /api/library/playlists/{id}/tracks` | Adiciona faixas (duplicados ignorados; validação antes de mutar). |
| `DELETE /api/library/playlists/{id}/tracks` | Remove faixas (corpo JSON `{trackIds}`). |
| `PUT /api/library/playlists/{id}/order` | Reordena membros existentes (merge com restantes). |
| `GET /api/library/albums` | Lista/detalhe de álbuns visíveis com paginação, ordenação e `q`. |
| `GET /api/library/albums/{id}` | Álbum + faixas paginadas na ordem do álbum. |
| `PATCH /api/library/albums/{id}` | Atualiza metadados (`title`, `artist`, `year`, `genre`, `coverUrl`). |
| `GET /api/library/artists` | Lista de artistas com contagens e artwork. |
| `GET /api/library/artists/{id}` | Artista + álbuns + faixas paginadas. |
| `GET /api/library/sources` | Fontes do perfil com estado de indexação. |
| `GET /api/library/search` | Procura agrupada em faixas/álbuns/artistas/playlists. |
| `GET /api/library/artwork/{kind}/{id}` | Artwork autorizado e confinado ao perfil (`GET`/`HEAD`). |

## Implementação

- `server/src/main/kotlin/app/spotygram/ServerLibrary.kt` — DTOs, validação, paginação/ordenação/filtros/procura, catálogo de artistas/fontes, resolução de artwork e `ServerLibraryAccess` (real/fake/read-only).
- `server/src/main/kotlin/app/spotygram/HttpApi.kt` — rotas `/api/library/*`, gates de leitura/escrita, locks de mutação por perfil, leitura JSON limitada a 64 KB, `no-store`, `HEAD`, `Allow` e erros estruturados.
- `server/src/main/kotlin/app/spotygram/ServerAuth.kt` — `profileName(profileId)` para o nome do perfil no Bearer legado W1.
- `web/src/api/types.ts` e `web/src/api/client.ts` — tipos e métodos do contrato `/api/library/*` (query strings codificadas, cookie same-origin, CSRF em escritas, `ApiError` com `field`/`Retry-After`).
- `web/src/routes/*` e `web/src/components/library/*` — Início, Biblioteca (separadores faixas/favoritas/playlists/álbuns/artistas/fontes), Procurar, Playlist, Álbum e Artista; paginação, ordenação, filtros, procura com debounce, CRUD de playlists, favoritas, add-to-playlist/add-tracks, artwork com fallback, estados de loading/erro/vazio, PT-PT/EN e acessibilidade.
- `web/src/utils/artwork.ts`, `web/src/utils/library.ts`, `web/src/hooks/useApiQuery.ts` — validação/normalização de artwork/capa, formatação e carregamento abortável.
- Testes: `ServerLibraryTest`, `LibraryApiTest` (servidor) e `library-api`, `library`, `library-ui`, `home`, `search`, `playlist-detail`, `album-artist-detail` (Web).

## Alinhamento de contrato (18-12-2026)

- **401 estruturado em `/api/library/*`:** leituras anónimas ou com cookie inválido passam a devolver o envelope `{"error":{"code":"unauthorized","message":"Authentication is required."}}` com `Cache-Control: no-store` e `WWW-Authenticate: Bearer`, alinhado com o envelope das novas APIs e com o cliente Web; as rotas legadas W1 (`/api/tracks`, `/api/stream`) mantêm o formato anterior.
- **Limite de capa alinhado:** o servidor limita `coverUrl` a 40 000 caracteres e o Web passou de 40×1024 (40 960) para **40 000**, aplicando o limite também a URLs `https://`.
- **Data URI alinhado ao decoder:** `coverUrl` aceita `https://` ou `data:image/<tipo>;base64,...` (base64 apenas) em ambos os lados, evitando guardar URIs que o endpoint de artwork não consegue servir.
- **Sem divergências de forma:** DTOs, paginação (`items`/`total`/`limit`/`offset`/`nextCursor`), grupos de procura, códigos de erro (`not_found`, `validation_error`, `setup_required`, `csrf_invalid`, `unauthenticated`/`unauthorized`, `method_not_allowed`, `payload_too_large`, `runtime_unavailable`) e parâmetros de query foram comparados com `web/src/api/types.ts`, `client.ts` e páginas de biblioteca; o Web preserva a ordem devolvida pelo servidor (sem reordenar em TS).
- **Artwork no Web:** aceita caminhos `/api/library/artwork/*`, `https://` e `data:image/...`, rejeitando `http://` e outros esquemas; `onError` degrada para o fallback MLib.

## Segurança, autenticação e isolamento

- **Leituras (`GET`/`HEAD`):** sessão por cookie com perfil derivado exclusivamente da sessão e gate `403 setup_required` antes de tocar no runtime/biblioteca; sem cookie, o Bearer W1 (stream token) mantém o mapeamento legado para o perfil 1. O parâmetro `profile_id`/`profileId` do cliente é ignorado.
- **Escritas (`PUT`/`POST`/`PATCH`/`DELETE`):** exigem sessão real, perfil `ready` e CSRF válido (`X-CSRF-Token`); Bearer-only devolve `401 unauthenticated`. Não há escrita sem `RealServerLibraryAccess`/runtime real.
- **Isolamento cruzado:** ids de faixas/playlists/álbuns/artistas/artwork de outro perfil devolvem `404 not_found`; o acesso à biblioteca é sempre resolvido no runtime do perfil da sessão.
- **Sem segredos/fugas:** DTOs não expõem `fileId`, `path`, chaves, ids internos de Telegram nem caminhos locais; artwork local só é servido se o ficheiro canónico estiver estritamente dentro do `profileRoot` (symlinks/traversal/oversize rejeitados), com `X-Content-Type-Options: nosniff`; HTTP usa envelopes genéricos e sem segredos.
- **Locks:** mutações por perfil são serializadas com um `Mutex` por `profileId`; o runtime é serializado pelo `ProfileRuntimeManager` (um runtime ativo por processo).
- **Sem CORS/CSP alterados:** contrato same-origin; o browser nunca recebe tokens Telegram/stream.

## Evidência de validação (18-12-2026)

| Comando / verificação | Resultado |
| --- | --- |
| `JAVA_HOME=/opt/jdk ./gradlew :server:test --offline --console=plain` (re-execução forçada) | **15 suites / 108 testes, 0 falhas** (`ServerLibraryTest`, `LibraryApiTest` incluídos). |
| `JAVA_HOME=/opt/jdk ./gradlew :desktop:test --offline --console=plain` | **121 suites / 1674 testes, 0 falhas**. |
| `npm run typecheck` em `web/` | Passou. |
| `npm test -- --run` em `web/` | **16 ficheiros / 131 testes, 0 falhas**. |
| `npm run build` em `web/` | Passou (build Vite/PWA com SW e manifest). |
| `JAVA_HOME=/opt/jdk ./gradlew :server:installDist --console=plain` | Passou; distribuição atualizada em `/root/.local/state/mlib/build/server/install/server`. |
| Reimplante CT | `/root/mlib-e2e/stop-test.sh` + `/root/mlib-e2e/start-test.sh`, preservando `/root/mlib-e2e`. |
| Smoke CT | `GET http://127.0.0.1:8080/healthz` → `{"status":"ok"}`; proxy `GET http://127.0.0.1:5173/healthz` → `{"status":"ok"}`; index Web servido em `:5173`; `GET /api/library/overview` anónimo → `401` com envelope estruturado e `Cache-Control: no-store`. |
| Dados live preservados | Hashes dos ficheiros de `/root/mlib-e2e/profiles/1/*` (biblioteca, preferências, Telegram/tdlib) inalterados antes/depois do smoke; `server.db` apenas sofreu checkpoint WAL no arranque, sem pedidos autenticados nem mutações. |

## Eliminação de faixas — 18-12-2026

Adenda à W4 (permanece `em validação`): eliminação explícita de faixas na biblioteca pelo servidor/Web, delegando na remoção partilhada.

- **Endpoints:** `DELETE /api/library/tracks` com corpo `{trackIds, deleteFromTelegram?}` e `DELETE /api/library/tracks/{id}` com corpo opcional `{deleteFromTelegram?}`; em ambos **`deleteFromTelegram` é omitido por omissão para `false`** (remover só da biblioteca/app, sem apagar mensagens Telegram).
- **Validação/limites:** `trackIds` obrigatório, array não vazio de strings não vazias, **deduplicado** preservando ordem, máximo **500** ids; `deleteFromTelegram` booleano quando presente; corpo JSON limitado a 64 KB e `Cache-Control: no-store`.
- **Segurança/isolamento:** escritas exigem sessão + perfil `ready` + CSRF (`authorizeLibraryWrite`), gate `setup_required`, isolamento entre perfis (ids de outro perfil/inexistentes devolvem `404`); adaptadores read-only/fakes sem callback de remoção devolvem `503 runtime_unavailable`; método não permitido mantém `Allow: GET, HEAD, DELETE`.
- **Semântica:** delega em `SpotygramApp.removeLibraryTracks`/`Library.removeLibraryBatch` com a mesma classificação/planeamento partilhado (biblioteca, importadas, cópias, só stream, áudio de perfil, Telegram) e tombstones; o resumo estruturado devolve contagens, `removedTrackIds` e listas `failed`/`skipped` com `trackIds`/`titles`/`reason`/`message`, permitindo falhas parciais sem abortar as restantes.
- **Web:** botão de eliminação individual e barra de seleção em lote com confirmação e checkbox Telegram desligada por omissão; falhas parciais mantêm-se selecionadas; motivos mapeados em PT-PT/EN.
- **Testes/evidência:** `:server:test` **139 testes, 0 falhas** (novos testes em `LibraryApiTest` cobrem gates/validação/deduplicação/cap, falha parcial e read-only 503, persistência real com tombstones e default `deleteFromTelegram=false`); desktop **1686**; Web **266** + typecheck/build; Android compile; `:server:installDist` e CT reiniciado preservando `/root/mlib-e2e`, com `DELETE /api/library/tracks` anónimo a devolver `401` estruturado (`unauthenticated`) e `Cache-Control: no-store`; hashes do perfil 1 inalterados. A validação real do owner permanece pendente (incluindo eliminação com `deleteFromTelegram=true` contra Telegram real); desmarcar favoritas em lote não tem ação separada. A release Android **0.2.10 foi publicada em 18-12-2026** (versionCode 2010; code commit `4109557`; tag `v0.2.10` annotated object `cf74a565d2efa902948fdb80e71c743607fe2f9b` -> release commit `d31d9e4baeb702a7f5f6d35495f0f333a015ba10`; release run 50324224004; https://github.com/ginjeira/MLib/releases/tag/v0.2.10) com CI release bem-sucedido; W4 continua `em validação`.

## Limitações conhecidas (aceites nesta wave)

- **Metadados em branco de álbum:** `Library.updateAlbumMetadata` (SQL `CASE WHEN ?='' THEN campo ELSE ? END`) preserva `year`/`genre`/`coverUrl` existentes quando recebe string vazia; no formulário Web, limpar esses campos não apaga o valor guardado (semântica partilhada com Android/desktop).
- **Data URI apenas base64:** capas em `data:image/` são suportadas apenas na forma `data:image/<tipo>;base64,...` (limite de 40 000 caracteres); não há upload binário nem endpoint de upload de capa — só `coverUrl` https ou data URI base64.
- **Runtime não-real/ready:** `RuntimeHttpState.withProfileLibrary` devolve `503 runtime_unavailable` se o runtime ativo não for `RealOnboardingRuntime` (proteção de adapters/fakes; em produção o `ProfileRuntimeManager` cria o runtime real).
- **Capas remotas:** um `coverUrl` remoto `https://` é devolvido diretamente no DTO (`artworkUrl`), enquanto `/api/library/artwork/...` devolve `404` para arte remota (o endpoint só serve data/local confinado); o Web rejeita `http://` e faz fallback em erro.
- **Capas locais/data existentes:** no formulário de edição, um `artworkUrl` que aponta para `/api/library/artwork/...` aparece como campo vazio (é preservado se não for alterado); limpar/substituir capas locais/data antigas exige introduzir um novo URL/data URI.
- **Paginação na reordenação:** os botões de ordem na página de playlist enviam os IDs da página visível; o servidor faz merge com os restantes membros, pelo que reordenar numa playlist com várias páginas é aproximado.
- **Runtime único/global lock:** apenas um runtime ativo por processo e mutações serializadas; concorrência worker-por-perfil/deglobalização de `AppText`/`Knowledge`/TDLib fica para a **W7**.
- **Validação real pendente do owner:** perfil `ready` real no CT/browser, dados reais de biblioteca (favoritas/capas/playlists/álbuns), 1 000+ faixas com paginação fluida e matriz de acesso cruzado manual continuam por validar; a wave permanece `em validação` e não é declarada fechada.
- **Eliminação (adenda 18-12-2026):** `deleteFromTelegram=true` depende do runtime/TDLib real e das permissões do Telegram; falhas remotas mantêm a faixa e não criam tombstone; não há ação separada de desmarcar favoritas em lote; a eliminação é irreversível e os tombstones sincronizam entre dispositivos.

## Seleção Web sempre visível, servidor reconstruído e backfill endurecido — 18-12-2026

Adenda à W4/W3 (ambas permanecem `em validação`): a biblioteca Web passa a expor seleção múltipla sem modo dedicado e o servidor é reconstruído com o backfill de coleções endurecido.

- **Web (`LibraryTracksPanel.tsx`/`global.css`):** removido o botão/estado de modo **Selecionar/Select**; as tabelas de **Músicas/Favoritas** mostram sempre checkboxes de linha e de **selecionar tudo** (indeterminado, seleção da página, contagem ao vivo, limpar), com ações em lote (**adicionar à playlist**, **adicionar à fila**, **tocar a seguir**, **eliminar**) condicionais à seleção; alvos de **48px** endurecidos em desktop/mobile (`min-width`/`min-height` e regra mobile para `.row-select-target`/`.select-all-target` e células de seleção); testes de biblioteca/acessibilidade atualizados (sem botão Selecionar).
- **Shared/Server rebuild:** `:server:installDist` reconstruído como `server-0.2.11.jar` com o backfill canónico endurecido (re-home account0, `sync_id` UUID de playlists legadas, reparo de metadados/Mix/ordem/membros, capas/Mix inválidos, descritores de faixas referenciadas, snapshot overlay/dedupe, tombstones preservados, sem churn); CT reiniciado via `/root/mlib-e2e/stop-test.sh`/`start-test.sh` preservando os dados. Endpoints/limites da W4 mantêm-se (`DELETE /api/library/tracks`/`/{id}`, default `deleteFromTelegram=false`, CSRF/setup/404/tombstones).
- **Diagnóstico CT (perfil de validação):** **8 playlists vivas materializadas**; as **5 playlists ausentes são tombstones apagados** (não devem reaparecer); **102 álbuns vivos sem metadados** de Android legado (mais 3 álbuns locais com metadados; 105 álbuns vivos) precisam de **Android 0.2.11 + sync** para convergir; tombstones de álbuns/playlists preservados.
- **Release 0.2.11 publicada (18-12-2026):** `build.gradle.kts` 0.2.11 (versionCode 2011), changelog 0.2.11 EN/PT primeiro, `RadioBrowserClient` `MLib/0.2.11`, README/docs com 0.2.11 pública, linha 0.2.11 em `docs/mlib/README.md` e checklist 0.2.11 em `DEVICE-VALIDATION.md`; publicada em 18-12-2026 (published 2026-12-18T16:11:02Z; code commit `7ab1158`; tag `v0.2.11` annotated object `b140f7bf7d00cc0af2161d126e567809fabbbe23` -> release commit `bce4a31a64e6831444310c0e00c6ba6652aa3b50`; release run 50333614940; https://github.com/ginjeira/MLib/releases/tag/v0.2.11; CI release succeeded; assets arm64 29,849,935 B, x86_64 32,082,249 B, attestation 11,367 B, spdx 6,054 B, SHA256SUMS 177 B, TOOLCHAIN 568 B). Android 0.2.11 necessário para os 102 álbuns legados/playlists legadas.
- **Evidência:** `:server:test --offline --rerun-tasks` **139 testes, 0 falhas**; desktop **1690** (flake pré-existente de `MixInteractionQueueTest` sob carga; re-execução limpa validada); Web **267** + typecheck/build; Android compile passed (lint apenas limitação pré-existente de metadata offline); CT smoke `/healthz` direto/proxy `200`, `/api/version` `0.2.11`, `LibraryTracksPanel.tsx` servido sem `selectionMode` e com `selectable`/`showSelectAll`, CSS com `.row-select-target` 48px; dados lógicos do perfil preservados (1765 faixas, 8 playlists, 3 álbuns, 3196 `sync_values`). **W4 permanece `em validação`**, com validação real do owner/Android 0.2.11/browser pendente.

## CloudSync hardening Android↔Web e publicação 0.2.12 — 19-12-2026

Adenda à W4/W3 (ambas permanecem `em validação`): o hardening partilhado do CloudSync para convergência Android↔Web (migração de álbuns legados não-UUID/journal/tombstones, migração de `sync_id`/journal de playlists, account/blank, `collectionDiagnostics`, reparos duráveis de snapshot com relógio fresco, teto data-URI 40k, lotes delta limitados <=1500/~768 KiB e retry que limpa erro/backoff) foi incluído na **0.2.12 publicada em 19-12-2026** (versionCode 2012; code commit `e0225154c8aed44c57dbf9c944c2548605b34ed2`; tag `v0.2.12` annotated object `763d99bed59161743a3d98e476dcce75c5a48dc5` -> release commit `43fb6a025df5184b59932a28a9fd72f718dade81`; release run 50496645018; https://github.com/ginjeira/MLib/releases/tag/v0.2.12, published 2026-12-19T14:11:31Z; CI release succeeded; assets arm64 29,866,319 B, x86_64 32,098,633 B, attestation 11,243 B, spdx 6,054 B, SHA256SUMS 177 B, TOOLCHAIN 568 B). Evidência: servidor **17 ficheiros / 140 testes, 0 falhas**; desktop **1700**, Web **272** + typecheck/build; CT `server-0.2.12.jar` com `/healthz` direto/proxy `200` e `/api/version` `0.2.12` preservando o perfil (1765 faixas, 8 playlists, 3 álbuns, 3196 `sync_values`); o Web continua **8 playlists / 3 álbuns** até uma sincronização com Android 0.2.12. Detalhe em [wave-3-closure.md](wave-3-closure.md). **W4 permanece `em validação`**, com validação real do owner/Android 0.2.12/browser pendente.
