# Wave 3 — Onboarding do utilizador

**Estado:** `em validação` (17-12-2026; adendas 18-12-2026 e 19-12-2026)
**Regra:** só passa a `fechada` depois da validação do owner no ambiente real (TDLib/Telegram reais + browser/dispositivo + servidor real).
**Release Android associada:** **0.2.12 publicada em 19-12-2026** (versionCode 2012; code commit `e0225154c8aed44c57dbf9c944c2548605b34ed2`; tag `v0.2.12` annotated object `763d99bed59161743a3d98e476dcce75c5a48dc5` -> release commit `43fb6a025df5184b59932a28a9fd72f718dade81`; release run 50496645018; https://github.com/ginjeira/MLib/releases/tag/v0.2.12, published 2026-12-19T14:11:31Z); **0.2.11 publicada em 18-12-2026** (versionCode 2011; code commit `7ab1158`; tag `v0.2.11` annotated object `b140f7bf7d00cc0af2161d126e567809fabbbe23` -> release commit `bce4a31a64e6831444310c0e00c6ba6652aa3b50`; release run 50333614940; https://github.com/ginjeira/MLib/releases/tag/v0.2.11, published 2026-12-18T16:11:02Z); **0.2.10 publicada em 18-12-2026** (https://github.com/ginjeira/MLib/releases/tag/v0.2.10); W3 permanece `em validação` e a validação real do owner/Android 0.2.12 continua pendente.
**Dependência:** implementada em 17-12-2026 em paralelo com a **W5.1b** do MLib Web; a decisão de posse de perfis está registada em **D-067** (`docs/mlib/DECISIONS.md`).

## Nota de processo

A W3 foi implementada em conjunto com a **W5.1b** do Web antes do fecho formal da W1 e da W2 (ambas permanecem `em validação`) e sem declaração de fecho da W3. Esta exceção pontual foi necessária porque o wizard de onboarding do Web (W5.1b) depende do contrato `/api/onboarding/*` da W3. Não altera o estado das restantes waves: W1 e W2 continuam em validação, a W3 fica em validação e a W4–W7 não foram iniciadas. A validação real continua pendente e o fecho da W3 não é declarado.

## Objetivo e âmbito entregue

Cada perfil liga a sua conta Telegram e fica operacional:

- **Posse por perfil (D-067):** diretórios por perfil `<data>/profiles/<id>/` (`library.db`, preferências, `telegram/`, `tdlib.key`, `sync.key`, `cache/`) e base de dados global de autenticação `<data>/server.db` (contas, sessões, perfis e metadados de onboarding). As colunas `profile_id` legadas ficam inertes/legacy e não constituem um modelo misto de posse. A migração legacy (`ServerDataMigrator`) copia a biblioteca e ficheiros auxiliares do perfil 1 e as linhas de autenticação para `server.db` de forma idempotente, preservando os dados legados e deixando os ficheiros legacy no lugar para rollback.
- **`ProfileRuntimeManager`:** runtimes por perfil carregados de forma preguiçosa, com serialização de **um único runtime ativo por processo** (mutex global + mutex por perfil). Trocar de perfil fecha primeiro o runtime/TDLib ativo e só depois abre os diretórios do perfil seguinte. Motivo: os singletons `AppText`/`Knowledge` e o loop global de receção TDLib continuam process-wide; a concorrência worker-por-perfil/deglobalização fica para a W7.
- **Adapter real de onboarding:** `RealOnboardingRuntime` embrulha `SpotygramApp`/Telegram/Library/CloudSync por perfil, mais um provider fake para testes de contrato/isolamento. Ativação no `ServerMain` é estritamente preguiçosa (sem abrir o perfil 1 nem forçar `telegram_connected` no arranque).
- **Telegram:** estados de telefone, código, reenvio, password 2FA e QR (`requestQr`/`cancelQr`); logout; guarda contra troca de conta/`telegram_user_id` inesperado antes de avançar; normalização/máscara de telefone; `flood_wait`/`telegram_busy` mapeados.
- **Bot:** `check` (valida presença/conversa com o bot configurado) e `start` (`/start` explícito), estados `unknown`/`present`/`not_started`/`start_requested`/`error`.
- **Destino:** pesquisa/listagem de chats (`role=destination`), validação `can_post` e rejeição de chats inválidos (bot, storage CloudSync, `mlib-*`); guarda de estado no `complete`.
- **Origens:** seleção de chats (`role=source`) e indexação inicial em background com progresso (`processed`/`total`/`currentTitle`/`state`) e retoma após reinício/abertura do runtime.
- **CloudSync:** skip ou restauro opcional; `CloudSync.restoreOnly` seguro e apenas de leitura, sem criação de canal, escritas, snapshots, compactação ou eliminação de mensagens; para o worker de sync antes de importar o código de recuperação; o código de recuperação nunca é persistido nem devolvido nas respostas.
- **Gate de setup:** `403 setup_required` em `/api/tracks` e `/api/stream/{trackId}` para perfis com sessão autenticada e onboarding incompleto, antes de resolver runtime/cache; perfis `ready` usam routing/cache com âmbito do perfil da sessão.
- **Compatibilidade W1:** sem cookie de sessão, o Bearer de serviço W1 continua a mapear para o perfil 1 (com os media roots W1); uma sessão válida prevalece sempre e é filtrada pelo perfil da sessão. Nenhum `profile_id` enviado pelo cliente é usado para autorização/escrita.
- **Endpoints `/api/onboarding/*`:** todos exigem sessão + CSRF nas escritas, devolvem `Cache-Control: no-store` e derivam o perfil exclusivamente da sessão.

## Endpoints

| Método e caminho | Finalidade |
| --- | --- |
| `GET /api/onboarding/status` | Estado completo do onboarding do perfil: `state`, `telegramLinked`, `telegram` (estado/máscara/código/QR/erro), `bot`, `destination`/`canPost`, `sources`, `cloudsync`, `indexing`, `canComplete`. |
| `POST /api/onboarding/telegram/start` | Inicia o cliente Telegram do perfil e devolve o estado atualizado. |
| `POST /api/onboarding/telegram/phone` | Submete `{phone}` normalizado. |
| `POST /api/onboarding/telegram/code` | Submete `{code}` de verificação. |
| `POST /api/onboarding/telegram/code/resend` | Reenvia o código. |
| `POST /api/onboarding/telegram/password` | Submete `{password}` 2FA. |
| `POST /api/onboarding/telegram/qr` | Inicia autenticação por QR e devolve `telegram.qr.link`. |
| `POST /api/onboarding/telegram/qr/cancel` | Cancela o QR e volta a telefone. |
| `POST /api/onboarding/telegram/logout` | Termina a sessão Telegram do perfil e limpa o estado ligado. |
| `POST /api/onboarding/bot/check` | Verifica a presença/conversa com o bot configurado. |
| `POST /api/onboarding/bot/start` | Solicita `/start` ao bot. |
| `POST /api/onboarding/destination` | Guarda `{chatId}` destino validado com `canPost` e avança para `pending_sources`. |
| `POST /api/onboarding/cloud-sync` | `{mode: "skip" | "restore", recoveryCode?}`; restauro opcional `restoreOnly`. |
| `POST /api/onboarding/sources` | Guarda `{sourceIds}` e inicia indexação em background. |
| `POST /api/onboarding/complete` | Valida Telegram/bot/destino/origens e marca o perfil `ready` (inicia/retoma indexação). |
| `POST /api/onboarding/reconfigure` | Disponível apenas em `ready` (sessão + CSRF); `{target?: "destination" | "sources"}` reabre o passo escolhido (`pending_destination`/`pending_sources`), preservando ligação Telegram/bot/campos/dados e `ready_at`; rejeita indexação ativa com `409 indexing_busy`. |
| `GET /api/onboarding/chats?role=destination` ou `role=source` com `query=` | Pesquisa chats Telegram filtrados para destino ou origem. |

Rotas de produto: `GET /api/tracks` e `GET /api/stream/{trackId}` com gate `403 setup_required` para sessões incompletas; `ready` usa o runtime/cache do perfil; Bearer W1 mantém o perfil 1.

## Implementação

- `server/src/main/kotlin/app/spotygram/Onboarding.kt` — serviço/estados de onboarding, normalização de telefone, definições de runtime/provider, `statusJson`, ações Telegram/bot/destino/CloudSync/origens, `complete`, `reconfigure` pós-ready e indexação em background.
- `server/src/main/kotlin/app/spotygram/ProfileRuntimeManager.kt` — registo preguiçoso de runtimes por perfil com serialização single-active-runtime, cache de média por perfil e fecho limpo.
- `server/src/main/kotlin/app/spotygram/RealOnboardingRuntime.kt` — adaptador real sobre `SpotygramApp`/Telegram/Library/CloudSync com verificação de identidade Telegram e operações de bot/chat/indexação.
- `server/src/main/kotlin/app/spotygram/ServerDataMigrator.kt` — migração idempotente legacy para `<data>/profiles/<id>/` + `<data>/server.db`.
- `server/src/main/kotlin/app/spotygram/ServerConfig.kt`, `ServerPlatform.kt`, `ServerMain.kt`, `ServerAuth.kt`, `MediaCache.kt`, `HttpApi.kt` — `profileRoot`/`profileCacheDir`/`serverDbFile`, plataforma por perfil, arranque preguiçoso, metadados de onboarding, cache por perfil, gate/routing de onboarding e rotas `/api/onboarding/*`.
- `shared/src/main/kotlin/app/spotygram/CloudSync.kt` — `restoreOnly` (read-only, sem criação de canal/escritas/compactação) e `CloudSyncUnavailableException`.
- Testes: `OnboardingApiTest`, `ProfileRuntimeManagerTest`, `CloudSyncRestoreTest`, além de atualizações a `ServerAuthTest`/`ServerPlatformTest` e contrato HTTP live existente.

## Evidência de validação (17-12-2026)

| Comando / verificação | Resultado |
| --- | --- |
| `./gradlew :server:test` | **12 suites / 87 testes, 0 falhas** (inclui `OnboardingApiTest`, `ProfileRuntimeManagerTest`, `CloudSyncRestoreTest`, `ServerAuthHttpContractTest`). |
| Contrato HTTP live | Fluxo HTTP real em processo com dois/três clientes tipo browser (`CookieManager`): cookie + CSRF em todas as escritas de onboarding, isolamento entre perfis (perfil incompleto `403 setup_required` antes de runtime/cache; perfil `ready` vê só o seu runtime/cache; `profile_id` do cliente ignorado), Bearer W1 -> perfil 1, `no-store`, `Retry-After`/erros e restauro CloudSync sem expor o código de recuperação. |
| `./gradlew :desktop:test` | **121 suites / 1674 testes, 0 falhas** (inclui `CloudSyncRestoreTest` no servidor; `MixInteractionQueueTest` re-executado determinístico verde). |
| `npm test -- --run` em `web/` | **9 ficheiros / 82 testes, 0 falhas** (wizard W5.1b contra o contrato W3). |
| `npm run typecheck` e `npm run build` em `web/` | Passaram. |
| `./gradlew :app:compileDebugKotlin --offline` (compile-only) | Passou com a opção documentada `-PmlibRequireNativeLicenses=false`: no ambiente de validação faltam os ficheiros de licença nativos em `/root/.local/state/mlib/tdlib-src/LICENSE_1_0.txt` e `/root/.local/state/mlib/native/openssl/LICENSE.txt` (o comando sem a opção falha apenas no `verifyNativeLicenses`, antes de compilar). Sem alterações de comportamento em `app/`. |
| `./gradlew :app:lintDebug --offline --dependency-verification=lenient` (com `-PmlibRequireNativeLicenses=false`) | Build concluído com sucesso; aviso de verificação de dependências do classpath destacado do lint (artefactos `lint-32.1.1`/`groovy`/`uast` não fixados no metadata offline; CI usa `--dependency-verification=lenient`). |

## Limitações e TODOs conhecidos

- **Validação real pendente:** TDLib/Telegram reais (telefone/código/2FA/QR, bot, destino `can_post`, indexação), browser/dispositivo live e ambiente real do owner não validados; os testes usam adapter fake/contrato live em processo.
- **Concorrência:** apenas um runtime ativo por processo (serializado); worker por perfil/deglobalização de `AppText`/`Knowledge` e concorrência real entre perfis ficam para a **W7**.
- **CloudSync:** `restoreOnly` não reativa o sync outbound depois do restauro (o worker fica parado por segurança); reativar sincronização após onboarding requer decisão/fluxo posterior. *(limitação superada em 18-12-2026 pela adenda «CloudSync control + lazy artwork» abaixo: restore-only agora fica persistido desativado com endpoints explícitos de enable; completude/drenagem de pendentes coberta pela adenda «CloudSync backfill + drenagem de pendentes»)*
- **UI/mapeamento de erros:** alguns códigos de erro raros do servidor mapeiam para mensagem genérica na UI; estados de email-code (`authorizationStateWaitEmailAddress`/`WaitEmailCode`) são expostos como `waiting_code`, sem UI dedicada de email.
- **Destino revogado:** se o destino perder `can_post` no `complete`, o servidor rejeita (`cannot_post`) e mantém o perfil em `pending_sources`; o painel Web não volta a expor o picker de destino nesse caso.
- **Migração legacy:** o migrador copia `library.db` e ficheiros auxiliares (`preferences`, `telegram`, chaves), mas não copia ficheiros de média legacy existentes fora dessas pastas.

## Critérios de fecho ainda pendentes

1. Validar no ambiente real do owner: três perfis com contas Telegram distintas; um perfil incompleto não vê biblioteca nem consome TDLib (`403 setup_required`); reinício preserva o passo de onboarding; fluxo Telegram/bot/destino/origens/CloudSync/indexação de ponta a ponta.
2. Validar `restoreOnly` com dados CloudSync reais (favoritas/capas/playlists/álbuns/definições) e confirmar que não cria canais nem escreve.
3. Confirmar compatibilidade W1 Bearer -> perfil 1 e migração de uma instalação legacy preservando biblioteca/sessões.
4. Registar os resultados neste documento e mudar o estado para `fechada`; só então avançar formalmente para a W4.

## Validação real — 18-12-2026

O owner reportou, na validação real do onboarding, que as listas de destino e origens incluíam contactos/chats privados/chats apenas de membros e que o próprio canal `MLib Archive` aparecia bloqueado (bug de permissões de canais). Correção aplicada nesta alteração:

- **Filtragem estrita servidor:** listas de destino e origem restringidas a chats `group`/`supergroup`/`channel`, excluindo bots, storage CloudSync, `mlib-*`, não-membros e chats onde o utilizador não é owner/admin (`Onboarding.kt`, `RealOnboardingRuntime.kt`).
- **Permissões reais:** resolução precisa de `getChatMember` (creator/admin/member/restricted/left/banned) e de `can_post_messages` para canais; falha em fail-closed quando a permissão não é confirmável; canal `MLib Archive` permitido como destino quando o owner tem permissão de publicação.
- **Revalidação:** destino, origens e `complete` voltam a validar tipo, pertença, owner/admin e `can_post` no servidor antes de gravar/avançar.
- **Web:** o painel de destino desativa chats quando `canPost !== true` (ou tipo inválido, não-membro, não owner/admin), mantendo `MLib Archive` selecionável quando `canPost=true`; mensagens de erro para `chat_not_found`/permissões adicionadas em PT-PT/EN.
- **Testes:** servidor **92 testes** e Web **83 testes**, 0 falhas (`OnboardingApiTest`, `OnboardingAdapterTest` e testes de onboarding Web atualizados).
- **Deploy/validação do owner:** servidor CT de teste reimplantado preservando `/root/mlib-e2e`; o owner concluiu o onboarding com sucesso no ambiente real, com o perfil 1 (`owner GinjMusic`) pronto e destino configurado para o canal `MLib Archive`.
- **Bug latente conhecido (não corrigido nesta alteração):** Android/desktop partilham ainda o comportamento de `Telegram.rememberChat` para `canPost` em canais e de `Telegram.isOwnerOrAdmin` baseado em `savedChatId`; fica registado para correção partilhada separada.

## Reconfiguração pós-ready — 18-12-2026

Adicionada a ação de reconfiguração para perfis já `ready`, sem alterar o comportamento dos passos existentes:

- **Servidor:** `POST /api/onboarding/reconfigure` (sessão + CSRF, `Cache-Control: no-store`, perfil derivado da sessão) aceita `{target?: "destination" | "sources"}` (por omissão `destination`). Só é permitido em `state=ready`; devolve `409 indexing_busy` quando existe indexação ativa/em curso para o perfil. A atualização altera apenas `setup_state` (para `pending_destination` ou `pending_sources`) e `updated_at`, preservando a ligação Telegram, o estado do bot, os campos/dados do perfil e `ready_at`; devolve o `status` atualizado.
- **Web:** botão **Reconfigurar destino/origens** disponível em Definições/Conta (`AccountDetails`, apenas para perfil `ready`) e no `ReadyPanel` de `/onboarding`; chama a nova ação com cookie same-origin/CSRF, atualiza a sessão/estado e reabre o wizard; erro `indexing_busy` mapeado em PT-PT/EN.
- **Testes:** `:server:test` **13 suites / 94 testes, 0 falhas** (novos testes cobrem reconfiguração preservando dados e rejeição de estado não-ready/indexação ativa); Web **9 ficheiros / 88 testes, 0 falhas** (`npm test -- --run`), incluindo fluxo de reconfiguração no onboarding e em Definições.
- **Deploy:** servidor CT de teste reimplantado preservando `/root/mlib-e2e`.

## Confirmação do owner no ambiente CT — 18-12-2026

O owner confirmou no ambiente CT de teste que a filtragem de chats de destino/origem está correta (apenas chats próprios/admin) e que o canal `MLib Archive` pode ser selecionado como destino após a correção e a ação de reconfiguração. A W3 permanece `em validação` (não fechada): continuam pendentes os critérios reais de três perfis/contas distintas, gate de perfil incompleto/reinício, restauro CloudSync real e migração legacy do Bearer W1.

## CloudSync control + lazy artwork — 18-12-2026

Adenda à W3/W4 (ambas permanecem `em validação`): o restauro CloudSync deixa de ficar preso em restore-only sem forma de retomar o outbound, e o artwork Telegram passa a ser resolvido de forma lazy no servidor para o Web.

- **Shared (`CloudSync.kt`/`LibrarySync.kt`/`SpotygramApp.kt`):**
  - Estado `enabled`/`restore-only` persistido em preferências (`cloud_sync_enabled`/`cloud_sync_restore_only`), com omissão `enabled=true` para preservar o comportamento Android; `restoreOnly` desativa o outbound de forma persistida e `setEnabled(true)`/`enable` limpa restore-only.
  - Criação/importação estrita com erros tipados (`SyncKeyConflictException` para chave diferente já configurada, `SyncInvalidRecoveryCodeException` para código malformado/tamanho inválido); `importRecoveryCode` normaliza whitespace e mantém importação idempotente do mesmo código; `createRecoveryCodeStrict` recusa devolver/regenerar uma chave existente.
  - `pendingCount()` no `LibrarySync` (inclui edições `account=0` pendentes de bind) e `CloudSync.pendingCount()`, `retry()` com resultado booleano, `retryAfterSeconds`/`refreshFloodDeadline`/`resetBackoff` para backoff/flood persistido.
  - `SpotygramApp.ensureArtwork` com single-flight por faixa, coalescing por miniatura (`thumbnailInFlight`), cache negativo `NoThumbnail` com TTL de 5 min e reconciliação de conclusão após espera/timeout; `loadArtwork` mantém a semântica existente.
- **Servidor (`HttpApi.kt`, `Onboarding.kt`, `RealOnboardingRuntime.kt`, `ProfileRuntimeManager.kt`, `ServerLibrary.kt`):**
  - Novos endpoints (sessão+CSRF nas escritas, `Cache-Control: no-store`, perfil derivado da sessão; `status` aceita também Bearer read-only e mantém gate `403 setup_required`):
    - `GET|HEAD /api/library/cloud-sync/status` — `available/enabled/keyConfigured/phase/lastSync/pending/error/restoreOnly/active`; sem criar runtime quando inativo (fallback lê `sync.key` e `pendingCount` em SQLite read-only); erros sanitizados.
    - `POST /api/library/cloud-sync/recovery-code` — `201 {recoveryCode,status}`, código mostrado uma única vez e nunca persistido/ecoado.
    - `POST /api/library/cloud-sync/import` — `{recoveryCode}`; `400 invalid_recovery_code`, `409 recovery_key_conflict`, `409 recovery_key_exists`, sem ecoar o código.
    - `POST /api/library/cloud-sync/enable` — `409 sync_key_required`/`409 telegram_required`; limpa restore-only e persiste modo `enabled`.
    - `POST /api/library/cloud-sync/retry` — `409 sync_disabled`/`409 sync_key_required`; `429 flood_wait`/`rate_limited` com `Retry-After`.
    - `POST /api/onboarding/cloud-sync/enable` — permite ativar o outbound ainda durante o onboarding (`pending_sources` etc.) após restore-only, devolvendo o `statusJson` com `cloudsync.state=enabled`.
  - Estado `onboarding.cloudsync` estendido com `enabled/keyConfigured/phase/lastSync/pending/error/restoreOnly`; `mode=skip` desativa o runtime ativo se existir; mapa de erros tipado (`recovery_key_exists`, `recovery_key_conflict`, `invalid_recovery_code`, `sync_key_required`, `sync_disabled`, `telegram_required`, `flood_wait`, `rate_limited`, `cloud_sync_unavailable`, `cloud_sync_failed`); mensagens de estado/erro sanitizadas sem paths/segredos/códigos.
  - Artwork Telegram lazy: `ServerLibrary` devolve URLs `/api/library/artwork/...` para faixas/coleções Telegram elegíveis sem arte (offline/importado continuam `null`); `GET /api/library/artwork/{kind}/{id}` tenta o fast path local e, em falta, prepara a miniatura com `withRuntimeLease` + `prepareTrackArtwork` (semáforo de 2, timeout de 8 s, path confinado); `HEAD` só usa o fast path e devolve `404` sem descarregar.
  - `ProfileRuntimeManager.withRuntimeLease` permite leases concorrentes do mesmo perfil sem segurar o mutex global durante o trabalho; uma troca de perfil/fecho marca o runtime como retiring e espera que os leases drenem antes de fechar; runtime abertura continua lazy.
- **Limitação anterior superada:** o antigo `restoreOnly` sem retoma de outbound foi substituído por restore-only persistido desativado + endpoints explícitos de enable (onboarding e Definições); a W3 e a W4 continuam `em validação` até validação real do owner.
- **Evidência:** `:server:test` **17 ficheiros / 131 testes, 0 falhas** (`CloudSyncApiTest`, `CloudSyncLifecycleTest`, `ProfileRuntimeManagerTest` com leases, `LibraryApiTest` com artwork lazy/HEAD/isolamento, `OnboardingAdapterTest` com semáforo/cache negativo); desktop **122/1680**; Web **25/232** + typecheck/build; Android compile; `:server:installDist` e CT de teste reiniciado preservando `/root/mlib-e2e` com smoke `/healthz`/proxy/index Web/`401` anónimo `no-store`. Continua pendente a validação real do owner: sincronização Android↔Web com código de recuperação, criação/importação/ativação/retry e download de miniaturas Telegram reais.

## CloudSync backfill + drenagem de pendentes — 18-12-2026

Adenda à W3/W4 (ambas permanecem `em validação`): o CloudSync passa a convergir bibliotecas legadas e só declara `ready` quando não há trabalho pendente.

- **Backfill/repair partilhado (`LibrarySync.kt`/`Library.kt`):** na abertura (`install`) é feito backfill de `album/<id>/metadata` e `playlist/<uid>/mix` em falta em `sync_values` para álbuns e playlists existentes (inclui playlists pré-Mix), sem sobrescrever registos existentes nem tombstones; os snapshots (`snapshotRecords`) sintetizam os registos em falta sem duplicar, e as mutações de coleção/remoção/merge/reparo em `Library` garantem atomicamente o registo de metadados/Mix. Metadados de álbum que chegam depois de ordem/membros são materializados com os membros exatos; a materialização do peer continua a respeitar tombstones.
- **Semântica ready/pending (`CloudSync.kt`):** depois de uma passagem drenar um lote/snapshot, se `pendingCount()>0` o estado mantém-se `syncing` e agenda nova passagem em vez de gravar `lastSync`/`ready`; `ready` e `lastSync` só são publicados quando a fila de pendentes está drenada. O status do servidor reflete esta semântica; o Web faz polling em `ready` com `pending>0`, refresca a biblioteca ao drenar/novo `lastSync`, expõe **Sincronizar agora** (`POST /api/library/cloud-sync/retry`) e o onboarding também faz polling enquanto há pendentes.
- **Android:** o backfill/materialização é código partilhado, mas instalações Android existentes precisam de atualizar para **0.2.10** para enviar ao CloudSync os metadados preenchidos dos álbuns legados (102 álbuns no perfil de validação atual); a **0.2.10 foi publicada em 18-12-2026** (versionCode 2010; code commit `4109557`; tag `v0.2.10` annotated object `cf74a565d2efa902948fdb80e71c743607fe2f9b` -> release commit `d31d9e4baeb702a7f5f6d35495f0f333a015ba10`; release run 50324224004; https://github.com/ginjeira/MLib/releases/tag/v0.2.10, published 2026-12-18T15:21:07Z). A remoção partilhada passa a ter `deleteFromTelegram=false` por omissão (usada pelo servidor/Web; os diálogos Android continuam a passar explicitamente a escolha do utilizador).
- **Testes/evidência:** `:server:test` **139 testes, 0 falhas**; desktop **1686 testes, 0 falhas** (inclui `LibrarySyncConvergenceTest` com backfill legado, preservação de registos/tombstones, síntese em snapshot e materialização tardia; `MixInteractionQueueTest` re-executado limpo após timeout intermitente sob carga); Web **266 testes** + typecheck/build; `:server:installDist` e CT reiniciado preservando `/root/mlib-e2e` com smoke `/healthz`/proxy/index Web/`401` anónimo `no-store` em `GET /api/library/cloud-sync/status`; hashes do perfil 1 preservados. Validação real do owner/Android 0.2.10/thumbnails permanece pendente.

## Backfill de coleções endurecido + 0.2.11 publicada — 18-12-2026

Adenda à W3/W4 (ambas permanecem `em validação`): o backfill partilhado de coleções do CloudSync foi endurecido para convergir bibliotecas legadas sem duplicar, oscilar ou ressuscitar coleções apagadas.

- **Shared (`LibrarySync.kt`/`Library.kt`):** re-home de linhas e registos/journal `account=0` para a conta ativa (respeitando relógios/supersedes); atribuição persistida de `sync_id` UUID a playlists legadas com id em falta/vazio/não-UUID; construção canónica de metadados de álbum/playlist (incluindo `created`/`updated`), `name`, `mix`, `order` e `member` a partir das tabelas locais, filtrando membros inválidos/faixas apagadas e preservando tombstones de membros; reparo de registos obsoletos/incompletos e de capas/Mix inválidos; backfill de descritores `track/<id>` para faixas referenciadas em falta em `sync_values` (também no snapshot); snapshot com overlay/dedupe dos registos canónicos sobre os armazenados, exclusão de coleções com tombstones apagados, tombstones permanentes e escrita apenas quando há diferença (`sameCanonicalValue`, sem churn/idempotente).
- **Diagnóstico CT (perfil de validação):** **8 playlists vivas materializadas**; as **5 playlists ausentes são tombstones apagados**; existem **102 álbuns vivos sem metadados** provenientes de Android legado (além dos 3 álbuns locais com metadados) que requerem **Android 0.2.11 atualizado + sync** para preencher/enviar e convergir; tombstones de álbuns/playlists mantêm-se ausentes.
- **Release 0.2.11 publicada (18-12-2026):** `build.gradle.kts` 0.2.11 (versionCode 2011), entrada 0.2.11 EN/PT como primeira do changelog, `RadioBrowserClient` `MLib/0.2.11`, README/docs com 0.2.11 pública, checklist 0.2.11 em `DEVICE-VALIDATION.md`; publicada em 18-12-2026 (published 2026-12-18T16:11:02Z; code commit `7ab1158`; tag `v0.2.11` annotated object `b140f7bf7d00cc0af2161d126e567809fabbbe23` -> release commit `bce4a31a64e6831444310c0e00c6ba6652aa3b50`; release run 50333614940; https://github.com/ginjeira/MLib/releases/tag/v0.2.11; CI release succeeded; assets arm64 29,849,935 B, x86_64 32,082,249 B, attestation 11,367 B, spdx 6,054 B, SHA256SUMS 177 B, TOOLCHAIN 568 B). O Android 0.2.11 é necessário para instalações existentes enviarem o backfill dos 102 álbuns legados e quaisquer playlists legadas sem registos de sync.
- **Evidência:** `:server:test --offline --rerun-tasks` **17 ficheiros / 139 testes, 0 falhas**; desktop **122/1690** (primeira passagem com timeout/falhas intermitentes pré-existentes de `MixInteractionQueueTest` sob carga; re-execução limpa validada); Web **25/267** + typecheck/build; Android compile passed (lint bloqueado apenas pela limitação pré-existente de metadata offline); `:server:installDist` reconstruído como `server-0.2.11.jar` e CT reiniciado via `/root/mlib-e2e/stop-test.sh`/`start-test.sh` com `/healthz` direto/proxy `200`, `/api/version` `0.2.11`, fonte Web com seleção sempre visível e dados lógicos do perfil preservados (1765 faixas, 8 playlists, 3 álbuns, 3196 `sync_values`; sem pedidos autenticados/mutações de biblioteca; o reinício apenas fez checkpoint WAL/TDLib e o `onOpen` padrão limpou `tracks.file` legado). **W3 permanece `em validação`**, com validação real do owner/Android 0.2.11/browser pendente.

## CloudSync hardening Android↔Web + publicação 0.2.12 — 19-12-2026

Adenda à W3/W4 (ambas permanecem `em validação`; 0.2.12 publicada em 19-12-2026, https://github.com/ginjeira/MLib/releases/tag/v0.2.12).

- **Diagnóstico CT (perfil de validação, 19-12-2026):** o canal CloudSync **não recebeu novos registos Android**; o `lastSync` apenas foi atualizado. O canal continua com **111 album IDs / 13 playlist IDs**, incluindo **102 álbuns vivos sem metadados** de Android legado, **8 playlists vivas** materializadas e **5 tombstones** de playlists apagadas (ausentes por desenho). O Web continua com **8 playlists / 3 álbuns** até uma sincronização com **Android 0.2.12**.
- **Shared hardening em 0.2.12 (`LibrarySync.kt`/`CloudSync.kt`):**
  - **Migração de álbuns não-UUID (`ensureAlbumIds`):** ids legados não-UUID são migrados atomicamente para UUIDs estáveis (UUID derivado determinístico/livre de colisões) com linhas locais `albums`/`album_tracks`/cache de loudness, chaves de journal e tombstones reescritos; regras LWW/tombstone do destino são preservadas, chaves inválidas são retiradas e órfãos limpos; álbuns UUID existentes ficam intactos.
  - **Migração de `sync_id`/journal de playlists:** playlists legadas com `sync_id` em falta/vazio/não-UUID recebem um UUID persistido sem colisão com playlists/`sync_values`; registos de journal sob o id inválido antigo são reescritos para o novo UUID (incluindo o tombstone, que não ressuscita registos vivos no destino).
  - **Account/blank, diagnósticos e limpeza de órfãos:** `normalizeCollectionState` corre o re-home `account=0`, atribuição de `sync_id`, migração de álbuns, `retireInvalidCollectionKeys` e `cleanupBlankPlaylistRecords`/`cleanupBlankAlbumRecords`; playlists/álbuns locais com nome/título em branco são omitidos do estado canónico/snapshot e os registos órfãos `metadata/name/mix/order/member` são retirados sem alterar as linhas locais. `SyncCollectionDiagnostics`/`collectionDiagnostics` e `CloudSync.diagnostics()` expõem contagens apenas de leitura (conta, coleções locais, ids inválidos, nomes em branco, coleções não ativas, registos de coleção inválidos, pendentes, registos armazenados) sem nomes, caminhos ou chaves.
  - **Reparos duráveis de snapshot com relógio fresco:** `snapshotRecords` persiste reparos canónicos com `edit` usando um relógio fresco acima do máximo observado em `sync_values`/meta e mantém-nos `pending=1` até acknowledge, em vez de os perder num snapshot não confirmado; descritores `track/<id>` em falta continuam backfilled e os tombstones/LWW permanecem preservados.
  - **Teto de capa data-URI 40k:** `sanitizeArt` limita `data:image/...;base64,...` válidos a **40 000** caracteres (limite do servidor/Web), descartando data URIs malformados ou oversized por inteiro; capas locais existentes não são alteradas; URLs `https://`/`http://` mantêm o limite legado de 400k e a receção `validWireArt` continua a aceitar data URIs legacy até 400k para migração.
  - **Lotes delta limitados por bytes/registos:** `SYNC_DELTA_MAX_RECORDS=1500` e `SYNC_DELTA_MAX_BYTES=768 KiB` com `syncRecordEncodedSize`/`syncDeltaBatch`/`syncDeltaBatches`; cada lote tem pelo menos um registo (um registo oversized falha visivelmente em vez de ser omitido ou entrar em ciclo), preserva ordem sem perda/duplicação. `CloudSync` drena salas estabelecidas em loop de lotes delta e **nunca força snapshot completo só porque a fila atinge 1500** (snapshots apenas para configuração inicial `checkpoint==0`/reparação explícita); `retry()` limpa erro/backoff e passa a fase para `syncing`/`offline` conforme ligação/estado.
- **Android 0.2.12 necessário:** instalações Android existentes precisam de atualizar para 0.2.12 e sincronizar com a app aberta para os registos migrados de álbuns/playlists legadas e reparos pendentes duráveis serem enviados e convergirem para o Web.
- **Release 0.2.12 publicada em 19-12-2026:** `build.gradle.kts` 0.2.12 (versionCode 2012), entrada de changelog 0.2.12 EN/PT como primeira entrada, `RadioBrowserClient` user-agent `MLib/0.2.12`, README com 0.2.12 como última release pública, linha 0.2.12 em `docs/mlib/README.md`, checklist 0.2.12 em `DEVICE-VALIDATION.md` e decisão D-070; publicada em 19-12-2026 (published 2026-12-19T14:11:31Z; code commit `e0225154c8aed44c57dbf9c944c2548605b34ed2`; tag `v0.2.12` annotated object `763d99bed59161743a3d98e476dcce75c5a48dc5` -> release commit `43fb6a025df5184b59932a28a9fd72f718dade81`; release run 50496645018; https://github.com/ginjeira/MLib/releases/tag/v0.2.12; CI release succeeded; assets arm64 29,866,319 B, x86_64 32,098,633 B, attestation 11,243 B, spdx 6,054 B, SHA256SUMS 177 B, TOOLCHAIN 568 B).
- **Evidência:** desktop **122 suites / 1700 testes, 0 falhas**; servidor **17 ficheiros / 140 testes, 0 falhas**; Web **272 testes (26 ficheiros), 0 falhas** + typecheck/build (sem alterações Web no working tree; HEAD inclui testes TOTP de bootstrap sobre os 267 da 0.2.11); Android `:app:compileDebugKotlin --offline --console=plain -x verifyNativeLicenses` passou (lint local mantém a limitação pré-existente de metadata offline) e CI release succeeded. `:server:installDist --offline` com credenciais existentes reconstruiu `server-0.2.12.jar`; CT reiniciado via `/root/mlib-e2e/stop-test.sh`/`start-test.sh` preservando `/root/mlib-e2e`; `GET /healthz` direto e via proxy Vite `200 {"status":"ok"}`, `/api/version` `0.2.12` direto/proxy, dados lógicos do perfil preservados (1765 faixas, 8 playlists, 3 álbuns, 3196 `sync_values`; sem pedidos autenticados/mutações de biblioteca).
- **Validação do owner pendente:** instalar Android 0.2.12 publicado em 19-12-2026 (https://github.com/ginjeira/MLib/releases/tag/v0.2.12) e verificar versão; confirmar CloudSync ativo/chave igual/fase `syncing`→`ready` sem erro (usar retry se erro/pendente preso); manter app em foreground; no Web usar Sync now até `pending=0`; esperar playlists/álbuns vivos (Android: **12 playlists / 186 álbuns**, apenas vivos; tombstones apagados ausentes), metadados/faixas de álbum e artwork; se continuar em falta, recolher versão Android/diagnósticos CloudSync/logcat e contagens CT. **W3 permanece `em validação`.**
