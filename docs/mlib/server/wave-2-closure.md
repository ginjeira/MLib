# Wave 2 — Acesso e administração

**Estado:** `em validação` (17-12-2026)
**Regra:** só passa a `fechada` depois da validação do owner no ambiente real.
**Dependência:** implementada em 17-12-2026 como dependência da **W5.1a** do MLib Web.

## Exceção de processo

A W2 foi implementada em paralelo com a W5.1a antes do fecho formal da W1 (que permanece `em validação`) e sem declaração de fecho da W2. Esta exceção pontual foi necessária porque o contrato de autenticação/sessão do Web W5.1a depende da superfície de acesso do servidor. Não altera o estado das restantes waves: a W1 continua em validação, a W2 fica em validação e a W3–W7 não foram iniciadas.

## Objetivo e âmbito entregue

Entrar no MLib com conta criada pelo admin, sem Telegram ainda:

- Contas, sessões e perfis no servidor (`server_accounts`, `server_sessions`, `server_profiles` com `account_id`, `setup_state`, `telegram_linked_at` e `ready_at`), com migração idempotente aplicada por `ServerAuthSchema`.
- Papéis `admin`/`listener`; admin exige TOTP confirmado; novos convites são apenas `listener`; sem auto-registo.
- Bootstrap único do administrador com token privado e TOTP de uso único (`secret` + `otpauthUri`).
- Convites de uso único com validade de 48 h, estado inicial `invited` e aceitação com definição de password.
- Login/password + desafio TOTP para admin, logout com CSRF, desativação/ativação de contas e revogação de sessões.
- Página/estado de onboarding apenas com o estado real do perfil (`pending_telegram`), sem credenciais Telegram no browser.
- Endpoints W1 preservados (`/healthz`, `/api/version`, `/api/tracks`, `/api/stream/{trackId}` com bearer de serviço).

## Endpoints

| Método e caminho | Finalidade |
| --- | --- |
| `GET /api/auth/session` | Sessão atual: anónimo com `bootstrapRequired`, ou autenticado com conta, perfil, CSRF e `setupRequired`. |
| `POST /api/auth/bootstrap` | Cria o primeiro admin (`token`, `username`, `displayName`, `password`); devolve sessão/CSRF e TOTP de uso único. |
| `POST /api/auth/login` | Password + TOTP opcional/obrigatório para admin; erros genéricos de credenciais, `totp_required`, `rate_limited`. |
| `POST /api/auth/logout` | Revoga a sessão e limpa o cookie; exige CSRF. |
| `POST /api/auth/invite/accept` | Aceita convite de uso único (`token`, `password`, `displayName?`) e autentica o listener. |
| `GET /api/admin/accounts` | Lista contas/perfis com papel, estado, setup e metadados de convite (admin). |
| `POST /api/admin/accounts` | Cria conta `listener` em estado `invited` e devolve convite de uso único (`token`, `expiresAt`, `acceptPath`). |
| `POST /api/admin/accounts/{id}/disable` | Desativa conta e revoga sessões; impede auto-desativação e último admin ativo. |
| `POST /api/admin/accounts/{id}/enable` | Reativa conta desativada. |
| `POST /api/admin/accounts/{id}/revoke-sessions` | Revoga todas as sessões da conta. |
| `GET /api/onboarding/status` | Estado autenticado do onboarding (`pending_telegram`; sem Telegram ligado). |

## Implementação

- `server/src/main/kotlin/app/spotygram/ServerAuth.kt` — esquema, contas/perfis/sessões, convites, bootstrap, login/logout, administração, rate limiter e serialização do contrato.
- `server/src/main/kotlin/app/spotygram/ServerAuthCrypto.kt` — tokens aleatórios, hash SHA-256 de tokens de sessão/CSRF/convite, Argon2id via `password4j`, TOTP RFC 6238 e `SecretBox` AES-GCM.
- `server/src/main/kotlin/app/spotygram/ServerConfig.kt` — `cookieSecure` (Secure por omissão; desativável apenas para HTTP local explícito) e `adminBootstrapToken` (env/system property ou ficheiro privado `0600` em `<data>/admin-bootstrap-token`, gerado uma vez e nunca reimpresso).
- `server/src/main/kotlin/app/spotygram/ServerPlatform.kt` — aplica o esquema de autenticação na abertura da base de dados partilhada.
- `server/src/main/kotlin/app/spotygram/HttpApi.kt` — rotas `/api/auth/*`, `/api/admin/*`, `/api/onboarding/status`, métodos/Allow, envelopes de erro, cabeçalhos de segurança, cookies, CSRF, limite de corpo de 64 KB e rate limits por IP.
- `server/src/main/kotlin/app/spotygram/ServerMain.kt` — arranque integrado com a autenticação.
- `server/build.gradle.kts`, `server/gradle.lockfile`, `gradle/verification-metadata.xml` — dependência `com.password4j:password4j:1.8.2` fixada e verificada.

## Segurança implementada

- **Password:** Argon2id (`password4j`) com salt aleatório; passwords nunca são guardadas em claro.
- **TOTP:** RFC 6238 (6 dígitos, período 30 s, janela ±1), secret cifrado em repouso com AES-GCM usando a chave de dados do servidor.
- **Tokens:** sessão, CSRF e convite gerados com aleatoriedade segura (32 bytes); apenas o hash SHA-256 fica persistido. O token bruto de sessão só segue no cookie `HttpOnly`; o token de convite é mostrado uma única vez.
- **Sessão:** cookie `mlib_session` com `HttpOnly`, `SameSite=Lax`, `Path=/`, `Max-Age=2592000` e `Secure` por omissão (`cookieSecure`); rotação/revogação da sessão apresentada no login/bootstrap; logout limpa o cookie com `Max-Age=0`.
- **CSRF:** token derivado por HMAC-SHA-256 da sessão, verificado contra o hash persistido no cabeçalho `X-CSRF-Token` em escritas autenticadas (logout, admin, escritas futuras).
- **Rate limiting:** janela deslizante por IP em login, bootstrap e convite (10 tentativas / 5 min por omissão), com `429 rate_limited` e `Retry-After`.
- **Entrada/saída:** corpo JSON limitado a 64 KB, `Content-Type: application/json` obrigatório, erros no envelope `{"error":{"code","message","field"?}}`, `Cache-Control: no-store` nas novas APIs e `X-Content-Type-Options: nosniff`.
- **Bootstrap:** token comparado em tempo constante, persistido com permissões privadas (`0600`), falha fechada em erro de armazenamento e bloqueado após existir admin (`bootstrap_already_completed`).
- **Governança de contas:** convites só para `listener`, conta `invited` até aceitar, desativação revoga sessões imediatamente e não permite auto-desativação nem remover o último admin ativo; revogação de sessões elimina-as da base de dados.

## Evidência de validação (17-12-2026)

| Comando / verificação | Resultado |
| --- | --- |
| `./gradlew :server:test` | **66 testes, 0 falhas** (inclui `ServerAuthTest` e `ServerAuthHttpContractTest`). |
| `ServerAuthHttpContractTest` | Fluxo HTTP real em processo, com dois clientes tipo browser (`CookieManager`): sessão anónima → bootstrap admin/TOTP → cookie/CSRF → criação de convite listener → segundo cliente aceita convite → admin desativa/ativa/revoga sessões → logout; valida atributos de cookie, envelopes de erro, CSRF ausente (403), `invited` e `pending_telegram`. |
| `./gradlew :desktop:test` | **1674 testes, 0 falhas** (inalterado). |
| `npm run typecheck` em `web/` | Passou. |
| `npm test -- --run` em `web/` | **8 ficheiros / 56 testes, 0 falhas**. |
| `npm run build` em `web/` | Passou. |
| Alinhamento de contrato | Corrigidos: convite apenas `listener`, `error.field`, estado `invited`, e remoção de aspas do cookie no parser do servidor. |

## Limitações e âmbito remanescente

- **W5.1b / Wave 3 do servidor:** onboarding real Telegram (telefone/código/2FA ou QR), bot, destino (`can_post`), origens, restauro CloudSync, indexação inicial em background e estados `pending_telegram → pending_destination → pending_sources → ready`.
- O gate `403 setup_required` existe como helper (`rejectUnlessSetupReady`) mas ainda **não** está ligado a `/api/tracks` nem `/api/stream`; o modelo de propriedade por perfil e o isolamento cruzado chegam com a W3/W4.
- O bootstrap cria o perfil fixo `Owner` (`server_profiles.id=1`) e os convites criam perfis `pending_telegram`; ainda sem gestão completa de perfis.
- O `GET /api/onboarding/status` é um stub honesto (`telegramLinked=false`, `destinationConfigured=false`, `sources=[]`, `indexing.active=false`).
- Sem CORS: o contrato assume browser same-origin (dev proxy ou reverse proxy); o Web mantém cookie/CSRF em same-origin.
- Validação do owner no ambiente real continua pendente (arranque com token de bootstrap privado, fluxo browser real com cookie `Secure` atrás de TLS/reverse proxy, reinício preserva sessão/contas, validação de rate limits/CSRF e TOTP real).

## Critérios de fecho ainda pendentes

1. Validar no ambiente real do owner: admin cria conta e convite; utilizador define password e entra; conta desativada perde acesso imediatamente; sessão sobrevive a reinício; rate limit e CSRF confirmados.
2. Confirmar o comportamento do cookie `Secure`/`SameSite=Lax` atrás de TLS/reverse proxy e a ausência de segredos em logs/payloads.
3. Registar os resultados neste documento e mudar o estado para `fechada`; só então avançar formalmente para a W3.
