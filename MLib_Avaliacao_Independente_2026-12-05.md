# MLib — Revisão técnica estática do código (revisão 3)

> **HISTÓRICO / ESTADO PÓS-REMEDIAÇÃO (05-12-2026).** Os achados desta revisão foram remediados nas waves RC0–RC6 e consolidados na versão 0.1.43. O estado atual por achado, incluindo notas de risco residual, vive em [`docs/mlib/FINDINGS.md`](docs/mlib/FINDINGS.md). Este documento mantém-se como avaliação histórica da rev. 3 e não deve ser lido como estado corrente.

**Data:** 05-12-2026
**Revisão:** 3 (substitui a rev. 2; o nome do ficheiro mantém-se por compatibilidade — ver nota E5)
**Âmbito:** repositório `ginjeira/MLib` (Android, desktop, servidor e documentação)
**Autor:** revisão estática autoautoral (não é auditoria independente de terceiros)
**Estado:** opinião técnica e propostas de correção; não é certificação de segurança nem aceitação de produto

> Enquadramento: este relatório avalia **o código e a configuração** do repositório. Não avalia um documento pré-existente. O ficheiro `AvaliaMLib_Avaliacao_Independente_2026-12-05.md` referido na rev. 1 não existe no repositório; a referência foi um erro de nome e não deve ser interpretada como objeto de avaliação. Esta é uma **revisão técnica estática autoautoral**, não uma “avaliação independente” no sentido de terceira parte. A designação “independente” fica reservada para uma revisão externa futura.

---

## 1. Sumário executivo

O MLib é um projeto tecnicamente ambicioso e, em vários eixos, acima da média: arquitetura local-first coerente, AES-256-GCM corretamente construído (nonce de 96 bits por mensagem, AAD, SHA-256 antes de decifrar, limites de payload), cadeia de atualização Android com verificação de tamanho/SHA-256/package/versão/assinante, manifest endurecido, packaging desktop desativado em profundidade e supply chain com Actions fixadas por SHA e fingerprint de assinante fixado.

O veredicto da rev. 2 mantém-se. Os problemas dominantes não são de arquitetura, mas de **garantia**: sync que não converge em casos reais, servidor aberto por omissão, aquisição não recuperável a crash, desduplicação destrutiva e governança de release contornável. A rev. 3 não reabre a auditoria; corrige a **forma** do documento (IDs, bloqueadores, severidade, estado, cobertura) sem apagar achados válidos.

### 1.1 Bloqueadores canónicos (lista única)

A lista abaixo é a **única** lista de bloqueadores usada no veredicto, no plano P0 (secção 7) e na recomendação final (secção 8). Não há listas alternativas.

> **BLOQ** = SEC-01, SEC-02, SYNC-01, SYNC-02, SYNC-04, SYNC-05, SV-01, SV-02, ACQ-01, ACQ-02, LIB-01, REL-01, REL-02, CI-07, BUILD-01.

Critério: todos os achados **Críticos** e **Altos** (incluindo os Altos condicionais identificados na secção 5.2) que impedem exposição de rede, promoção do CloudSync multi-dispositivo ou uma release pública.

### 1.2 Tabela executiva dos bloqueadores

| ID | Severidade | Área | Estado |
|---|---|---|---|
| SEC-01 | Crítico | Servidor | CONFIRMADO |
| SYNC-01 | Crítico | CloudSync | RISCO |
| SEC-02 | Alto | Servidor | CONFIRMADO |
| SYNC-02 | Alto | CloudSync | CONFIRMADO |
| SYNC-04 | Alto | CloudSync | CONFIRMADO |
| SYNC-05 | Alto | CloudSync | CONFIRMADO |
| SV-01 | Alto | Servidor | RISCO |
| SV-02 | Alto | Servidor | RISCO |
| ACQ-01 | Alto | Aquisição | RISCO |
| ACQ-02 | Alto | Aquisição | CONFIRMADO |
| LIB-01 | Alto | Dados locais | CONFIRMADO |
| REL-01 | Alto | Release | CONFIRMADO |
| REL-02 | Alto | Release | CONFIRMADO |
| CI-07 | Alto | CI | RISCO |
| BUILD-01 | Alto | Build | CONFIRMADO |

### 1.3 Contagem e registo

| Categoria | Nº de IDs |
|---|---|
| Crítico | 2 |
| Alto | 13 |
| Médio (defeitos) | 46 |
| Médio (decisões de design a validar) | 2 (SYNC-06, SYNC-07) |
| Baixo / informativo | 26 |
| **Total de IDs de código/documentação do plano** | **89** (87 defeitos + 2 decisões; inclui DOC-01..08) |
| IDs da crítica documental (RC0, A–E) | 28 |
| **Total no `FINDINGS.md`** | **117** |

O registo canónico completo, com evidência `ficheiro:linha`, teste exigido, wave e notas, é `docs/mlib/FINDINGS.md`. Este relatório mantém a evidência narrativa e as propostas; não duplica a matriz.

### 1.4 Classificação por dimensão (rev. 3)

| Dimensão | Classificação | Comentário |
|---|---|---|
| Arquitetura e separação de responsabilidades | Boa | Local-first coerente; módulos app/desktop/server; domínio partilhado |
| Criptografia do CloudSync | Boa | GCM correto, nonce por mensagem, AAD, bounds; falha na validação do que sai |
| Integridade/convergência da sincronização | Fraca | Caminhos locais, remoções que não convergem, metadados apagados, órfãos |
| Segurança do servidor | Crítica | Aberto por omissão, sem TLS, DoS por pool, corridas de cache |
| Segurança Android | Razoável | Bons controlos base; partilha pré-auth, `isTrusted`, app-lock fail-open |
| Fiabilidade da aquisição | Média | Revisão não persistida; retry inalcançável; dedup contrário ao documentado |
| Integridade de dados locais | Média | Merge transitivo; prune incompleto; progresso/downloads órfãos |
| Cobertura de testes | Lacunas críticas | Não há métrica de cobertura; faltam sync worker, servidor HTTP, Android e aquisição (ver secção 6) |
| CI/CD e supply chain | Boa com lacunas | Pinning forte; cache nativa obsoleta, segredos amplos, assets mutáveis |
| Reproducibilidade/licenças | Fraca-média | Sem lockfile/SBOM/attestation; avisos AL2.0 removidos do APK |
| Documentação | Média | Estrutura excelente; drift e overclaims |

### 1.5 Veredicto

- **Uso pessoal controlado em Android:** aceitável com ressalvas, desde que não se dependa do CloudSync para faixas com artwork local e se evite o servidor em rede.
- **Uso geral / multi-dispositivo / exposição de rede:** **não recomendado** enquanto qualquer ID de **BLOQ** estiver aberto.
- **Engenharia:** a base é boa; o risco dominante é a distância entre o que a documentação garante e o que o código assegura, agravada por lacunas de teste exatamente nas áreas afetadas.

---

## 2. Método, âmbito, cobertura e limitações

### 2.1 Método

Duas passagens de **revisão estática**:

- **Rev. 1:** cinco frentes (persistência/sync, Android/segurança, aquisição/playback/updates/i18n, desktop/tools/servidor, CI/build/docs).
- **Rev. 2:** segunda passagem com quatro frentes mais profundas (servidor; núcleo partilhado; Android restante; build/dependências/licenças/docs), com instrução para procurar defeitos novos.
- **Rev. 3:** edição de consistência e transparência; reaudição das referências de linha dos achados tocados; sem nova auditoria exaustiva ao código.

**Não foi executado:** build Gradle, testes, APK assinado, dispositivo, sessão Telegram real, sincronização entre dispositivos, servidor em execução, nem validação de tags/hashes publicados. Os achados são de código/configuração; onde a gravidade depende de runtime, o estado é **RISCO**.

### 2.2 Rubrica de severidade

| Severidade | Definição |
|---|---|
| **Crítico** | Exposição remota não autenticada, perda irreversível de dados ou execução de código não confiável |
| **Alto** | Quebra de função central, integridade de release, ou perda de dados recuperável mas material |
| **Médio** | Impacto limitado/condicional, robustez ou segurança secundária |
| **Baixo/Info** | Qualidade, manutenção, documentação, risco residual aceite |

### 2.3 Convenção de estado

- **CONFIRMADO** — a condição foi verificada diretamente no código/configuração da árvore atual.
- **RISCO** — o defeito está no código, mas o impacto (ou a sua exploração) é comportamental, concorrente ou depende de runtime/ambiente e não foi reproduzido.

Uma decisão de design validada explicitamente não é um defeito; é marcada como **CONFIRMADO (design)** e listada separadamente (secção 5.4).

### 2.4 Mapa de cobertura

| Módulo | Ficheiros revistos (amostra representativa) | Não revisto |
|---|---|---|
| `shared` | `Library.kt`, `LibrarySync.kt`, `CloudSync.kt`, `SyncCrypto.kt`, `MusicAcquisition.kt`, `MusicAcquisitionRules.kt`, `Knowledge.kt`, `AutoLibrary.kt`, `AppUpdates.kt`, `SettingsSheet.kt`, `SpotygramApp.kt`, `Telegram.kt`, `Player*.kt` | Todos os ecrãs de UI um a um; código gerado |
| `server` | `ServerConfig.kt`, `ServerMain.kt`, `HttpApi.kt`, `MediaCache.kt`, `ByteRanges.kt`, `TdRouter.kt`, `TdRouting.kt`, `ServerPlatform.kt`, `ServerPreferences.kt`, `ServerDatabase.kt` | Internals do TDLib; testes de carga reais |
| `app` (Android) | `MainActivity.kt`, `PlaybackService.kt`, `UpdateInstaller.kt`, `UpdateDownloadReceiver.kt`, `AndroidPlatform.kt`, `AndroidPlayer.kt`, `AndroidDatabase.kt`, `DownloadService.kt`, `AndroidManifest.xml` | APK assinado; comportamento por OEM |
| `desktop` | `SignedBundle.kt`, `DesktopUpdater.kt`, `DesktopNative.kt`, `DesktopPlatform.kt`, `Desktop*` | Instaladores por SO |
| Build/CI | `build.gradle.kts`, `app/build.gradle.kts`, `tools/build.sh`, `tools/build-native.sh`, `.github/workflows/*.yml` | Execução real do CI; artefactos publicados |
| Documentação | `README.md`, `SECURITY.md`, `docs/**`, `roadmap.md` | Verdade histórica de releases publicadas |

### 2.5 Exclusões de âmbito

- **Bot MCat de terceiros:** não auditado.
- **Licenciamento jurídico de artwork:** não avaliado juridicamente.
- **Internals do TDLib:** tratados como caixa negra (apenas uso na API).
- **Waves de produto/servidor futuras (Wave 2+):** fora de âmbito.
- **Runtime:** build, testes, dispositivo, Telegram real, servidor em execução e artefactos publicados.

### 2.6 Limitações

- Não houve **diff Git completo** nem análise de histórico; a afirmação de estabilidade do código é limitada aos pontos verificados (Anexo A).
- Severidade de itens dependentes de runtime marcada como **RISCO**.
- Não substitui revisão de segurança dedicada nem testes de aceitação em dispositivo.

---

## 3. Mudanças nesta revisão (rev. 3)

| Alteração | Crítica resolvida |
|---|---|
| Título passou a “Revisão técnica estática do código”; declarada autoria autoautoral e não independência de terceiros | D1, E6 |
| Enquadramento explicitamente diz que se avalia o código, não um documento pré-existente | E6 |
| Definido **CI-07** como achado próprio (publicação duplicada por tag push + workflow dispatch) e separados **REL-01** (gate contornável) e **REL-02** (`--clobber`/assets mutáveis) | B1, B2 |
| Lista canónica única de bloqueadores **BLOQ**, usada no veredicto, P0 e secção 8 | B3 |
| Adicionada rubrica de severidade e coluna/etiqueta **Estado** em todos os achados | B5, C1 |
| Impactos comportamentais/inferidos marcados **RISCO** (`isTrusted`, DoS, “retry indefinido”, corridas) | A3, C3, D5, B5 |
| Números “712 `<string>`” e “20 `uses`” verificados por contagem direta (método no Anexo A) | A1 |
| Substituídas as afirmações globais “código inalterado”/“não há correções aplicadas” por “não detetei alterações nos pontos verificados (Anexo A)” | A2 |
| `SYNC-06` (tombstones) e `SYNC-07` (`detach`) reclassificados como decisões de design a validar | B6 |
| `SV-04` movido para P1; evidência corrigida para o estado atual (`/api/tracks` sem verificação de método; 405 sem `Allow`) | B4, A4 |
| `SV-12` reduzido a um problema primário (executor HTTP não desligado); `Content-Length` e cursor JDBC movidos para observações | A5 |
| Referências de linha reauditadas nos achados tocados (`SYNC-04/05`, `ACQ-01/02`, `SV-01/02`, `REL/CI`, `BUILD-01`) | A4 |
| `SV-10` marcado **RISCO** (inferência sobre nomes de índice, sem teste `PRAGMA index_list`) | A6 |
| Adicionados sumário executivo tabular, mapa de cobertura, exclusões de âmbito e este change log; baixos movidos para apêndice e duplicação reduzida | D2, D3, E1–E5 |
| `AND-04` baixado para Baixo (impacto limitado pela verificação de assinante) e `SYNC-02`/`ACQ-02` mantidos em Alto com modelo de ameaça explícito | C2, C4 |
| Cobertura de testes deixou de usar rótulo quantitativo e passou a listar lacunas críticas | C5 |
| Acrescentada a limitação de ausência de diff Git/histórico | D4 |

---

## 4. Pontos fortes (com evidência)

- **Criptografia de sync correta.** AES/GCM/NoPadding, nonce novo de 12 bytes por mensagem, tag 128 bits, validação de chave/envelope (`SyncCrypto.kt:15-34`); `AEADBadTagException` nunca é tratada como “biblioteca vazia” (`CloudSync.kt:642-649`).
- **Integridade do payload.** 32 MiB comprimido / 128 MiB expandido, SHA-256 e tamanho antes de decifrar, gzip com teto durante a expansão (`CloudSync.kt:70-71,617-663`).
- **Validação defensiva de registos.** Namespace por allowlist, UUID, regex de IDs, rejeição de duplicados, exclusão de progresso/filas locais (`LibrarySync.kt:79-219`).
- **Resolução de conflitos determinística.** LWW por relógio com desempate por writer e tombstones explícitos (`LibrarySync.kt:33-37`) — comportamento a validar como decisão (SYNC-06).
- **Migrações aditivas e transacionais** com `PRAGMA table_info` (`Library.kt:54-122`).
- **Atualização Android robusta.** Tamanho, SHA-256, package, `versionName`, versionCode crescente e conjunto de assinantes, com re-verificação antes de instalar (`UpdateInstaller.kt:205-221,297-338`).
- **Manifest endurecido.** `allowBackup=false`, `usesCleartextTraffic=false`, FileProvider não exportado limitado a `cache/updates|cache/exports`, PendingIntents imutáveis, recetor de download protegido por permissão de assinatura (`AndroidManifest.xml:10-14,35-41`).
- **Desktop fail-closed.** Chave pública herdada removida; `SignedBundle.verifySignature` falha sem chave; packaging desativado em profundidade (`SignedBundle.kt:186-199`; `package-desktop.py:10-13`; `desktop.yml:11`).
- **Supply chain.** 20 `uses` fixados por SHA de 40 hex (contagem direta, Anexo A); wrapper com checksum; `FAIL_ON_PROJECT_REPOS`; fingerprint do assinante fixado e coerente com o roadmap (`android-release.yml:114`; `roadmap.md:34`).
- **Privacidade por defeito razoável.** Sem analytics/publicidade; chamadas externas limitadas (embora a divulgação esteja incompleta — PRIV-01).
- **Paridade EN/PT.** 712 `<string>` em cada bundle (`values` e `values-pt-rPT`), 2 `<plurals>`, sem chaves duplicadas e com placeholders compatíveis nos casos verificados (contagem direta, Anexo A).
- **Documentação de processo.** `IMPLEMENTATION-AUDIT.md`/`INDEPENDENT-AUDIT-REMEDIATION.md` registam o que não foi validado em dispositivo.

---

## 5. Achados e propostas de correção

### 5.1 Críticos

#### SEC-01 — Servidor HTTP sem autenticação e ligado a toda a rede por omissão
- **Estado:** CONFIRMADO
- **Evidência:** `ServerConfig.kt:20` (`host` default `"0.0.0.0"`), `:21-23` (token opcional), `HttpApi.kt:200` (`config.streamToken ?: return true`), `ServerMain.kt:16-17` (só avisa e continua). `/healthz` e `/api/version` são sempre públicos (`HttpApi.kt:25-26,54-78`); `/api/tracks` fica público quando o token está ausente.
- **Impacto:** qualquer cliente na rede lista a biblioteca e faz streaming sem credenciais; sem TLS, o tráfego é observável. A doc da Wave 1 mostra 401 sem token (`wave-1-closure.md:28`), mas isso só acontece quando o token foi definido.
- **Correção:** default `127.0.0.1`; falhar o arranque sem token (ou gerar e imprimir uma vez); exigir TLS/reverse proxy; remover token da query; testes de 401 no default e de bind não público.

#### SYNC-01 — CloudSync bloqueado por caminhos locais de artwork nas faixas
- **Estado:** RISCO (código confirmado; “retry indefinido” é inferência)
- **Evidência:** `art` gravado cru (`LibrarySync.kt:453`, `:260`); `art` pode ser caminho local (`SpotygramApp.kt:595,655,1167-1169`); o recetor só aceita vazio/`https`/`http`/`data:image/` (`LibrarySync.kt:132-134`); `edit()` não valida a saída (`:391-425`); uma falha de `decode` aborta a leitura inteira (`CloudSync.kt:564-579`).
- **Impacto (RISCO):** uma única faixa com capa descarregada faz todos os pares rejeitarem o pacote e o sync entrar em retry indefinido. Não perde dados locais, mas inutiliza a sincronização multi-dispositivo.
- **Correção:** sanitizador de saída único (mesmo allowlist/limites do recetor); nunca emitir caminhos locais; teste de ida-e-volta com `art` local; no recetor, descartar registo inválido em vez de abortar o lote.

### 5.2 Altos

#### SEC-02 — Token do servidor aceite na query string e transportado em claro
- **Estado:** CONFIRMADO
- **Evidência:** `HttpApi.kt:202-210` aceita `?token=`; `ServerMain.kt:80` anuncia `http://`.
- **Impacto:** token em logs de proxy/histórico/`Referer`; intercetável em HTTP.
- **Correção:** apenas `Authorization` sobre TLS; remover token de query; nunca anunciar `http://`.

#### SYNC-02 — Capas de álbum/playlist sincronizam caminhos locais
- **Estado:** CONFIRMADO (fuga de caminho); impacto entre pares **RISCO**
- **Evidência:** `coverUrl` gravado cru (`Library.kt:840-844,1429-1432`); `SpotygramApp.kt:708,1129` passa `track.art` (caminho local) para `coverUrl`; validação de capa só verifica comprimento (`LibrarySync.kt:170,192`); `AutoLibrary.localArtwork` tenta ler qualquer caminho não-http/data.
- **Modelo de ameaça:** o canal de sync é privado do dono, pelo que a fuga é sobretudo entre dispositivos do mesmo dono e para o canal Telegram; continua a ser Alto porque quebra a promessa de portabilidade e pode expor caminhos absolutos.
- **Impacto:** fuga de caminhos absolutos e capas quebradas noutros dispositivos; contradiz `PERSISTENCE-AND-SYNC.md:56`.
- **Correção:** allowlist/normalização de capa (http/data com limite) na escrita; nunca sincronizar caminhos.

#### SYNC-04 — Remoção de playlist não propaga; `order` antiga ressuscita faixas
- **Estado:** CONFIRMADO
- **Evidência:** `removeFromPlaylist` apaga linhas e escreve apenas `playlist/<uid>/member/<id> = false` (`Library.kt:1374-1386`). Na materialização, se existir `order`, a lista ordenada é usada tal como está, ignorando `removals` (`LibrarySync.kt:931-940`).
- **Impacto:** outro dispositivo recebe a remoção mas a `order` existente volta a inserir a faixa; remoções nunca convergem e podem reaparecer após merge.
- **Correção:** reescrever `playlist/<uid>/order` em `removeFromPlaylist` e/ou aplicar remoções com relógio posterior à `order`; teste de remoção entre dois dispositivos.

#### SYNC-05 — Metadados de álbum com campos vazios apagam valores remotos
- **Estado:** CONFIRMADO
- **Evidência:** localmente os brancos são preservados (`year=CASE WHEN ?='' THEN year ELSE ? END`, `Library.kt:823`), mas o metadata de sync é construído a partir dos parâmetros crus (`:840-841`); o recetor aplica-o sem condicionais (`UPDATE albums SET title=?,artist=?,year=?,cover_url=?,genre=?...`, `LibrarySync.kt:820-821`).
- **Impacto:** uma atualização local com `year/cover/genre` vazios apaga esses campos nos outros dispositivos; perda de metadados e convergência divergente.
- **Correção:** construir o metadata a partir da linha efetiva da BD (ou preservar brancos na materialização) e testar o caso.

#### SV-01 — Oito pedidos de streaming esgotam o pool HTTP durante 120 s
- **Estado:** RISCO (DoS inferido; `runBlocking`/poll confirmados)
- **Evidência:** `HttpApi.kt:22` fixa 8 threads daemon; `:131` faz `runBlocking { cache.acquire(trackId) }`; `MediaCache.kt:84-93` espera até 120 s por qualquer faixa válida ainda não descarregada; a fila do executor é ilimitada e `runBlocking` ignora a desconexão do cliente.
- **Impacto (RISCO):** oito URLs válidos (ou faixas que o Telegram não consegue buscar) prendem todos os workers durante dois minutos; pedidos seguintes acumulam-se em memória. DoS simples, mesmo com token.
- **Correção:** adquirir fora da thread HTTP com timeout/cancelamento; limitar downloads pendentes; devolver 503 rápido para download já em curso/falhado (cache negativa); executor limitado e timeout de pedido.

#### SV-02 — Corrida de refcount/evicção no `MediaCache` (use-after-evict)
- **Estado:** RISCO (corrida por inspeção; confirmar com stress test)
- **Evidência:** `release` faz RMW não atómico (`readers = readers - 1`) (`MediaCache.kt:60-62`); `sweep` e `enforceLimit` verificam `readers == 0` e removem/evictam fora do mutex por faixa (`:97-107,119-131`), enquanto `acquire` incrementa sob o lock por faixa mas sem coordenação com o sweeper (`:41-57`).
- **Impacto (RISCO):** um ficheiro pode ser apagado depois de um leitor o ter adquirido (leitura falha/truncada) ou o decremento perde-se e a entrada nunca é libertada.
- **Correção:** proteger `readers`, `lastUsed` e pertença sob um único lock (ou refcount atómico com bit “closed”); só evictar depois de reclamar atomicamente uma entrada idle; testes de stress.

#### ACQ-01 — Revisão de aquisição só em memória: mídia órfã e trabalho preso
- **Estado:** RISCO (crash/comportamento; estado em memória confirmado)
- **Evidência:** `pendingReview` é campo normal (`MusicAcquisition.kt:181`); ao abrir a revisão guarda-o e chama `clearPendingJob()` e retorna (`:515-526`); a revisão/destino/job não são persistidos.
- **Impacto (RISCO):** um crash com o diálogo aberto deixa áudio encaminhado no Telegram sem entrar na biblioteca, apaga o job e pode restar `RUNNING` obsoleto.
- **Correção:** persistir a revisão atomicamente com o job; reconciliar `RUNNING` obsoletos no arranque; só remover mensagens após rejeição confirmada.

#### ACQ-02 — Desduplicação cross-source por omissão contradiz “dedup por destino”
- **Estado:** CONFIRMADO
- **Evidência:** `allowedDedupChats` usa todas as fontes se `dedup_destination_only` for falso (`MusicAcquisition.kt:1214-1220`); default falso (`SettingsSheet.kt:80`); duplicado noutra fonte é reutilizado e **não** encaminhado (`MusicAcquisition.kt:1306-1309`); o roadmap declara “dedup por destino” (`roadmap.md:172`).
- **Modelo de ameaça:** não é uma falha de segurança; é uma quebra funcional do contrato documentado, com perda de disponibilidade do áudio no destino.
- **Impacto:** o destino pode ficar sem o áudio pedido.
- **Correção:** default `true`, ou encaminhar cópia quando só existe fora do destino; manter cross-source como opção explícita.

#### LIB-01 — Desduplicação de álbuns funde edições distintas por transitividade
- **Estado:** CONFIRMADO
- **Evidência:** o agrupamento aceita um álbum se **qualquer** membro for compatível em ano (`album.year.isBlank() || existing.year.isBlank() || album.year == existing.year`, `Library.kt:926-935`); um álbum intermédio sem ano liga 1998 a 2024. O teste A2 só cobre dois anos conhecidos e diferentes (`LibraryMigrationTest.kt:139-156`).
- **Impacto:** `deduplicateAlbums()` faz merge destrutivo e sincronizado, apagando uma edição legítima.
- **Correção:** exigir compatibilidade par-a-par de todo o cluster (ou chave exata, com “sem ano” como grupo distinto e nunca como ponte); teste-ponte 1998 → sem ano → 2024.

#### REL-01 — Gate de release contornável: qualquer push de tag publica
- **Estado:** CONFIRMADO
- **Evidência:** `android-release.yml:4-6` dispara em qualquer tag `v*`; o passo de publicação corre em push e sem `environment`/aprovação (`:145-146`); o único gate de aprovação vive em `auto-version-release.yml:23-30`, que não protege o caminho manual nem pushes diretos de tag.
- **Impacto:** qualquer push de tag publica uma release pública; a política de aprovação documentada é falsa.
- **Correção:** publicação só a partir de um `environment` com reviewers; push de tag sem gate não publica.

#### REL-02 — Assets mutáveis sob uma tag imutável (`--clobber`)
- **Estado:** CONFIRMADO
- **Evidência:** `android-release.yml:148-155` reutiliza a release existente com `gh release upload ... --clobber`, substituindo APKs/hashes da mesma tag.
- **Impacto:** a mesma tag pode terminar com APKs/hashes diferentes; a cadeia de atualização deixa de ser verificável.
- **Correção:** nunca `--clobber`; releases imutáveis; re-publicação exige nova tag; attestation.

#### CI-07 — Publicação duplicada por tag push + workflow dispatch
- **Estado:** RISCO (depende de `MLIB_AUTO_RELEASE=true`; a duplicação de triggers é confirmada)
- **Evidência:** `android-release.yml:4-11` tem triggers `push: tags: v*` **e** `workflow_dispatch`; `auto-version-release.yml:112-128` faz push da tag (dispara o primeiro run) e depois `gh workflow run android-release.yml` (dispara o segundo run). `concurrency.group` usa `github.ref_name` (`android-release.yml:22-24`) e `cancel-in-progress: false`, pelo que os dois runs não se cancelam.
- **Impacto (RISCO):** dois runs concorrentes/sequenciais para a mesma tag; combinado com REL-02, o segundo pode sobrescrever assets do primeiro.
- **Correção:** um único trigger; remover o dispatch redundante ou fazer o push da tag só depois de o dispatch estar concluído; `concurrency` pela tag de release.

#### BUILD-01 — Cache nativa pode ser reutilizada obsoleta
- **Estado:** CONFIRMADO (skip lógico); impacto de binários obsoletos **RISCO**
- **Evidência:** `tools/build.sh:12-14` salta o build nativo se ambos `.so` existirem; `tools/build-native.sh:43-44` salta OpenSSL se `libcrypto.a` existir, sem marca de commit; a cache do CI usa `hashFiles('tools/build-native.sh')` com `restore-keys: mlib-native-${{ runner.os }}-` (`android-release.yml:85-96`).
- **Impacto (RISCO):** após mudar um pin, um cache hit antigo leva a `build.sh` a reutilizar TDLib/OpenSSL antigos; a release assinada pode embarcar binários desatualizados/vulneráveis e deixa de ser reproduzível.
- **Correção:** gravar marcador commit+toolchain e reconstruir em mismatch; remover `restore-keys` amplos; incluir commits/NDK/toolchain na chave.

### 5.3 Médios

#### Servidor

| ID | Achado | Evidência | Estado | Correção |
|---|---|---|---|---|
| SV-03 | Single-flight por `trackId`, não por `fileId`; aliases partilham ficheiro e a evicção de um apaga o outro | `MediaCache.kt:24,43,110-116` | CONFIRMADO | Chavear por `fileId` ou refcount por `fileId` antes de `deleteFile` |
| SV-04 | `/api/tracks` aceita POST/PUT/DELETE e devolve 200; `/api/stream` responde 405 sem `Allow` (HEAD já não devolve corpo) | `HttpApi.kt:80,115-119,160-161,183` | CONFIRMADO | Só GET/HEAD em todas as rotas; `Allow` no 405 |
| SV-05 | Corpo de 500 expõe mensagem interna (caminhos/SQL/TDLib) | `HttpApi.kt:38-49` | CONFIRMADO | Log interno + `{"error":"internal"}` |
| SV-06 | ByteRanges rejeita multi-range/case/overflow válidos e devolve 416 | `ByteRanges.kt:16-18`; `HttpApi.kt:166-169` | CONFIRMADO | Unit case-insensitive, split por `,`, clamp de overflow, 416 só quando nada é satisfazível |
| SV-07 | TdRouter perde updates na janela de criação/registo e deixa filas por remover; não há fallback “last receiver” | `TdRouter.kt:23,59-77` | RISCO | Registar a fila antes de ativar routing, remover na close, token de geração, fila limitada |
| SV-08 | Chave TDLib criada de forma não atómica; dois processos podem gerar chaves diferentes | `ServerConfig.kt:62-78` | RISCO | `CREATE_NEW`/`O_EXCL` 0600, temp+fsync+rename, falhar se outro escritor ganhou |
| SEC-03 | Permissões de dados/chaves não endurecidas; chave de sync malformada gera nova | `ServerPlatform.kt:35-41,104-116`; `ServerConfig.kt:70-78` | CONFIRMADO | Diretório 0700, ficheiros 0600, falhar em chave inválida |
| SEC-04 | Esgotamento de recursos sem auth / downloads forçados (agravado por SV-01) | `HttpApi.kt:22,131`; `MediaCache.kt:84-93` | RISCO | Auth obrigatória, rate-limit, limite de downloads, cancelamento |
| SEC-05 | `/healthz` e `/api/version` públicos expõem estado operacional | `HttpApi.kt:25-26,54-78` | CONFIRMADO | `/healthz` só liveness; diagnóstico restrito |
| SEC-06 | Servidor serve `Track.path` sem confinar à raiz de media | `MediaCache.kt:72-76` | CONFIRMADO | Canonicalizar e exigir prefixo sob raízes configuradas |

#### Núcleo partilhado

| ID | Achado | Evidência | Estado | Correção |
|---|---|---|---|---|
| SYNC-03 | Registos de saída não validados/truncados como no recetor; valores locais grandes envenenam o sync | `LibrarySync.kt:391-425` vs `:187-196` | CONFIRMADO | Validação/sanitização central na escrita |
| SYNC-08 | Limite de snapshot só depois de materializar tudo | `CloudSync.kt:353-359,688-702` | CONFIRMADO | Estimar/streaming; limitar antes de construir o JSONArray |
| SYNC-09 | Materialização cria membros para faixas inexistentes; snapshot poda descritores referidos só por `order` | `LibrarySync.kt:348-367,845-859,931-951` | CONFIRMADO | Filtrar IDs contra `tracks`, incluir `order` no conjunto retido, limpar órfãos |
| LIB-02 | `pruneProfilePreviews` não limpa adesões a álbuns | `Library.kt:594-601` | CONFIRMADO | Incluir `album_tracks` e emitir tombstones |
| LIB-03 | Export JSON “sem segredos” inclui `chat/message/file_key/path` e corre na UI | `Library.kt:1295,1316-1319`; `SettingsSheet.kt:156-166` | CONFIRMADO | Omitir caminhos/refs; opção de diagnóstico; `Dispatchers.IO` |
| ACQ-03 | Eliminação de faixas rejeitadas best-effort e sucesso falso | `MusicAcquisition.kt:770-783,788-789,940-951` | RISCO | Verificar `deleteMessages`; indexar só confirmados; reportar falhas |
| ACQ-04 | Retry de falhas parciais inalcançável | `MusicAcquisition.kt:526,537-542` vs `:684-694` | CONFIRMADO | Guardar falhados com a revisão e expor retry |
| I18N-01 | Sentinela PT vaza para UI inglesa e degrada dedup | `MusicAcquisitionRules.kt:94,144`; `MusicAcquisition.kt:573,809` | CONFIRMADO | Sentinela neutra, localizar na apresentação |
| I18N-02 | Restam literais PT em Kotlin | `Knowledge.kt:105-131`; `AcquisitionSheet.kt:304,415`; `MusicAcquisition.kt:345,347,417` | CONFIRMADO | Mover para recursos + teste de literais |
| PRIV-01 | Pedidos não divulgados a MusicBrainz/Wikipedia; leitura sem limite antes de validar | `Knowledge.kt:219-220,49,99,196,245-265`; `README.md:79` | CONFIRMADO | Divulgar fontes; limitar/streaming; throttle; cache negativa |
| KNW-01 | Knowledge aceita o primeiro resultado sem validar relevância e cacheia 30 dias | `Knowledge.kt:30,55-60,250-271,278` | RISCO | Validar score/artista/título; senão não mostrar |
| KNW-02 | Cache de Knowledge é ilimitada em bytes, não atómica e sem lock | `Knowledge.kt:220,278,283,313-338` | CONFIRMADO | Limitar summary/total; temp+rename; mutex/SQLite |

#### Android

| ID | Achado | Evidência | Estado | Correção |
|---|---|---|---|---|
| AND-01 | `MainActivity` exportada aceita URIs de partilha antes do app-lock (confused deputy/1 GiB por ficheiro) | `AndroidManifest.xml:22-26`; `MainActivity.kt:39,149-163`; `AndroidPlatform.kt:429-446` | CONFIRMADO | Só `content://` com grant, validar MIME, importar após unlock |
| AND-02 | `isTrusted` contorna a allowlist; qualquer app com `MEDIA_CONTENT_CONTROL`/notification listener acede à biblioteca | `PlaybackService.kt:44-54,83-86` | RISCO | Não aceitar `isTrusted` cegamente; system/own + allowlist; comandos limitados |
| AND-03 | Import agregado sem limite total e bypass do lock | `MainActivity.kt:51-57`; `SpotygramApp.kt:17,1157` | CONFIRMADO | Limite agregado/espaço livre; import após unlock |
| AND-05 | `file://` de artwork enviado a controladores | `AndroidPlayer.kt:85-93` | CONFIRMADO | Content URI ou `setArtworkData` |
| AND-06 | Instalação por `ACTION_VIEW` implícito | `UpdateInstaller.kt:281-288` | CONFIRMADO | `setPackage` do instalador ou `PackageInstaller` |
| AND-07 | Keystore sem autenticação/desbloqueio; sem rotação/fallback | `AndroidPlatform.kt:310-318,344-364` | CONFIRMADO | `setUnlockedDeviceRequired`, plano de rotação |
| AND-08 | App-lock falha aberto quando o dispositivo deixa de ter PIN/pattern; UI composta antes do lock | `MainActivity.kt:40-105,110-123` | RISCO | Falhar fechado; exigir `isDeviceSecure` para ativar; re-checar em `onStart` |
| AND-09 | Chave de recuperação de sync copiada para clipboard sem marca de sensível | `SettingsSheet.kt:98,750`; `CloudSync.kt:178-181` | CONFIRMADO | `EXTRA_IS_SENSITIVE` + limpar após curto intervalo |

#### CI / dependências / licenças

| ID | Achado | Evidência | Estado | Correção |
|---|---|---|---|---|
| CI-01 | CI não compila/testa `:server`; Android só `compileDebugKotlin` | `mlib-baseline.yml:72-73,94-101`; `settings.gradle.kts:20` | CONFIRMADO | `:server:test` + `:app:assembleDebug`/lint |
| CI-02 | Segredos de release expostos ao job inteiro | `android-release.yml:32-40` | CONFIRMADO | Isolar assinatura em job/environment |
| CI-03 | Tag criada antes de build/verificação | `auto-version-release.yml:112-122`; `android-release.yml:98-134` | CONFIRMADO | Build/verificar antes; apagar tag em falha |
| CI-08 | Concurrency por `ref_name`, não pela tag de release | `android-release.yml:22-24,33,44` | CONFIRMADO | Usar `inputs.release_tag` com fallback para `github.ref_name` |
| CI-09 | Token de escrita exposto ao build inteiro; checkout persiste credenciais | `android-release.yml:19-20,42-45` | CONFIRMADO | `persist-credentials: false`; split read/write |
| CI-10 | Sem `environment`/aprovação apesar da governança alegada | `android-release.yml:32-40,145-146` | CONFIRMADO | `environment: release` com reviewers |
| DEP-01 | Sem verificação de dependências, lockfile ou SBOM; OpenSSL tag vs commit sem prova | `settings.gradle.kts`; `docs/third-party.md:8`; `build-native.sh:12` | CONFIRMADO | Gradle verification/locking, SBOM, verificar tag/assinatura |
| LIC-01 | APK exclui `META-INF/{AL2.0,LGPL2.1}`; NOTICE incompleto; contradiz `third-party.md` | `app/build.gradle.kts:103-106`; `docs/third-party.md:36-37` | CONFIRMADO | Não excluir AL2.0; gerar relatório OSS |

#### Documentação

| ID | Achado | Evidência | Estado |
|---|---|---|---|
| DOC-01 | Sync: código 6; docs 5/4/3; AAD literal `mlib-sync/4` | `LibrarySync.kt:40`; `CloudSync.kt:62,200`; `PERSISTENCE-AND-SYNC.md:3,26,29,43`; `IMPLEMENTATION-AUDIT.md:217,229` | CONFIRMADO |
| DOC-02 | Schema: código 13; docs 8 | `Library.kt:18`; `architecture.md:85`; `IMPLEMENTATION-AUDIT.md:28,120` | CONFIRMADO |
| DOC-03 | `IMPLEMENTATION-AUDIT.md` desatualizado (identidade, versão, workflows) | `IMPLEMENTATION-AUDIT.md:112-117,152,226` | CONFIRMADO |
| DOC-04 | `architecture.md` com afirmações atuais falsas (“sem backend”, schema 8, formato 5, `spotygram-`, desktop a funcionar) | `architecture.md:26,85,209,240-241,494-523` | CONFIRMADO |
| DOC-05 | Política de release contraditória em `SECURITY.md`/remediação/README | `SECURITY.md:3`; `INDEPENDENT-AUDIT-REMEDIATION.md:7`; `README.md:6,69` | CONFIRMADO |
| DOC-06 | Overclaims de remediação (formato 5 “consistente”, limites 8/32, CI desktop) | `INDEPENDENT-AUDIT-REMEDIATION.md:20,21,35` | CONFIRMADO |
| DOC-07 | Privacidade incompleta (MusicBrainz/Wikipedia omitidos) | `README.md:79`; `Knowledge.kt:49,99,196,245-265` | CONFIRMADO |
| DOC-08 | `third-party.md` com linha truncada e tag/commit de OpenSSL inconsistente | `docs/third-party.md:8,55` | CONFIRMADO |

### 5.4 Decisões de design a validar (não são defeitos automáticos)

Estes itens foram apresentados na rev. 2 como defeitos. A rev. 3 reclassifica-os como **decisões de design/limitação** que exigem uma escolha explícita documentada; só passam a defeito se houver dano demonstrado.

| ID | Questão | Evidência | Estado | Ação |
|---|---|---|---|---|
| SYNC-06 | Tombstones dominam permanentemente valores vivos; não há ressurreição | `LibrarySync.kt:33-36,401-405` | CONFIRMADO (design) | Decidir ressurreição vs permanência; documentar e codificar em teste |
| SYNC-07 | `detach` migra álbuns para conta 0 mas não playlists; playlists desaparecem da vista | `LibrarySync.kt:618`; `Library.kt:306` | CONFIRMADO (design/limitação) | Decidir migrar ou preservar playlists; teste de troca de conta |

### 5.5 Observações

- **SV-OBS-1 (Content-Length):** na árvore atual, `send` usa `body.size` e o caminho 206 usa `length` (`HttpApi.kt:157,179,189-194,222-229`); não reconfirmei a divergência “Content-Length excede bytes enviados” — fica como observação a reproduzir, não como achado.
- **SV-OBS-2 (cursor JDBC):** o ciclo de vida do cursor/statement (`ServerDatabase.kt:42-49`) deve ser confirmado com teste de fuga; não foi possível provar retenção sem runtime.
- **RISCO de runtime:** Media3 `isTrusted` e visibilidade de pacotes (Android Auto); entrega do broadcast do DownloadManager por OEM; ACLs Windows/macOS não equivalentes a 0600 POSIX; corridas SV-02/SV-08 e comportamento de HEAD; tags/commits/hashes publicados e certificado real do keystore; `PRAGMA foreign_keys` por host.

---

## 6. Lacunas de teste

Os testes existentes são sobretudo de regras e formatos. Faltam, em particular:

- **CloudSync worker:** leitura/história, `download`, envio/ack, compactação, descoberta, reparação; validação de **saída** (teria apanhado SYNC-01/02/03); ida-e-volta com `art` local; remoção de playlist (SYNC-04); metadata em branco (SYNC-05); órfãos (SYNC-09).
- **Migrações:** versões 1–6/8/10/11/12, idempotência e MIG-01.
- **Conta:** `bind`/`detach`, troca de conta, tombstones/ressurreição (decisão SYNC-06).
- **Aquisição:** orquestração, revisão/crash, dedup por destino, `/cancel`, >100/2000, import de 1 GiB.
- **Servidor:** MediaCache (single-flight, refcount, sweep/evict, TTL, aliases), HttpApi (auth matrix, métodos/HEAD, 401/404/405/416, Content-Length/Range, fuga de erro), TdRouter (create/close, reutilização de id, perda), ServerPreferences/Database, ByteRanges (multi-range/case/overflow).
- **Android:** não existem `app/src/test` nem `androidTest`; sem cobertura de updater, recetor, DownloadService, intents/app-lock, Keystore, quotas, autorização de controladores.
- **Desktop:** bundle assinado positivo, tar/traversal/symlink/hardlink, downgrade, keyring.
- **CI:** `:server:test` não corre; Android não faz `assembleDebug`/lint.

**Validação de runtime em falta:** instalação em dispositivo, coexistência com Spotygram, sessão Telegram real (2FA/force-stop), CloudSync entre dois dispositivos, updater in-app, servidor em execução, revisão visual PT-PT.

---

## 7. Plano de correção priorizado

A prioridade usa a lista **BLOQ** da secção 1.1. `SV-04` é Médio e fica em P1, não em P0.

### P0 — antes de exposição ou próxima release pública

1. **SEC-01/SEC-02 + SV-01/SV-02:** bind local, token obrigatório ou gerado, sem token na query, TLS/reverse proxy; adquirir fora da thread HTTP com timeout e 503 rápido; corrigir refcount/evicção.
2. **SYNC-01/SYNC-02/SYNC-03:** sanitizador de saída único (esquemas + limites), nunca caminhos locais, rejeição não fatal; testes de ida-e-volta.
3. **SYNC-04/SYNC-05:** propagar remoções reescrevendo `order`; preservar brancos de álbum na materialização; testes de convergência.
4. **ACQ-01/ACQ-02:** persistir a revisão atomicamente; reconciliar `RUNNING`; default destination-only (ou encaminhar cópia).
5. **LIB-01:** corrigir merge transitivo + teste-ponte.
6. **REL-01/REL-02/CI-07/CI-03:** política única, trigger único, sem duplicação, sem `--clobber`, tag após build.
7. **BUILD-01:** marcador de commit/toolchain e cache sem `restore-keys` amplos.

### P1 — curto prazo

- **SV-04:** métodos HTTP/HEAD e `Allow` no 405.
- **SYNC-08/09, LIB-02/03, ACQ-03/04:** limites antes de materializar, membros órfãos, export sem caminhos, rejeições reais, retry.
- **SV-03, SV-05..SV-08, SEC-03..SEC-06:** alias por `fileId`, ByteRanges, TdRouter, chave atómica, permissões, rate-limit, health mínimo, confinamento de media.
- **CI-01/02/08/09/10, DEP-01, LIC-01:** testar `:server`, isolar segredos, concurrency pela tag, token read-only, environment, verificação/lockfile/SBOM, avisos de licença.
- **AND-01/02/03/08:** partilha só `content://` após unlock, `isTrusted` restrito, limite agregado, app-lock fail-closed.
- **SYNC-06/SYNC-07:** decidir e documentar a política (tombstones, `detach`).

### P2 — qualidade e coerência

- **I18N-01/02, PRIV-01, KNW-01/02:** sentinelas/literais, divulgação, validação de relevância, cache limitada.
- **DOC-01..08:** corrigir schema/formato/identidade/workflows/releases/desktop/privacidade.
- **TEST-01 e lacunas da secção 6:** fixtures de bundle assinado, testes de sync worker, migrações e Android.
- **AND-05/06/07/09, DESK-01..03, ART-01, UPD-01:** endurecimento incremental.
- **LIC-02, CI-04/05/06/11, THEME-01, SV-09..SV-12, SYNC-10/11, MIG-01, ACQ-05, SEC-07.**

### P3 — manutenção

- Centralizar constantes de versão, fixar toolchain, limpar código morto (ex.: `botTurnFinished` sempre `true`), documentação histórica onde aplicável.

---

## 8. Recomendação final

O MLib tem base e ambição para ser sólido. Os problemas não são de arquitetura, mas de **garantia**: várias funções centrais (sync, aquisição, servidor, release) funcionam no caminho feliz e falham em convergência, crash, concorrência e governança.

Ordem recomendada, sem introduzir novos IDs:

1. **Não expor o servidor** enquanto os itens de servidor de **BLOQ** (SEC-01, SEC-02, SV-01, SV-02) não estiverem corrigidos.
2. **Não promover o CloudSync multi-dispositivo** como concluído até SYNC-01, SYNC-02, SYNC-04 e SYNC-05 estarem corrigidos e testados.
3. **Fechar a governança de release** (REL-01, REL-02, CI-07, BUILD-01) para que a cadeia de entrega corresponda ao que o README promete.
4. **Fechar aquisição e dados locais** (ACQ-01, ACQ-02, LIB-01).
5. **Adicionar testes de saída de sync, convergência, revisão/crash, servidor HTTP e Android** — os buracos que mais explicam os achados.
6. **Só depois** avançar com Waves e o servidor Wave 2.

Com estes passos, o MLib passa de “projeto pessoal promissor com riscos materiais” para “base sólida e verificável”. A publicação como “avaliação independente” continua a exigir uma revisão por terceiros.

---

## Anexo A — Verificação por amostragem

- **Contagens diretas (A1):** `grep -c '<string '` devolve **712** em `shared/src/main/res/values/strings.xml` e **712** em `values-pt-rPT/strings.xml`; `grep 'uses:' .github/workflows/*.yml | wc -l` devolve **20** (android-release 6, auto-version 1, desktop 5, baseline 8). Ambos verificados por contagem, não por estimativa.
- **Reconfirmado diretamente na árvore atual:** `ServerConfig.kt:20` (`0.0.0.0`), `HttpApi.kt:200` (aberto sem token), `LibrarySync.kt:453` (`art` cru) e `:132-134` (allowlist do recetor), `CloudSync.kt:564-579` (rethrow que aborta), `Library.kt:823` (preservação local de brancos) vs `:840-841` (metadata cru) e `LibrarySync.kt:820-821` (aplica sem condicionais), `Library.kt:1374-1386` (remoção só de `member`) vs `LibrarySync.kt:931-940` (usa `order` ignorando remoções), `Library.kt:926-935` (merge transitivo), `Library.kt:594-601` (prune omite álbuns), `MusicAcquisition.kt:1214-1220,1306-1309` (dedup cross-source) e `:181,515-526` (revisão em memória), `MediaCache.kt:41-62,84-93,97-107,119-131` (refcount/poll 120 s), `HttpApi.kt:22,131` (8 threads, `runBlocking`), `tools/build.sh:12-14` e `build-native.sh:43-44` (skips sem marca), `android-release.yml:4-6,145-155` (tag push publica, `--clobber`, cache `restore-keys`) e `auto-version-release.yml:23-30,112-128` (gate separado, push + dispatch).
- **Alterações nos pontos verificados:** **não detetei alterações** nos pontos listados acima. Não houve `git diff` completo nem análise de histórico; a afirmação não é global.
- **Não verificável offline:** tags/commits/hashes publicados, execução do CI, certificado real do keystore, comportamento em dispositivo/rede, ACLs não-POSIX, e a correspondência `openssl-3.5.6` ↔ commit.
- **Coordenação RC0b:** as correções de documentação `DOC-01..08` estão a ser aplicadas em paralelo (RC0b). As referências `DOC-*` deste relatório refletem a revisão auditada (rev. 2); passam a `CORRIGIDO` no registo apenas após verificação da documentação alinhada.

## Anexo B — Achados baixos / informativos

| ID | Achado | Evidência | Estado |
|---|---|---|---|
| SV-09 | Preferências repõem permissões e podem reportar sucesso sem gravar | `ServerPreferences.kt:38,41-55` | CONFIRMADO |
| SV-10 | Índice `tracks_profile` colide com nome existente e pode nunca ser criado; `profile_id` fica sem índice | `ServerPlatform.kt:88-90`; `Library.kt:148` | RISCO (inferência; confirmar com `PRAGMA index_list`) |
| SV-11 | Chave de sync escrita de forma não atómica; `decode` pode lançar | `ServerPlatform.kt:104-116` | CONFIRMADO |
| SV-12 | Executor HTTP criado em `HttpApi` nunca é desligado em `stop()` (primário; ver SV-OBS-1/2) | `HttpApi.kt:22,35-37` | CONFIRMADO |
| SYNC-10 | `mergeTracks` deixa downloads/progresso órfãos e não herda progresso | `Library.kt:1278-1288` | CONFIRMADO |
| SYNC-11 | Constantes de versão dispersas (`FORMAT=6`, AAD `4`, magic `MLIB4`) | `LibrarySync.kt:40`; `CloudSync.kt:62,200`; `SyncCrypto.kt:8-10` | CONFIRMADO |
| UPD-01 | Throttle de verificação de updates lê `lastSuccess` mas nunca o usa | `AppUpdates.kt:61-67` | CONFIRMADO |
| ART-01 | `AutoLibrary` deixa data URIs contornarem limites; LRU estático até ~128 MB | `AutoLibrary.kt:58-63,286-319` | CONFIRMADO |
| AND-04 | versionCode não ligado ao mapeamento de `asset.version` (impacto limitado pela verificação de assinante) | `UpdateInstaller.kt:315-322`; `app/build.gradle.kts:15` | CONFIRMADO |
| AND-10 | Base de dados local não cifrada em repouso (chave Keystore só para TDLib) | `Library.kt:18`; `AndroidPlatform.kt:121-147`; `Telegram.kt:380-392` | CONFIRMADO |
| AND-11 | Capa de álbum/playlist manipulada pode causar leitura de ficheiro local | `AutoLibrary.kt:286-306`; `LibrarySync.kt:168-172,190-193` | RISCO |
| AND-12 | Aritmética de página/artwork pode fazer crash do serviço (DoS de controlador) | `PlaybackService.kt:114-119,155-160,348` | RISCO |
| AND-13 | Ficheiros temporários de update/export órfãos | `UpdateInstaller.kt:26,50-58,350-356`; `SettingsSheet.kt:158-166` | CONFIRMADO |
| THEME-01 | `values-night` define `Theme.Spotygram` mas o manifest usa `Theme.MLib`; tema noturno nunca aplica | `values-night/styles.xml:2`; `AndroidManifest.xml` | CONFIRMADO |
| DESK-01 | Updater desktop não exige versão estritamente mais recente | `DesktopUpdater.kt:92-101` | CONFIRMADO |
| DESK-02 | Bibliotecas nativas carregadas sem verificação de integridade | `DesktopNative.kt:111-120`; `TdRouter.kt:24-35` | CONFIRMADO |
| DESK-03 | Workflow desktop desativado usa `SPOTYGRAM_STATE` obsoleto | `desktop.yml:46,67` | CONFIRMADO |
| CI-04 | Reutilização de release existente com `--clobber` torna assets mutáveis (consolidado em REL-02) | `android-release.yml:148-155` | CONFIRMADO |
| CI-05 | Toolchain de build não fixada em todos os pontos (apt/platform-tools; sobreposição com CI-11) | `android-release.yml:53-59`; `build-native.sh` | RISCO |
| CI-06 | `release_tag` é validado depois do checkout/indexação, não antes de resolver o ref | `android-release.yml:42-45,64-66` | RISCO |
| CI-11 | Toolchain não fixada (apt/platform-tools) e sem `SOURCE_DATE_EPOCH` | `android-release.yml:53-59`; `build-native.sh` | CONFIRMADO |
| LIC-02 | `Copy` de licenças nativas não falha se o ficheiro faltar | `app/build.gradle.kts:26-33` | CONFIRMADO |
| TEST-01 | Teste “fail-closed” do `SignedBundle` não chega à verificação de chave; sem teste positivo | `SignedBundleTest.kt:38-63` | CONFIRMADO |
| MIG-01 | `createAlbumStorage` não adiciona `account` a tabela `albums` pré-existente (robustez condicional) | `Library.kt:124-132`; teste remove tabelas `LibraryMigrationTest.kt:21-25` | RISCO |
| SEC-07 | Password 2FA lida com `readLine()` que ecoa | `ServerMain.kt:120-129` | CONFIRMADO |
| ACQ-05 | Canal `Telegram.updates` ilimitado | `Telegram.kt:41,112-165` | CONFIRMADO |

## Anexo C — Exclusões e limitações

- Revisão estática em três passagens; sem build, testes, dispositivo, Telegram real ou servidor em execução.
- Fora de âmbito: bot MCat de terceiros, licenciamento jurídico de artwork, internals do TDLib e Waves de produto 2+.
- Severidade de itens dependentes de runtime marcada como **RISCO**.
- Não substitui revisão de segurança dedicada nem testes de aceitação em dispositivo.
- Não avalia juridicamente licenciamento de artwork ou do bot de terceiros.
