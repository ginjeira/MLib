# Wave 1 — Fundações do servidor

**Estado:** `em validação` (22-11-2026)
**Regra:** só passa a `fechada` depois da validação do owner com uma conta Telegram real.

## Entregue

- Novo módulo Gradle `:server` (JVM 21), a compilar o domínio partilhado.
- `ServerPlatform`: diretórios, preferências JSON, SQLite JDBC, TDLib, chaves e limites por ambiente.
- **Dispatcher TDLib único**: `td_receive` global lido por uma thread e encaminhado por `@client_id`; teste puro de routing.
- Esquema de servidor: tabela `server_profiles` e `profile_id` em `tracks`, `sources`, `playlists`, `downloads` e `albums`, idempotente.
- Fila de inicialização: `MLIB_SOURCE_CHAT` adiciona a origem e indexa após o Telegram ficar `ready`.
- `MediaCache`: cache temporário partilhado, single-flight por faixa, refcount de leitores, TTL de 10 min e teto global (5 GB por omissão).
- HTTP (JDK `HttpServer`, deliberadamente sem framework nesta wave):
  - `GET /healthz`
  - `GET /api/version`
  - `GET /api/tracks` (token de serviço)
  - `GET /api/stream/{trackId}` com HTTP Range e 206/416
- Distribuição `:server:installDist` (script `bin/server`).
- `MLIB_TELEGRAM_ENABLED=0` permite arrancar e validar HTTP/BD sem rede.

## Evidência recolhida

- `:server:test` verde: **9 testes** (5 ranges, 1 esquema/reabertura, 3 routing).
- `:server:installDist` gera distribuição executável.
- Servidor instalado arranca e responde:
  - `GET /healthz` → `200` com `{"status":"empty","telegram":"welcome","tracks":0,...}`
  - `GET /api/tracks` sem token → `401`
  - `GET /api/tracks` com `Bearer` → `200 {"total":0,"tracks":[]}`
  - `GET /api/stream/abc` com token e Telegram não ligado → `503 Telegram is not ready`
- Reabertura da BD não recria nem duplica colunas (teste dedicado).

## Validação pendente do owner (fecha a wave)

Requisitos: JDK 21, `libtdjson` Linux (ou o `MLIB_NATIVE_DIR` do desktop), conta Telegram.

1. Preparar dependências nativas: `python3 tools/desktop-dependencies.py --target linux-x64 --state <estado>`.
2. Arrancar:
   ```bash
   export MLIB_SERVER_DATA=/srv/mlib/data
   export MLIB_NATIVE_DIR=/srv/mlib/native
   export MLIB_STREAM_TOKEN=<token>
   export MLIB_TELEGRAM_PHONE=+...
   export MLIB_SOURCE_CHAT=-100...
   export MLIB_SOURCE_TITLE="GinjMusic"
   bin/server
   ```
   Introduzir código/2FA no prompt (ou `MLIB_TELEGRAM_CODE`/`MLIB_TELEGRAM_PASSWORD`).
3. Confirmar nos logs que o Telegram atinge `authorizationStateReady` e que `GET /healthz` responde `{"status":"ok"}` (liveness). Usar `GET /api/tracks` com `Authorization: Bearer <token>` para confirmar `total > 0`.
4. `GET /api/tracks` e escolher três faixas de álbuns diferentes.
5. `curl -H "Authorization: Bearer <token>" -H "Range: bytes=0-65535" -o /tmp/a.bin http://127.0.0.1:8080/api/stream/<id>` → `206`, `Content-Range` correto. (HTTP local; exposição remota só atrás de TLS/reverse proxy.)
6. Pedir a mesma faixa em dois clientes em paralelo; confirmar no TDLib um só download. O cache é indexado por `fileId` (coberto por teste automatizado); `/healthz` já não expõe contadores.
7. Reiniciar o processo; confirmar biblioteca, `server_profiles` e `profile_id` preservados.
8. Registar os resultados neste documento e mudar o estado para `fechada`.

## Limitações conhecidas (aceites nesta wave)

- Só um perfil está exposto; as colunas `profile_id` existem, mas o filtro por perfil chega na Wave 3.
- Sem contas, convites ou UI (Wave 2).
- Sem prefetch (Wave 5) e sem autenticação de utilizadores finais (Wave 2).
- Camada HTTP em `com.sun.net.httpserver`; a passagem para um framework fica para quando a UI/API crescerem.
- O JAR inclui dependências Compose porque o módulo partilhado contém a UI; não são usadas em runtime.
- Sem `systemd`, Tunnel ou backups (Wave 7).

## Estado de segurança HTTP (RC1)

**Implementado no código (RC1):**

- Bind por omissão a `127.0.0.1` (`MLIB_SERVER_HOST` alarga explicitamente). O arranque avisa se o host não for loopback.
- `MLIB_STREAM_TOKEN` deixou de ser opcional: quando não está definido, é gerado um token de 32 bytes base64url, guardado `0600` em `<data>/stream-token`, reutilizado nos arranques seguintes e impresso apenas na criação. Falha de armazenamento/leitura falha o arranque (fail-closed).
- A autenticação aceita apenas `Authorization: Bearer`; `?token=` é rejeitado. O console já não anuncia um URL `http://` público e documenta que o acesso remoto exige um reverse proxy com TLS.
- `/healthz` devolve apenas liveness; diagnóstico de Telegram/cache/biblioteca deixou de ser exposto.
- Só `GET`/`HEAD` em todas as rotas, com `Allow: GET, HEAD` no `405`. `HEAD` não envia corpo e mantém o `Content-Length` do `GET`.
- Streams e downloads são limitados (`MLIB_MAX_STREAMS`, `MLIB_MAX_DOWNLOADS`); um download já pendente ou o gate saturado devolve `503` rapidamente. A espera por download é configurável e limitada (`MLIB_DOWNLOAD_TIMEOUT_SECONDS`, 1–3600 s).
- O cache é indexado por `fileId`, com refcount/estado `closed` atómicos; alias da mesma faixa partilham uma entrada e a evicção só ocorre sem leitores. Ficheiros locais (`fileId == 0`) nunca são apagados pelo cache.
- `Track.path` e os ficheiros do TDLib são canonicalizados e só são servidos sob `dataDir` ou `MLIB_MEDIA_ROOTS`; caso contrário a faixa é indisponível.
- Chaves TDLib/sync e o token são criados com `CREATE_NEW`/`O_EXCL`, `0600`, temp+fsync+rename; chaves malformadas falham em vez de serem regeneradas. O diretório de dados e o de cache ficam `0700` em POSIX.
- O router TDLib tem filas limitadas, remoção em `close`, token de geração e buffer para a janela create/register.
- `HttpApi.stop()` desliga o executor; `Content-Length` corresponde aos bytes enviados; cursores JDBC são sempre fechados.
- A password 2FA usa `System.console().readPassword()` quando existe; sem consola, avisa que a entrada fica visível.

**Evidência:** `:server:test` verde com **38 testes** (9 originais + 29 RC1), incluindo matriz de auth, bind local, métodos/HEAD, ByteRanges multi-range/case/overflow, chaves atómicas/permissões, confinamento de paths, ciclo do `TdQueueRegistry` e refcount/evicção do cache.

**Continua pendente:** validação do owner com conta Telegram real (secção acima) e exposição remota através de TLS/reverse proxy.
