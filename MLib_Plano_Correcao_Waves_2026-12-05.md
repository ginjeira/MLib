# MLib — Plano de Correção por Waves

**Data:** 05-12-2026
**Versão:** 1.0
**Fontes:** `MLib_Avaliacao_Independente_2026-12-05.md` (rev. 2) + `MLib_Avaliacao_do_Relatorio_2026-12-05.md`
**Natureza:** plano de remediação (código, configuração, CI e documentação). Não é uma nova auditoria.
**Estado:** proposta para aprovação; as estimativas são relativas e indicativas.

> Este documento é a **fonte única de verdade** para a remediação. Se um achado não estiver na matriz de rastreabilidade (secção 5), deve ser registado aqui antes de ser corrigido. As “Waves” deste plano são **waves de correção (RC)** e não se confundem com as Waves de produto/servidor do projeto.

---

## 1. Objetivo e princípios

**Objetivo:** levar o MLib de “base promissora com riscos materiais” a “base sólida e verificável”, sem perder a arquitetura local-first nem introduzir regressões.

Princípios que governam todas as waves:

1. **Verdade primeiro (truth-first):** nenhuma correção avança sobre documentação que não corresponda ao código; o relatório de avaliação é corrigido antes de ser usado como guia.
2. **Fail-closed:** na dúvida, negar acesso/instalação/sync em vez de abrir; o caminho seguro é o default.
3. **Test-first nos críticos:** cada achado Crítico/Alto fecha com um teste que falharia antes da correção.
4. **Registo único:** cada achado tem um ID, severidade, estado (`ABERTO/CONFIRMADO/RISCO/CORRIGIDO/ACEITE`), wave e teste de aceitação.
5. **Design não é bug:** decisões deliberadas (ex.: tombstones permanentes) são documentadas e aceites explicitamente, não “corrigidas” por reflexo.
6. **Sem release pública até aos gates:** RC0–RC3 são pré-condição de uma release; RC4–RC6 completam a qualidade.

---

## 2. Âmbito

**Incluído:** código Android/shared/desktop/server, build Gradle, workflows CI, tooling nativo, documentação do projeto e o próprio relatório de avaliação.

**Excluído:** comportamento em runtime não reproduzível offline, infraestrutura de terceiros (TDLib internals), licenciamento jurídico de artwork, e as Waves de produto/servidor futuras (Wave 2+). O bot MCat de terceiros não é auditado.

**Limitação base:** não houve build, testes, dispositivo, sessão Telegram real nem servidor em execução; os testes de aceitação abaixo são o que falta para converter achados estáticos em garantias.

---

## 3. Visão geral das waves

| Wave | Nome | Objetivo | Achados principais | Gate de saída | Esforço |
|---|---|---|---|---|---|
| **RC0** | Verdade e governança | Corrigir relatório e documentação; criar registo único; decidir política de release | A1–A6, B1–B6, C1–C5, D1–D5, E1–E6, DOC-01..08 | Documentos alinhados com o código; matriz completa | S (2–4 d) |
| **RC1** | Fechar o servidor | Tornar o servidor seguro por omissão e resistente a DoS | SEC-01..07, SV-01..12 | Auth/DoS/paths testados; bind local | M (5–8 d) |
| **RC2** | Integridade de release | Releases reproduzíveis, imutáveis e verificáveis | REL-01/02, CI-01..11, DEP-01, LIC-01/02, BUILD-01 | Duas builds da mesma tag com hashes iguais; CI completo | M (5–8 d) |
| **RC3** | Convergência do CloudSync | Sync converge; sem envenenamento, sem perda de remoções/metadados | SYNC-01..11, LIB-02/03 | Testes de convergência a dois dispositivos | L (6–10 d) |
| **RC4** | Aquisição e dados locais | Aquisição fiável e não destrutiva; dedup conforme documentado | ACQ-01..05, LIB-01, MIG-01 | Crash/retry/dedup/álbum testados | M (4–7 d) |
| **RC5** | Segurança Android | Reduzir superfície e falhar fechado | AND-01..13, THEME-01 | Checklist de componentes/intents/updater | M (5–8 d) |
| **RC6** | Testes, privacidade e manutenção | Fechar lacunas transversais e polir | TEST-01, KNW-01/02, I18N-01/02, PRIV-01, ART-01, UPD-01, DESK-01..03 | Cobertura crítica + CI gates + divulgação | M (4–8 d) |

**Total indicativo:** ~31–53 pessoa-dias, sem contar revisão externa. Sequência mínima para release: **RC0 → RC1 → RC2 → RC3**.

### Marcos

- **M1 “Seguro para rede”:** RC0 + RC1.
- **M2 “Release confiável”:** RC2.
- **M3 “Sync confiável”:** RC3.
- **M4 “Uso diário robusto”:** RC4 + RC5.
- **M5 “Publicável”:** RC6 + revisão externa.

---

## 4. Waves em detalhe

### RC0 — Verdade e governança (documentação, não código)

**Objetivo:** eliminar a distância entre o que a documentação afirma e o que o código garante; corrigir o próprio relatório; criar o registo canónico de achados.

| Tarefa | Achados | Ação | Critério de aceitação |
|---|---|---|---|
| RC0.1 | A1–A6, B1–B6, C1–C5, D1–D5, E1–E6 | Publicar **rev. 3** do relatório: resolver `CI-07`/`REL-02`, unificar bloqueadores, rubrica de severidade, etiquetas `CONFIRMADO/RISCO`, mapa de cobertura/exclusões, change log, qualificar números (712/20) e a afirmação de “código inalterado”, reclassificar `SYNC-06/07` como design, mover `SV-04` para P1, dividir `SV-12`, reauditar linhas | Relatório rev. 3 sem IDs órfãos; lista de bloqueadores única; 100% dos achados com estado |
| RC0.2 | DOC-01..08 | Alinhar documentação do projeto: sync **v6** (e nota do AAD `mlib-sync/4`), schema **13**, política de release única, desktop fail-closed, fontes de privacidade (MusicBrainz/Wikipedia), `IMPLEMENTATION-AUDIT`, `architecture.md`, `DECISIONS`, `third-party`, `usage` | `grep` de “v5/v4/v3”, “schema 8”, “SPOTYGRAM_STATE”, “spotygram-” não encontra afirmações atuais falsas |
| RC0.3 | REL-01, DOC-05 | **Decidir a política de release** (manual com aprovação vs push de tag) e escrevê-la num único sítio; remover frases contraditórias | README, SECURITY, build, roadmap e remediação dizem a mesma coisa |
| RC0.4 | todos | Criar `docs/mlib/FINDINGS.md`: ID, severidade, estado, evidência, wave, teste, decisão de risco aceite | Matriz completa e ligada a este plano |
| RC0.5 | C1–C3 | Definir rubrica de severidade e **Definition of Done** (secção 8) | Rubrica publicada e aplicada na rev. 3 |
| RC0.6 | E1–E3 | Adicionar sumário executivo tabular e reduzir duplicação; mover Baixos/Info para apêndice | Relatório com sumário navegável |

**Gate RC0:** documentos alinhados com o código; relatório rev. 3 aprovado; registo completo. Não altera comportamento de produção.

---

### RC1 — Fechar o servidor (exposição, DoS e robustez HTTP)

**Objetivo:** o servidor deve ser seguro por omissão e resistente a abuso, mesmo com token.

| Tarefa | Achados | Ação | Teste de aceitação |
|---|---|---|---|
| RC1.1 | SEC-01 | Default `127.0.0.1`; token obrigatório ou gerado e impresso uma vez; falhar sem token; bind não público | Teste: arranque sem token falha; bind em loopback |
| RC1.2 | SEC-02 | Só `Authorization: Bearer`; remover `?token=`; TLS/reverse proxy; não anunciar `http://` | Teste: token na query → 401; anúncio sem `http://` |
| RC1.3 | SV-01 | Adquirir fora da thread HTTP; timeout/cancelamento; 503 rápido; executor limitado e fila limitada | Teste de carga: 8+ streams não esgotam workers |
| RC1.4 | SV-02 | Refcount atómico/sob lock único; evicção só após reclamar idle | Teste de stress: sem use-after-evict e sem leitura perdida |
| RC1.5 | SV-03 | Cache/mutex por `fileId`; refcount por ficheiro antes de `deleteFile` | Teste com tracks alias |
| RC1.6 | SV-04 | Só GET/HEAD; 405 com `Allow`; HEAD sem corpo; `-1` no Content-Length | Teste HTTP por método/HEAD |
| RC1.7 | SV-05 | 500 genérico; detalhe só no log | Teste: erro não expõe path/SQL |
| RC1.8 | SV-06 | ByteRanges: unit case-insensitive, multi-range, clamp de overflow, 416 só se nada satisfazível | Testes de ranges RFC 9110 |
| RC1.9 | SV-07 | Registar fila antes de ativar routing; remover na close; token de geração; fila limitada | Teste create/close/reuse |
| RC1.10 | SV-08, SV-11 | Criar chaves com `O_EXCL` 0600, temp+fsync+rename; falhar em chave inválida | Teste de dois processos/corrupção |
| RC1.11 | SEC-03 | Diretório 0700, ficheiros 0600; verificação de modo | Teste de permissões |
| RC1.12 | SEC-04 | Rate-limit, limite de downloads concorrentes, cancelamento | Teste de abuso |
| RC1.13 | SEC-05 | `/healthz` só liveness; diagnóstico restrito | Teste: sem contagens/estado |
| RC1.14 | SEC-06 | Canonicalizar `Track.path` e exigir prefixo sob raízes de media | Teste de path traversal |
| RC1.15 | SV-09, SV-10, SV-12, SEC-07 | Preferências com modo correto; índice distinto; `Content-Length` correto; executor fechado; cursor JDBC sempre fechado; `readPassword` | Testes de esquema e de ciclo de vida |

**Gate RC1:** matriz de auth verde; teste de DoS verde; path confinement; nenhuma rota pública de dados; servidor executável sem aviso de abertura.

---

### RC2 — Integridade de release e supply chain

**Objetivo:** uma tag corresponde a bytes reproduzíveis e imutáveis, sem bypass de aprovação e sem binários obsoletos.

| Tarefa | Achados | Ação | Teste de aceitação |
|---|---|---|---|
| RC2.1 | REL-01 | Política única; publicação só via gate aprovado (environment) | Push de tag sem gate não publica |
| RC2.2 | REL-02, CI-07 | Um único trigger; sem duplicação; remover `--clobber`; releases imutáveis | Duas execuções não produzem assets diferentes |
| RC2.3 | CI-03 | Build/verificar antes de criar tag; apagar tag em falha | Falha de build não deixa tag pública |
| RC2.4 | CI-08 | Concurrency por `inputs.release_tag || github.ref_name` | Dispatch e tag não correm em paralelo |
| RC2.5 | CI-09, CI-02 | `persist-credentials: false`; separar build (read) de publish (write); segredos só no job de assinatura | Nenhum passo de build acede a segredos |
| RC2.6 | CI-10 | `environment: release` com reviewers; segredos scoped | Release exige aprovação humana |
| RC2.7 | BUILD-01 | Marcador commit+toolchain; reconstruir em mismatch; remover `restore-keys` amplos; chave inclui commits/NDK/toolchain | Mudar pin força rebuild nativo |
| RC2.8 | CI-01 | CI corre `:server:test`, `:app:assembleDebug` e lint | Baseline falha se servidor/testes quebrarem |
| RC2.9 | CI-04, CI-05, CI-06, CI-11 | Assets imutáveis; toolchain fixa; validar `release_tag` antes do checkout; `SOURCE_DATE_EPOCH` | Release reprodutível two-run |
| RC2.10 | DEP-01 | Gradle verification/lockfile/SBOM; verificar tag/assinatura do OpenSSL | Build falha com dependência não verificada |
| RC2.11 | LIC-01/02 | Não excluir `AL2.0`/`LGPL2.1`; gerar relatório OSS; `Copy` falha se faltar licença | APK contém avisos exigidos |

**Gate RC2:** duas builds da mesma tag com SHA-256 idênticos; CI completo verde; SBOM e attestation; release sem segredos expostos.

---

### RC3 — Convergência do CloudSync e integridade de dados sincronizados

**Objetivo:** o sync converge entre dispositivos, não aceita caminhos locais e não perde remoções/metadados.

| Tarefa | Achados | Ação | Teste de aceitação |
|---|---|---|---|
| RC3.1 | SYNC-01, SYNC-02, SYNC-03 | Sanitizador de saída único (esquemas + limites) para `art`/`cover`; nunca caminhos locais; rejeição de registo inválido não fatal | Round-trip com `art` local; capa `http/data`; nenhum path no payload |
| RC3.2 | SYNC-04 | `removeFromPlaylist` reescreve `order`; materialização aplica remoções com relógio | Dois dispositivos: remoção converge |
| RC3.3 | SYNC-05 | Metadata de álbum a partir da linha efetiva; preservar brancos na materialização | Atualização local com brancos não apaga remoto |
| RC3.4 | SYNC-06 | **Decidir** ressurreição vs permanência; documentar e testar a política | Teste codifica a decisão (não “bug”) |
| RC3.5 | SYNC-07 | `detach` trata playlists (migrar ou preservar); teste de troca de conta | Playlists não desaparecem sem intenção |
| RC3.6 | SYNC-08 | Limitar/estimar antes de materializar; chunking/streaming | Teste de memória com snapshot grande |
| RC3.7 | SYNC-09 | Filtrar IDs de `order` contra `tracks`; incluir `order` no conjunto retido; limpar órfãos | Sem membros órfãos; snapshot retém referências |
| RC3.8 | SYNC-10 | `mergeTracks` limpa/transfere `downloads` e `playback_progress` | Teste de merge sem órfãos e com progresso |
| RC3.9 | SYNC-11 | Centralizar constantes (FORMAT=6, caption, AAD); documentar AAD histórico | Um único símbolo; teste de compatibilidade |
| RC3.10 | LIB-02, LIB-03 | `pruneProfilePreviews` inclui `album_tracks`; export sem `path/file_key/chat/message` e em IO | Teste de prune e de conteúdo do export |

**Gate RC3:** testes de convergência a dois dispositivos, round-trip com artwork local, remoção/metadados, órfãos e limite de memória — todos verdes; documentação de formato alinhada (RC0).

---

### RC4 — Aquisição, álbuns e dados locais

**Objetivo:** aquisição recuperável e não destrutiva; dedup coerente com o documentado.

| Tarefa | Achados | Ação | Teste de aceitação |
|---|---|---|---|
| RC4.1 | ACQ-01 | Persistir revisão atomicamente com o job; reconciliar `RUNNING`; só remover após rejeição | Crash durante revisão → retoma sem órfãos |
| RC4.2 | ACQ-02 | Default `destination_only = true` ou encaminhar cópia quando só existe fora do destino | Teste: destino recebe áudio |
| RC4.3 | ACQ-03 | Verificar `deleteMessages`; indexar só confirmados; reportar falhas reais | Rejeição falhada não aparece como sucesso |
| RC4.4 | ACQ-04 | Guardar títulos falhados com a revisão; expor retry | Retry de falhas parciais funciona |
| RC4.5 | ACQ-05 | Canal `updates` limitado/coalescente | Teste de pico sem crescimento ilimitado |
| RC4.6 | LIB-01 | Compatibilidade par-a-par ou chave exata; “sem ano” como grupo distinto | Teste-ponte 1998 → sem ano → 2024 |
| RC4.7 | MIG-01 | `createAlbumStorage` robusto a `albums` pré-existente sem `account` | Teste de migração com tabela pré-existente |

**Gate RC4:** testes de crash/retry/dedup/álbum/migração verdes; nenhuma operação destrutiva sem teste de regressão.

---

### RC5 — Segurança e robustez Android

**Objetivo:** reduzir a superfície exportada e falhar fechado em intents, lock, updater e controladores.

| Tarefa | Achados | Ação | Teste de aceitação |
|---|---|---|---|
| RC5.1 | AND-01, AND-03 | Partilha só `content://` com grant, validar MIME, importar após unlock, quota agregada | Teste de intent pré-auth e quota |
| RC5.2 | AND-02 | Não aceitar `isTrusted` cegamente; system/own + allowlist; comandos limitados | Teste de controller não autorizado |
| RC5.3 | AND-08 | App-lock fail-closed; exigir `isDeviceSecure` para ativar; re-checar em `onStart` | Dispositivo sem PIN não mostra conteúdo |
| RC5.4 | AND-04, AND-06 | versionCode ligado ao mapeamento; instalação via `PackageInstaller`/`setPackage` | Teste de update válido/inválido |
| RC5.5 | AND-05, AND-11, AND-12 | Artwork por content URI/data; allowlist de capas; clamp de página/artwork | Teste de artwork e de página |
| RC5.6 | AND-07, AND-10 | Keystore com `setUnlockedDeviceRequired` + rotação; decidir cifra da BD ou documentar FBE | Teste de Keystore/cifra |
| RC5.7 | AND-09, AND-13, THEME-01 | Clipboard sensível; limpar temporários; corrigir nome do tema noturno | Testes/verificação de recursos |

**Gate RC5:** checklist de componentes exportados, intents, updater, lock e controladores; nenhum caminho pré-auth para dados/importação.

---

### RC6 — Testes, privacidade, i18n, desktop e manutenção

**Objetivo:** fechar lacunas transversais e impedir regressões.

| Tarefa | Achados | Ação | Teste de aceitação |
|---|---|---|---|
| RC6.1 | TEST-01 + lacunas §6 | Fixtures de `SignedBundle` (positivo/negativo); testes de sync worker, migrações, servidor HTTP, desktop, Android | Cobertura crítica definida e verde |
| RC6.2 | KNW-01/02 | Validar relevância (score/artista/título); limitar summary/total; temp+rename; mutex/SQLite | Testes de cache e de resultados |
| RC6.3 | PRIV-01 | Divulgar MusicBrainz/Wikipedia; limitar/streaming; throttle; cache negativa | Divulgação atualizada; resposta limitada |
| RC6.4 | I18N-01/02 | Remover sentinela PT e literais; teste de literais | Build EN sem PT; paridade de chaves |
| RC6.5 | ART-01, UPD-01 | Limites de data URI antes do decode; LRU libertado; throttle de updates | Testes de memória/throttle |
| RC6.6 | DESK-01..03 | Monotonicidade de versão; integridade de nativas; remover `SPOTYGRAM_STATE` | Testes de bundle/downgrade |
| RC6.7 | docs históricos | Banners “histórico” onde aplicável; limpar código morto (`botTurnFinished`) | Documentação sem ambiguidade |

**Gate RC6:** cobertura crítica no CI; divulgação de privacidade atualizada; sem código morto/legado enganador.

---

## 5. Matriz de rastreabilidade

**Documento (RC0):** A1–A6, B1–B6, C1–C5, D1–D5, E1–E6, DOC-01..08.

| Wave | Achados |
|---|---|
| **RC0** | A1–A6, B1–B6, C1–C5, D1–D5, E1–E6, DOC-01, DOC-02, DOC-03, DOC-04, DOC-05, DOC-06, DOC-07, DOC-08 |
| **RC1** | SEC-01, SEC-02, SEC-03, SEC-04, SEC-05, SEC-06, SEC-07, SV-01, SV-02, SV-03, SV-04, SV-05, SV-06, SV-07, SV-08, SV-09, SV-10, SV-11, SV-12 |
| **RC2** | REL-01, REL-02, CI-01, CI-02, CI-03, CI-04, CI-05, CI-06, CI-07, CI-08, CI-09, CI-10, CI-11, DEP-01, LIC-01, LIC-02, BUILD-01 |
| **RC3** | SYNC-01, SYNC-02, SYNC-03, SYNC-04, SYNC-05, SYNC-06, SYNC-07, SYNC-08, SYNC-09, SYNC-10, SYNC-11, LIB-02, LIB-03 |
| **RC4** | ACQ-01, ACQ-02, ACQ-03, ACQ-04, ACQ-05, LIB-01, MIG-01 |
| **RC5** | AND-01, AND-02, AND-03, AND-04, AND-05, AND-06, AND-07, AND-08, AND-09, AND-10, AND-11, AND-12, AND-13, THEME-01 |
| **RC6** | TEST-01, KNW-01, KNW-02, PRIV-01, I18N-01, I18N-02, ART-01, UPD-01, DESK-01, DESK-02, DESK-03 |

**Notas de reconciliação:**
- **CI-07** passa a ser definido no registo como “publicação duplicada por push+dispatch” e fica coberto por RC2.2 (não é um ID órfão).
- **REL-01** (gate contornável) e **REL-02** (duplicação/`--clobber`/mutabilidade) passam a ser achados distintos.
- `SYNC-06` e `SYNC-07` são tratados como **decisão de design** a validar, não automaticamente como defeito.
- `SV-04` é Médio: fica em RC1 por estar no mesmo caminho do servidor, mas **não** é gate de release (ver secção 7).

---

## 6. Dependências e conflitos de ficheiros

**Ordem recomendada:**

1. **RC0** primeiro (documentos/registo). É pré-requisito de tudo; não altera código de produção.
2. Depois, em paralelo: **RC1** (server), **RC2** (CI/build), **RC3** (shared/sync), **RC5** (app).
3. **RC4** depois de RC3 para `Library.kt` (evitar conflito), ou com um único dono de `Library.kt` durante as duas waves.
4. **RC6** por último (testes transversais e polimento), alimentado pelos testes criados em RC1–RC5.

**Sobreposição de ficheiros a coordenar:**

| Ficheiro | Waves | Risco |
|---|---|---|
| `Library.kt` | RC3 (LIB-02/03), RC4 (LIB-01, MIG-01) | Conflito de edição; sequenciar ou dono único |
| `LibrarySync.kt` | RC3 (quase tudo), RC0 (constantes/docs) | Sequenciar RC3 após RC0 |
| `MusicAcquisition.kt` | RC4 | Isolado |
| `server/**` | RC1 | Isolado |
| `.github/workflows/**` | RC2 | Isolado |
| `app/**` | RC5 | Isolado |
| `build.gradle.kts`, `tools/**` | RC2 | Isolado |
| docs | RC0, RC6 (banners) | RC0 primeiro |

**Regra prática:** um ficheiro tem **um dono por wave**; mudanças cruzadas passam por PR pequeno e review.

---

## 7. Gates de release e rollout

### Checklist de gate (todos obrigatórios para release pública)

- [ ] **G0 (RC0):** relatório rev. 3 e docs alinhados; registo completo.
- [ ] **G1 (RC1):** servidor fail-closed; auth matrix, DoS e path confinement verdes.
- [ ] **G2 (RC2):** release reprodutível two-run; CI completo; sem segredos no build; SBOM.
- [ ] **G3 (RC3):** convergência de sync (art local, remoções, metadados, órfãos, memória) verde.
- [ ] **G4 (RC4):** aquisição crash/retry/dedup/álbum/migração verdes.
- [ ] **G5 (RC5):** checklist Android (exports/intents/lock/updater/controladores) verde.
- [ ] **G6 (RC6):** cobertura crítica, privacidade e i18n fechados.
- [ ] Nenhum **Crítico** ou **Alto** aberto sem “risco aceite” documentado.
- [ ] Changelog e notas de release sem overclaims.

### Estratégia de versionamento

- Correções internas: `0.1.43-rcN`.
- **M1 (RC0+RC1):** `0.1.43-rc1` (uso local, sem exposição).
- **M2 (RC2):** `0.1.43-rc2` (release reproduzível, ainda não pública).
- **M3 (RC3):** `0.1.43-rc3` (sync confiável).
- **M4 (RC4+RC5):** `0.1.43-rc4` (uso diário robusto).
- **M5 (RC6):** `0.1.43` (candidata a pública, após revisão externa).

**Regra:** nenhuma release pública antes de **G0–G3**.

---

## 8. Definition of Done (por tarefa)

Uma tarefa só fecha quando:

1. **Código** corrigido e revisto.
2. **Teste de regressão** que falharia antes (para Crítico/Alto; recomendado para os restantes).
3. **Documentação** atualizada (incluindo `FINDINGS.md` e, se aplicável, `DOC-*`).
4. **Estado no registo** atualizado (`CORRIGIDO`/`ACEITE`).
5. **Changelog** da wave atualizado.
6. **Sem regressão** no CI (`:server:test`, app build/lint, desktop tests).

**Rubrica de severidade (canónica):**

| Severidade | Definição |
|---|---|
| **Crítico** | Exposição remota não autenticada, perda irreversível de dados ou execução de código não confiável |
| **Alto** | Quebra de função central, integridade de release, ou perda de dados recuperável mas material |
| **Médio** | Impacto limitado/condicional, robustez ou segurança secundária |
| **Baixo/Info** | Qualidade, manutenção, documentação, risco residual aceite |

**Política de risco aceite:** um achado Alto pode ficar aberto apenas com justificação escrita, mitigação temporária, owner e data de revisão.

---

## 9. Riscos do plano

- **Scope creep:** RC0 pode crescer para “reescrever docs”. Limitar a corrigir afirmações falsas e o registo.
- **Drift durante as correções:** corrigir código sem atualizar docs reintroduz o problema. O DoD obriga a atualizar docs.
- **Falta de infraestrutura de teste:** sem testes de servidor/Android, os gates não são verificáveis. RC2.8 e RC6.1 são pré-requisitos de confiança.
- **Decisões de produto pendentes:** política de release, ressurreição de tombstones, dedup por destino e cifra da BD exigem decisão do owner em RC0/RC3/RC4/RC5.
- **Native cache:** BUILD-01 pode exigir rebuild longo; planear janela e cache por commit.
- **Conflito em `Library.kt`:** RC3/RC4 devem ser sequenciados ou ter dono único.

---

## 10. Change log

| Versão | Data | Alteração |
|---|---|---|
| 1.0 | 05-12-2026 | Plano inicial a partir da rev. 2 do relatório e da avaliação do relatório; reconciliação de `CI-07`/`REL-01`/`REL-02`; waves RC0–RC6, gates e matriz |

---

## 11. Estado de execução

**Data:** 05-12-2026
**Versão consolidada:** 0.1.43 (local; tag criada sem push/publicação)

| Wave | Âmbito | Estado |
|---|---|---|
| RC0 | Verdade e governança (A/B/C/D/E, DOC-01..08) | **CONCLUÍDA** |
| RC1 | Servidor (SEC-01..07, SV-01..12) | **CONCLUÍDA** |
| RC2 | Integridade de release (REL, CI, DEP, LIC, BUILD) | **CONCLUÍDA** |
| RC3 | Convergência do CloudSync (SYNC, LIB) | **CONCLUÍDA** |
| RC4 | Aquisição e dados locais (ACQ, LIB-01, MIG) | **CONCLUÍDA** |
| RC5 | Segurança Android (AND-01..13, THEME-01) | **CONCLUÍDA** com verificação estática |
| RC6 | Testes, privacidade, i18n, desktop e manutenção | **CONCLUÍDA** |

**Verificação final (05-12-2026):**

- `:server:test` — **52 testes** verdes.
- `:desktop:test` — **210 testes** verdes.
- `--dependency-verification=strict` — passa.
- `./gradlew help` — passa.
- Build Android — **não executado** (sem SDK/NDK neste ambiente).

**Risco residual:** runtime Android, Telegram/TDLib reais e execução real de CI/release continuam por validar. A publicação de 0.1.43 requer build Android em CI com SDK antes de qualquer release.

---

## 12. Pós-verificação 0.1.44

**Data:** 06-12-2026
**Versão:** 0.1.44 (patch consolidado; tag local)

Achados descobertos após a consolidação 0.1.43 e corrigidos no patch 0.1.44:

1. **UI-01** — Início ignorava `hide_duplicates` em "Adicionadas recentemente"; passa a aplicar `library.duplicates.view` ao conjunto tocável (`HomeScreen.kt` / `SpotygramUI.kt`).
2. **UI-02** — Mosaico de playlist mostrava o nome duas vezes e nenhuma imagem; passa a mostrar o nome uma vez e a capa/arte da primeira faixa, com fallback de género (`HomeScreen.kt`).
3. **BUILD-02** — Erro de compilação em `MainActivity` por `ClipData.Item.description`; passa a usar o MIME da `ClipDescription` (`MainActivity.kt`).
4. **BUILD-03** — Digest das dependências do desktop devolvia bytes comparados com hex; passa a `hexdigest` + `base64→hex` para a integridade TDLib (`tools/desktop-dependencies.py`).
5. **LINT-01** — `MissingIntentFilterForMediaSearch`; adicionada `MEDIA_PLAY_FROM_SEARCH` ao `PlaybackService` (`AndroidManifest.xml`).
6. **LINT-02** — `WrongConstant` no `PlaybackService`; passa a `SessionError.ERROR_BAD_VALUE`.
7. **LINT-03** — `StateFlowValueCalledInComposition` na `AcquisitionSheet`; passa a `collectAsStateWithLifecycle`.

**Baseline verde:** Android `assembleDebug` + `lintDebug`, `:server:test` (**52 testes**), `:desktop:test` (**210 testes**) e imagem desktop. `--dependency-verification=strict` e `./gradlew help` passam. Detalhe canónico em [`docs/mlib/FINDINGS.md`](docs/mlib/FINDINGS.md).

---

## 13. Pós-verificação 0.1.45

**Data:** 06-12-2026
**Versão:** 0.1.45 (patch de UI; tag local)

Achados de inset inferior descobertos na auditoria de UI e corrigidos no patch 0.1.45:

1. **UI-03** — O separador Definições ficava escondido atrás da barra do now-playing; o conteúdo passa a reservar o inset do dock via `embeddedInDock` (`SettingsSheet.kt` / `SpotygramUI.kt`).
2. **UI-04** — O detalhe de artista usava `bottom = 120.dp` fixo; passa a `LocalDockInset.current + 24.dp` (`ArtistsScreen.kt`).
3. **UI-05** — A folha da fila de reprodução tinha as linhas encostadas à área de gestos; passa a ter `contentPadding = PaddingValues(bottom = 16.dp)` (`PlayerScreen.kt`).

**Auditoria:** registo canónico em [`docs/mlib/UI-INSET-AUDIT.md`](docs/mlib/UI-INSET-AUDIT.md), com a regra `LocalDockInset` para panes do `Scaffold` e `navigationBarsPadding()` para sheets sobrepostas.

**Baseline:** verde no commit `ace0858` (run 47702602185) — Android `assembleDebug` + `lintDebug`, testes de servidor e imagem desktop. O baseline vermelho de 0.1.44 foi uma falha transitória de resolução do plugin-marker Kotlin, não um defeito de código. Validação local: `:server:test` (**52 testes**) e `:desktop:test` (**210 testes**) verdes; `--dependency-verification=strict` e `./gradlew help` passam.

Detalhe canónico em [`docs/mlib/FINDINGS.md`](docs/mlib/FINDINGS.md).

---

## 14. Pós-verificação 0.1.46

**Data:** 06-12-2026
**Versão:** 0.1.46 (qualidade de áudio; tag local)

Funcionalidades de produto (não achados de remediação) consolidadas na 0.1.46. Mantêm as correções de inset da 0.1.45.

1. **AUD-01 — Equalizador local.** `AudioQuality.kt` define presets `OFF/FLAT/ROCK/POP/JAZZ/BASS/VOCAL` (8 bandas, ±12 dB) e `SettingsSheet.kt` expõe a secção “Qualidade de reprodução” com reposição. Android aplica `android.media.audiofx.Equalizer`; desktop usa o filtro `equalizer` via `af` no mpv. Teste: `AudioQualityTest`.
2. **AUD-02 — Normalização/ReplayGain.** `ReplayGain.kt` lê tags ID3v2 (MP3) e Vorbis comment (FLAC), limita o ganho pelo pico e aplica pré-amplificação; Android usa `LoudnessEnhancer` e desktop `replaygain` do mpv. MP4/OGG não são suportados e devolvem `null`. Teste: `ReplayGainTest`.
3. **AUD-03 — Crossfade (fade interino).** `Crossfade.kt` + `PlaybackQueue.kt` fazem fade-out no fim da faixa e fade-in na faixa automática seguinte (`0/2/4/6/8/12 s`), sem fade em repeat-one. **Não há sobreposição:** o crossfade verdadeiro exige dois motores ou um `AudioProcessor` e fica como follow-up. Teste: `CrossfadeTest`.

Todas as definições (`equalizer_preset`, `normalize_volume`, `normalize_preamp_db`, `crossfade_seconds`) são locais por dispositivo e ficam fora de `LibrarySync.settings`. Detalhe em [`docs/mlib/AUDIO-QUALITY-PLAN.md`](docs/mlib/AUDIO-QUALITY-PLAN.md) e estado em [`docs/mlib/AUDIO-GAPS.md`](docs/mlib/AUDIO-GAPS.md).

---

## 15. Pós-verificação 0.1.47

**Data:** 06-12-2026
**Versão:** 0.1.47 (crossfade verdadeiro em beta; tag local)

1. **AUD-04 — Crossfade verdadeiro (composto).** `app/.../CrossfadePlayer.kt` compõe dois `ExoPlayer` (motor ativo com `anterior + atual`, motor inativo a pré-carregar `next`), sobrepõe as faixas com ganhos equal-power e faz handoff único; `AudioEffects.kt` cria EQ/`LoudnessEnhancer` por motor. Se o motor de entrada não estiver pronto, recua para o fade simples. Teste: `TrueCrossfadeTest` (11).
2. **Flag local `true_crossfade`.** Desligada por omissão, em Definições → Qualidade de reprodução; `PlaybackService.onCreate` lê-a no arranque (pode exigir reinício do serviço após ativar). Continua fora de `LibrarySync.settings`.
3. **Pendente.** Validação de áudio em dispositivo (saída física, Bluetooth/headset, Android Auto, latência/handoff) e decisão de default-on. O caminho de motor único da 0.1.46 mantém-se o suportado por omissão.

Detalhe canónico em [`docs/mlib/FINDINGS.md`](docs/mlib/FINDINGS.md); design em [`docs/mlib/AUDIO-QUALITY-PLAN.md`](docs/mlib/AUDIO-QUALITY-PLAN.md).

---

## 16. Pós-verificação 0.1.51 — Smart Library A+B

**Data:** 07-12-2026
**Versão:** 0.1.51 (Smart Library Fase A+B; tag e publicação no passo de release)

Funcionalidades de produto (não achados de remediação). Não substitui os achados RC0–RC6.

1. **SL-01 — Metadados por faixa.** Schema **14** acrescenta `tracks.year` e `tracks.genre` com índices e backfill a partir de `album_tracks`/`albums`; o álbum serve de fallback (`TrackFacets.kt`). `Library.updateTrackMetadata` edita por faixa; `year`/`genre` passam no descritor de sync (wire format 6). Teste: `SmartLibraryTest`.
2. **SL-02 — Explorar / árvore de facetas.** `SmartLibrary.kt` e `BrowseScreen.kt` expõem Décadas/Géneros/Artistas/Álbuns/Sem metadados, drill-down Década→Género→Artista→Álbum→Faixas, Tocar tudo/Aleatório, breadcrumbs, grupos desconhecidos e edição de ano/género.
3. **Validação.** 281 testes desktop + 52 de servidor; baseline Android em CI. A validação em dispositivo do fluxo Explorar continua recomendada.
4. **Pendente.** Fase C (coleções inteligentes guardadas) e Fase D (Android Auto) **não** implementadas.

Detalhe em [`docs/mlib/FINDINGS.md`](docs/mlib/FINDINGS.md) e [`docs/mlib/SMART-LIBRARY-ORGANIZATION.md`](docs/mlib/SMART-LIBRARY-ORGANIZATION.md).

---

## 17. Pós-verificação 0.1.52 — Metadata Center M1

**Data:** 07-12-2026
**Versão:** 0.1.52 (M1 local; tag e publicação no passo de release)

Funcionalidade de produto (não achado de remediação). O M1 é local e não inclui fornecedores externos.

1. **MC-01 — Schema 15 e proveniência.** `Library.kt` acrescenta `year_source`/`year_locked` e `genre_source`/`genre_locked`, `metadata_jobs`/`metadata_changes` e backfill `LEGACY` idempotente; a migração é aditiva. Teste: `MetadataBulkTest` / `LibraryMigrationTest`.
2. **MC-02 — Sync aditivo.** `LibrarySync.kt` transporta proveniência e locks no descritor de faixa, mantendo o wire format 6; os locks são monotónicos e clientes antigos ignoram os campos.
3. **MC-03 — Tags locais.** `MetadataTags.kt` lê ano/género de ID3v2 (`TYER`/`TDRC`, `TCON`) e FLAC/Vorbis (`DATE`/`YEAR`, `GENRE`), sem escrever nos ficheiros. Teste: `MetadataTagsTest`.
4. **MC-04 — Lote seguro.** `previewMissingMetadata`/`applyMissingMetadata`/`undoLastMetadataJob` preenchem apenas campos vazios e desbloqueados, primeiro por tag e depois pelo álbum; edições `USER`/locks/valores existentes ficam intactos e o undo preserva edições posteriores. Teste: `MetadataBulkTest`.
5. **MC-05 — UI.** Chip **Metadados** na Biblioteca (contagens, filtros, preview/apply/undo) e **Editar metadados** em Música e Explorar com fonte e proteção; edição manual fica `USER` e bloqueada por omissão. Teste: `LocalizationGuardTest`.
6. **Validação.** 300 testes desktop + 52 de servidor; baseline Android em CI. A validação em dispositivo do fluxo de metadados continua recomendada.
7. **Pendente na 0.1.52.** M3 (fingerprint/AcoustID, edição em lote de campos, histórico mais rico) **não** implementado; o desbloqueio por campo existe na edição individual, não num gestor dedicado. O M2 foi entregue depois, na 0.1.53 (secção 18).

Detalhe em [`docs/mlib/FINDINGS.md`](docs/mlib/FINDINGS.md) e [`docs/mlib/METADATA-BULK-UPDATE.md`](docs/mlib/METADATA-BULK-UPDATE.md).

---

## 18. Pós-verificação 0.1.53 — Metadata Center M2

**Data:** 07-12-2026
**Versão:** 0.1.53 (M2 online; tag e publicação no passo de release)

Funcionalidade de produto (não achado de remediação). O M2 acrescenta a pesquisa online ao Centro de Metadados; o M3 continua pendente.

1. **MC2-01 — Fornecedores.** iTunes, Deezer e MusicBrainz em `MetadataRemote.kt`, com parsers e normalização; iTunes/Deezer por omissão e MusicBrainz opcional. Teste: `MetadataRemoteTest`.
2. **MC2-02 — Matching/confiança.** Pontuação de artista/título/álbum/duração, rejeição de variantes karaoke/cover/tribute/live e limiares 0,75/0,5; abaixo do limiar nada é escrito. Teste: `MetadataRemoteTest`.
3. **MC2-03 — Cache/limites.** Cache de 30 dias/500 entradas (8 MB, escrita atómica) e 250 ms iTunes/Deezer, 1,1 s MusicBrainz, serializados por fornecedor. Teste: `MetadataRemoteTest`.
4. **MC2-04 — Álbum-primeiro e fallback.** `MetadataEnrichment.preview` consulta cada álbum uma vez e recorre a faixas em falta; ano e género podem vir de fornecedores diferentes. Teste: `MetadataEnrichmentTest`.
5. **MC2-05 — Escrita segura/UI.** Só campos vazios e desbloqueados, com preview/apply/undo do M1; `USER`/`LEGACY` protegidos; wizard com seleção explícita, aviso de privacidade, progresso, cancelar e relatório de ambíguas/sem match/erros. Testes: `MetadataEnrichmentTest`, `MetadataBulkTest`, `LocalizationGuardTest`.
6. **Validação.** 328 testes desktop + 52 de servidor; baseline Android em CI. A validação em dispositivo do wizard (rede lenta/offline, cancelar) continua recomendada.
7. **Pendente.** M3 (fingerprint/AcoustID, edição em lote de campos, histórico mais rico), serviço persistente para bibliotecas muito grandes e gestor dedicado de locks no Centro; o desbloqueio por campo existe na edição individual.

Detalhe em [`docs/mlib/FINDINGS.md`](docs/mlib/FINDINGS.md) e [`docs/mlib/METADATA-BULK-UPDATE.md`](docs/mlib/METADATA-BULK-UPDATE.md).

---

## 19. Pós-verificação 0.1.54 — velocidade local-first do Metadata Center

**Data:** 07-12-2026
**Versão:** 0.1.54 (otimização do M2; tag e publicação no passo de release)

Otimização de desempenho, sem alterar a segurança: só campos vazios e desbloqueados são escritos, e `USER`/`LEGACY` continuam protegidos.

1. **M1/M2 — tags locais.** `Platform.metadata(path)` é tentado antes de `MetadataTags` e do álbum, cobrindo MP4/M4A; os campos `TAG` resolvidos localmente não geram rede. Testes: `MetadataTagsTest`, `MetadataEnrichmentTest`.
2. **M2 — agrupamento por álbum.** Grupos a partir do álbum ligado e das tags locais de álbum/artista; cada álbum é consultado uma vez e só as faixas restantes usam lookup individual. Teste: `MetadataEnrichmentTest`.
3. **M2 — concorrência/limites.** 4 grupos/faixas por omissão; Deezer 3, iTunes 2 e MusicBrainz 1 pedido em curso, com inícios a 250/250/1100 ms e cache fora do limitador. Testes: `MetadataEnrichmentTest`, `MetadataRemoteTest`.
4. **UI.** Contagem de preenchimentos locais `TAG`, nota do limite de ~1 pedido/s do MusicBrainz e progresso com decorrido, ETA e ritmo. Teste: `LocalizationGuardTest`.
5. **Validação.** 336 testes desktop + 52 de servidor; baseline Android em CI. A validação em dispositivo (rede lenta/offline, cancelar/retomar) continua recomendada.
6. **Limites.** MusicBrainz ~1 pedido/s; quotas de iTunes/Deezer; ficheiros sem tags nem álbum continuam a precisar de lookup por faixa; não há promessa de tempo fixo.

Detalhe em [`docs/mlib/FINDINGS.md`](docs/mlib/FINDINGS.md) e [`docs/mlib/METADATA-BULK-UPDATE.md`](docs/mlib/METADATA-BULK-UPDATE.md).

---

## 20. Pós-verificação 0.1.55 — fluxo consolidado M1→M2

**Data:** 07-12-2026
**Versão:** 0.1.55 (consolidação do preenchimento de metadados; tag e publicação no passo de release)

Consolidação de produto/UI sobre o M1 e o M2 existentes, sem alterar a regra de segurança: só campos vazios e desbloqueados são escritos, e `USER`/`LEGACY` continuam protegidos.

1. **Fluxo único.** **Preencher metadados em falta** corre primeiro a etapa local do M1 (metadados da plataforma/MP4-M4A, tags e álbum ligado) e depois o M2 online apenas para os campos que continuam em falta, com um único preview/apply/undo. Testes: `MetadataCombinedTest`.
2. **Fornecedores/privacidade.** Seleção explícita de iTunes/Deezer/MusicBrainz e aviso de privacidade; sem fornecedores selecionados a execução é local-only, sem pedidos de rede. Teste: `LocalizationGuardTest`.
3. **Progresso/ETA/cancelar.** Etapas local/online visíveis, com tempo decorrido, ETA, ritmo e cancelamento; sem tarefa em segundo plano.
4. **Edição em lote filtrada.** Definir/limpar ano e género e proteger/desbloquear, com preview das faixas afetadas; campos bloqueados só mudam com inclusão explícita. Testes: `MetadataCombinedTest`, `MetadataBulkTest`.
5. **Segurança.** Só vazios/desbloqueados; `USER`/`LEGACY` protegidos; nenhuma correspondência abaixo do limiar é escrita; o undo preserva edições manuais posteriores. Testes: `MetadataBulkTest`, `MetadataEnrichmentTest`.
6. **Validação.** 342 testes desktop + 52 de servidor; baseline Android em CI. A validação em dispositivo (rede lenta/offline, cancelar/retomar, lote real) continua recomendada.
7. **M3 não incluído.** Fingerprint/AcoustID **não** está implementado nesta versão: exige Chromaprint nativo (Android/desktop) e uma chave AcoustID, que não estão no projeto. A edição em lote continua limitada a ano/género e proteção/desbloqueio.

Detalhe em [`docs/mlib/FINDINGS.md`](docs/mlib/FINDINGS.md) e [`docs/mlib/METADATA-BULK-UPDATE.md`](docs/mlib/METADATA-BULK-UPDATE.md).

---

## 21. Pós-verificação 0.1.56 — tarefa de metadados em segundo plano

**Data:** 07-12-2026
**Versão:** 0.1.56 (tarefa em segundo plano; tag e publicação no passo de release)

A execução do fluxo consolidado deixa de estar presa ao ecrã, sem alterar a regra de segurança: só campos vazios e desbloqueados são escritos, e `USER`/`LEGACY` continuam protegidos.

1. **Android — serviço em foreground.** `MetadataService` corre com tipo `dataSync`, notificação de progresso com **Cancelar** e notificação de conclusão; a app pode ser minimizada ou o ecrã abandonado e, ao voltar, mostra Running/Ready. Teste: `MetadataJobStoreTest`; baseline Android em CI.
2. **Permissão de notificações.** `POST_NOTIFICATIONS` é pedido uma vez no Android 13+; a recusa não bloqueia a tarefa, apenas esconde o progresso. Teste: baseline Android (lint/build).
3. **Persistência e aplicação explícita.** O preview Ready fica em `filesDir/metadata-pending.json` (JSON versionado, escrita atómica, permissões privadas); **Aplicar** usa `applyMetadataJob` e **Descartar** remove o ficheiro. Não há auto-apply nem escrita silenciosa. Teste: `MetadataJobStoreTest`.
4. **Desktop.** A tarefa corre em processo no `app.scope` e emite um aviso de conclusão. Teste: 348 testes desktop.
5. **Segurança.** Só vazios/desbloqueados; `USER`/`LEGACY` protegidos; nenhuma correspondência abaixo do limiar é escrita. Testes: `MetadataJobStoreTest`, `MetadataBulkTest`, `MetadataEnrichmentTest`.
6. **Validação.** 348 testes desktop + 52 de servidor; baseline Android em CI. A validação em dispositivo (Doze/OEM, permissão de notificações, rede lenta/offline, cancelar/retomar) continua recomendada.
7. **M3 não incluído.** Fingerprint/AcoustID **não** está implementado nesta versão: exige Chromaprint nativo (Android/desktop) e uma chave AcoustID, que não estão no projeto.

Detalhe em [`docs/mlib/FINDINGS.md`](docs/mlib/FINDINGS.md) e [`docs/mlib/METADATA-BULK-UPDATE.md`](docs/mlib/METADATA-BULK-UPDATE.md).

---

## 22. Pós-verificação 0.1.57 — Centro de Metadados nas Definições

**Data:** 08-12-2026
**Versão:** 0.1.57 (mudança de ponto de entrada; tag e publicação no passo de release)

O Centro de Metadados passa a abrir a partir das Definições, sem alterar o motor nem a segurança.

1. **Biblioteca.** O chip **Metadados** é removido da linha de filtros; a Biblioteca mantém Explorar e os restantes filtros. Teste: baseline Android; `LocalizationGuardTest`.
2. **Definições.** É acrescentada uma linha **Metadados** na área de saúde/dados da biblioteca, com texto de ajuda EN/PT (`metadata_center_help`), tanto no separador Definições como na folha. Teste: `LocalizationGuardTest`.
3. **Navegação.** Abrir a linha a partir da folha fecha a folha e mostra o Centro de Metadados existente; **Voltar** regressa ao separador subjacente e, a partir do separador Definições, regressa às Definições. Teste: baseline Android.
4. **Sem alterações de motor.** O motor de metadados, a tarefa em segundo plano (`dataSync`) e o fluxo consolidado num só botão mantêm-se; só campos vazios e desbloqueados são escritos e `USER`/`LEGACY` continuam protegidos. Testes: suites de metadados.
5. **Limites.** Algumas faixas continuam sem correspondência na pesquisa online do M2. O **M3 fingerprint/AcoustID não está incluído**: exige Chromaprint nativo e uma chave AcoustID.
6. **Validação.** 52 testes de servidor + 348 desktop; baseline Android em CI.

Detalhe em [`docs/mlib/FINDINGS.md`](docs/mlib/FINDINGS.md) e [`docs/mlib/METADATA-BULK-UPDATE.md`](docs/mlib/METADATA-BULK-UPDATE.md).

---

## 23. Pós-verificação 0.1.58 — contrato de ganho do crossfade (P0)

**Data:** 08-12-2026
**Versão:** 0.1.58 (correção P0 do crossfade; tag e publicação no passo de release)

Corrige o contrato de ganho/timing que causava a mudança de nível intermitente após o crossfade.

1. **Gate de overlap.** A sobreposição só começa quando o alvo ReplayGain da faixa seguinte está resolvido; um resultado “sem tags” resolvido também é um alvo válido. Teste: `ReplayGainReadinessTest`.
2. **Timeout.** Se o alvo não resolver na janela, o timeout **salta a sobreposição** e usa o avanço normal — nunca há “crossfade without gain”. Teste: `ReplayGainReadinessTest`.
3. **Alvo antigo.** O alvo do motor inativo é limpo sincronamente em cada mudança de next, antes do lookup assíncrono. Teste: `ReplayGainReadinessTest`.
4. **Job atrasado.** O job de next gain é cancelado/invalidado no handoff, para não ser aplicado ao motor errado. Teste: `TrueCrossfadeTest`.
5. **Handoff.** `applyReplayGain` deixa de reaplicar o ganho à faixa já audível; um alvo em cache (incluindo “sem tags”) é aplicado sincronamente e uma transição automática sem alvo resolvido aplica ganho neutro. Teste: `TrueCrossfadeTest`.
6. **Becoming-noisy.** O handler é transferido para o motor de entrada no handoff. Teste: `TrueCrossfadeTest`.
7. **Diagnóstico.** `AudioEffects`/`MLibCrossfade` registam motor A/B, sessão, alvo, ganho aplicado, volumes e foco/noisy.
8. **CF-08.** `cancel()` durante HANDOFF colapsa a máquina para IDLE. Teste: `TrueCrossfadeTest`.
9. **P1 não incluído.** A normalização de loudness medida (EBU R128/BS.1770, LUFS, true peak, limiter) **não** está nesta versão; mantém-se a leitura opcional de tags ReplayGain locais em MP3/FLAC.
10. **Validação.** 52 testes de servidor + 355 desktop e baseline Android em CI; validação de áudio em dispositivo (loader lento, job atrasado, nível no handoff, becoming-noisy, BT/duck, Android Auto/DHU) continua pendente.

Detalhe em [`docs/mlib/FINDINGS.md`](docs/mlib/FINDINGS.md) e [`docs/mlib/CROSSFADE-NORMALIZATION-AUDIT.md`](docs/mlib/CROSSFADE-NORMALIZATION-AUDIT.md).

---

## 24. Pós-verificação 0.1.59 — crossfade até 60 segundos

**Data:** 09-12-2026
**Versão:** 0.1.59 (extensão das durações do crossfade Android; tag e publicação no passo de release)

1. **Durações.** `ALLOWED_CROSSFADE_SECONDS` passa a `0, 2, 4, 6, 8, 12, 15, 20, 30, 45, 60`; a normalização para o valor mais próximo mantém-se. Teste: `CrossfadeTest`.
2. **Definições.** O diálogo de duração tem um limite de altura com scroll, pelo que as 11 opções continuam alcançáveis em ecrãs pequenos. Teste: baseline Android.
3. **Faixas curtas.** Uma sobreposição longa é encurtada ao tempo restante da faixa e saltada quando não há espaço; o contrato de ganho/timing da 0.1.58 mantém-se. Testes: `CrossfadeTest`, `TrueCrossfadeTest`.
4. **P1 não incluído.** A normalização de loudness medida continua fora desta versão; permanece a leitura opcional de tags ReplayGain locais em MP3/FLAC.
5. **Validação.** Suites de servidor e desktop verdes; baseline Android em CI. A validação de áudio em dispositivo, incluindo Android Auto/DHU, continua pendente.

Detalhe em [`docs/mlib/FINDINGS.md`](docs/mlib/FINDINGS.md) e [`docs/mlib/CROSSFADE-VISIBILITY.md`](docs/mlib/CROSSFADE-VISIBILITY.md).

---

## 25. Pós-verificação 0.1.60 — normalização de loudness medida (P1, track-level)

**Data:** 09-12-2026
**Versão:** 0.1.60 (normalização de loudness medida ao nível da faixa no Android; tag e publicação no passo de release)

Implementa a P1 de normalização de loudness **medida** ao nível da faixa, mantendo as tags
ReplayGain como fallback. Não fecha os itens de álbum, limiter dinâmico, desktop, remoto ou
validação em dispositivo.

1. **Medidor.** `Loudness.kt` implementa LUFS integrado EBU R128 / ITU-R BS.1770 (K-weighting, blocos de 400 ms/100 ms, gating absoluto -70 LUFS e relativo -10 LU) e true peak a 4x; aceita 44,1/48 kHz e 1/2/6 canais. Teste: `LoudnessMeterTest`.
2. **Política de ganho.** `LoudnessPolicy.kt` calcula `min(alvo+preamp-LUFS, teto-truePeak)` com clamp `[-30, +12] dB`; sem true peak válido não há boost; modo medido recua para ReplayGain. Teste: `LoudnessPolicyTest`.
3. **Cache/schema 16.** `Library.kt` cria `loudness_tracks`, `loudness_links` e `loudness_albums`; `LoudnessStore.kt` invalida por tamanho/mtime e `analysis_version`. Teste: `LoudnessStoreTest`.
4. **Decoder Android.** `AndroidLoudness.kt` descodifica MP3/FLAC/M4A/MP4/OGG Vorbis/Opus e WAV raw via `MediaExtractor`/`MediaCodec`; layouts não suportados devolvem `null`.
5. **Job em segundo plano.** `LoudnessService.kt`/`LoudnessJob.kt` correm a análise num serviço em foreground `dataSync` com progresso/cancelamento; só mede e guarda, nunca altera ficheiros. Teste: `LoudnessJobSelectionTest`.
6. **Reprodução.** `PlaybackGainResolver.kt`, `PlaybackQueue.kt` e `AudioEffects.kt` aplicam ganho positivo via `LoudnessEnhancer` e negativo pelo volume do motor, com fallback ReplayGain. Testes: `PlaybackGainResolverTest`, `ReplayGainReadinessTest`.
7. **Definições.** `SettingsSheet.kt` expõe Desligado / Tags ReplayGain / Loudness medida, alvo -16 LUFS (-14/-16/-18/-23), teto -1 dBTP (-1/-2/-3/-4/-6), preamp e a tarefa de análise.
8. **Crossfade.** As durações até 60 s da 0.1.59 mantêm-se.
9. **Limitações.** Apenas ao nível da faixa (**sem ganho de álbum**), **sem limiter dinâmico** além do teto estático de true peak, **percurso medido apenas Android e só ficheiros locais** (sem ganho medido no desktop, sem análise remota/streaming) e **validação em dispositivo/Android Auto pendente**.
10. **Validação.** 52 testes de servidor + 397 desktop; baseline Android em CI. Validação de áudio em dispositivo continua pendente.

Detalhe em [`docs/mlib/LOUDNESS-NORMALIZATION.md`](docs/mlib/LOUDNESS-NORMALIZATION.md) e [`docs/mlib/CROSSFADE-NORMALIZATION-AUDIT.md`](docs/mlib/CROSSFADE-NORMALIZATION-AUDIT.md).

---

## 26. Pós-verificação 0.1.61 — bind legacy do Android Auto

**Data:** 09-12-2026
**Versão:** 0.1.61 (correção do bind legacy do Android Auto; tag e publicação no passo de release)

Corrige a regressão de abertura no Android Auto introduzida pelo endurecimento AND-02, sem alargar o acesso a controladores não confiáveis.

1. **Causa.** O Android Auto liga por `android.media.browse.MediaBrowserService`. O Media3 1.8.0 chama primeiro `onGetSession` com um controlador sintético (`LEGACY_CONTROLLER_VERSION`, package `android.media.session.MediaController`, uid -1, `isTrusted=false`); a política `mayConnect` rejeitava-o, `onBind` devolvia `null` e o carro ficava a girar sem abrir.
2. **Correção.** `onGetSession` aceita o bind legacy sintético; a autorização real mantém-se em `onConnect`, que recebe o package/UID reais.
3. **Política.** Extraída para `shared/src/main/kotlin/app/spotygram/ServiceAccess.kt` (`FULL`/`LIMITED`/`REJECT`, `mayBind`). `FULL` para MLib/sistema/allowlist de projeção; `LIMITED` para trusted fora da allowlist; `REJECT` para o resto.
4. **Testes.** `ServiceAccessTest` (13): allowlist, uid próprio/sistema, trusted/não confiável e a identidade sintética exata do Media3; o bind legacy é aceite e um controlador não legacy rejeitado continua rejeitado.
5. **Segurança.** Os controladores não autorizados continuam a receber `ConnectionResult.reject()` e não obtêm `BrowserRoot`; a política de biblioteca/transporte do AND-02 mantém-se.
6. **Limitações/validação.** Validação em head-unit/DHU físico pendente. Hosts apenas trusted fora da allowlist (algumas unidades Automotive OS/OEM) continuam transport-only.

---

## 27. Pós-verificação 0.1.62 — latch de agendamento/ganho do crossfade

**Data:** 09-12-2026
**Versão:** 0.1.62 (correção do latch de agendamento/ganho do crossfade; publicada em 09-12-2026 (run 48365630245))

Corrige o latch que podia parar o crossfade em todas as faixas seguintes até um force-stop, sem alterar a regra de nunca fazer fade sem ganho resolvido.

1. **Causa.** `PlaybackQueue.scheduleCrossfade` reivindicava `crossfadeStartKey` antes de validar e retornava quando o atraso calculado era `<= 0`; como a chave ficava presa, os ticks seguintes com a mesma chave eram ignorados e o crossfade deixava de ser agendado até reiniciar o serviço. Um alvo de ganho `NotReady` também não era retentado, contribuindo para o mesmo latch.
2. **Agendamento.** `Crossfade.kt` ganha `crossfadeStartDelayMs`: dentro da janela devolve 0 e o composto inicia um fade encurtado (`trueCrossfadeFadeMs`) em vez de saltar; uma faixa já terminada devolve -1. `scheduleCrossfade` só reivindica `crossfadeStartKey` depois da validação e limpa-a em todos os abortos (`id_changed`, `not_playing_after_wait`, `no_next`, `gain_not_ready`, `begin_rejected`, `ended`), pelo que um `onEvents` posterior tenta de novo.
3. **Ganho.** `ReplayGain.kt` ganha `shouldPreloadNextGain`, que retenta um alvo `NotReady` quando não há lookup em curso; a regra CF-01 (nunca fazer fade sem alvo resolvido) mantém-se.
4. **Composto.** `Crossfade.kt` ganha `crossfadeMachineOverdue`; `CrossfadePlayer.kt` recupera um fade obsoleto/atrasado em `beginCrossfade`, torna o ticker seguro a exceções (`tick`/`tickOnce`), pré-carrega o próximo em `finishHandoff` e `syncNormalAdvanceIndex` auto-repara um avanço normal perdido.
5. **Serviço.** `PlaybackService.buildCrossfadePlayer` tenta o build do composto duas vezes e regista as falhas; se ambas falharem usa um motor único nessa instância de serviço (`buildCrossfadePlayerOnce`).
6. **Diagnóstico.** Todos os regressos antecipados do agendamento registam `schedule skip reason=...` em `MLibCrossfade`.
7. **Testes.** Novo `CrossfadeSchedulingTest` (16): janela de fade, início imediato, faixa curta, faixa terminada, conversão por velocidade, fade desativado/duração desconhecida, watchdog do composto, `shouldPreloadNextGain` e ausência de próximo. Totais: 52 servidor + 426 desktop (410 + 16) = 478. Baseline Android em CI.
8. **Limitações/validação.** Validação de áudio em dispositivo, Android Auto/DHU, seek para os últimos 15 s, faixa <15 s, ganho inicialmente `NotReady` e várias transições continuam pendentes. Se o composto não construir após as duas tentativas, o serviço fica em motor único até um novo serviço/processo.

---

## 28. Pós-verificação 0.1.63 — Lotes 1+2 (duplicados + EQ personalizado)

**Data:** 10-12-2026
**Versão:** 0.1.63 (Lote 1+2; publicada em 10-12-2026, run 48566849774)

Combina o **Lote 1 (duplicados #5/#6 e #7/#8)** e o **Lote 2 (EQ personalizado #3)** numa única versão.

1. **Duplicados.** A dedup da aquisição passa a correr contra um destino refrescado (e fontes completas quando a dedup cross-source está ativa) com um modelo forte/possível partilhado (`TrackDuplicates`). As faixas fundidas ficam protegidas por tombstones, pelo que não ressuscitam na reindexação/reconvergência. “Rever duplicados” ganha fusão em massa: grupos fortes selecionados por omissão, grupos possíveis advisórios, detalhes por faixa, escolha do keeper, confirmação e snapshot JSON opcional (`DuplicateMergeSelection`). A fusão é atómica e preserva ano/género/art do melhor doador, favoritos, playlists, álbuns, downloads e progresso; faixas de perfil ficam de fora.
2. **Biblioteca.** Filtro **No dispositivo** com label em Todas as músicas e ajuda da duração mínima do áudio visível inline.
3. **EQ personalizado.** Modo **Personalizado** com oito bandas (60 Hz–8 kHz, ±12 dB) e preamp 0–−12 dB, aplicado em live no Android e no mpv, guardado localmente (não sincronizado).
4. **Testes.** 496 desktop + 52 servidor = 548, 0 falhas. Baseline Android em CI.
5. **Residuais.** Não há undo real/backup restaurável (tombstones permanentes); não há fingerprint de áudio para duplicados possíveis; o EQ depende do número/centro de bandas e do range do OEM (várias bandas podem mapear para um alvo) e boost de bandas + preamp pode saturar/clipar; e a validação física de áudio/EQ e de duplicados em dispositivo e Android Auto/DHU continua pendente.
6. **Publicação.** Publicada em 10-12-2026 (run `48566849774`); tag `v0.1.63` publicada.

## 29. Pós-verificação 0.1.64 — Lote 3 (EQ por superfície) + normalização P0/P1

**Data:** 11-12-2026
**Versão:** 0.1.64 (publicada em 11-12-2026)

1. **EQ por superfície (Lote 3).** O equalizador passa a ter perfis separados **DEVICE** e **Android Auto**, selecionados automaticamente quando um controlador de media de carro (car-host) se liga e mostrados no diálogo do EQ com um seletor Telemóvel/tablet vs Android Auto. O perfil de carro herda o perfil do dispositivo até ser personalizado e fica guardado localmente (não sincronizado).
2. **Normalização de streaming (P0/P1).** O ganho é resolvido pelo `fileKey` do Telegram mesmo sem caminho local concluído; um fallback não positivo mantém a reprodução definida e deixa o crossfade prosseguir; o ficheiro completo em cache é analisado a pedido (não em massa) no modo MEASURED, com re-resolução na conclusão do download. A primeira reprodução/manual começa no fallback, as transições AUTO deixam de ficar neutras e um refresh de ganho diferido é aplicado após handoff/cancelamento do crossfade.
3. **Testes.** 533 desktop + 52 servidor = 585, 0 falhas (desktop verificado por XML).
4. **Residuais.** As mudanças de ganho são em degraus (sem rampa); não há ganho de álbum nem tags ReplayGain mais amplas; não há limiter de true peak; a deteção de carro AAOS/OEM está limitada a packages; e a validação em dispositivo/Android Auto continua pendente.
5. **Publicação.** Publicada em 11-12-2026 (run 48680057806).

## 30. Pós-verificação 0.1.65 — normalização v2 (fases 0–5)

**Data:** 11-12-2026
**Versão:** 0.1.65 (normalização v2 completa; publicada em 11-12-2026, run 48776234502)

1. **Trabalho incluído.** A normalização de streaming v2 fica completa: comportamento automático e ligado por omissão no Android, com leitura de tags ReplayGain/R128 de MP3/FLAC/Ogg/Opus/MP4-M4A e fallback medido; medição on-demand de ficheiros locais/cache TDLib completos (sem tarefa para toda a biblioteca); resolução de streams por `fileKey` antes de existir caminho local, com fallback não positivo e upgrade automático; ganho de álbum para reprodução sequencial (tags ou agregado medido ponderado por energia) e ganho de faixa em playlists/aleatório; rampa de ganho de 250 ms; limiter de segurança `DynamicsProcessing` além do teto estático de -1 dBTP; e CTA-2075 automático do Android 15 via Media3 para AAC/xHE-AAC. A ação de análise em massa foi removida, o Desligado explícito é respeitado e o modo legado ReplayGain migra para Automático.
2. **Testes.** 609 desktop + 52 servidor = 661, 0 falhas (desktop verificado por XML).
3. **Residuais.** Sem limiter true-peak sample-accurate; iTunNORM é ignorado; o CTA-2075 é apenas AAC/xHE-AAC e pode empilhar com o ganho da app; os fingerprints de álbum são refrescados na medição e não em edições de membros em tempo real; e a validação física em dispositivo/Android Auto/DHU continua pendente.
4. **Publicação.** Publicada em 11-12-2026 (run 48776234502); a 0.1.65 é a última release pública.

## 31. Pós-verificação 0.1.66 — Rádio (Lote 5a) + auto-resume AA

**Data:** 11-12-2026
**Versão:** 0.1.66 (publicada em 11-12-2026, run 48799760201)

1. **Trabalho incluído.** Nova área **Radio Browser** com pesquisa e estações populares, favoritas e reproduzidas recentemente, reprodução em direto através da MediaSession existente com suporte HTTP/HTTPS e HLS, estações apenas HTTPS e erros retentáveis. O Android Auto ganha **Rádio** (Favoritas/Recentes) sob uma raiz mais simples Início/Biblioteca/Rádio. A definição de **retomada automática** do Android Auto passa a honrar a última reprodução: reinicia a última estação de rádio ou retoma a última fila de música. A rádio é em direto/não pesquisável e fica excluída do crossfade e da normalização medida; EQ e limiter de segurança continuam a aplicar-se.
2. **Testes.** 669 desktop + 52 servidor = 721, 0 falhas.
3. **Residuais.** Sem metadados ICY now-playing nem reconexão de stream; a pesquisa de rádio no AA não está disponível (apenas pesquisa de faixas); rádio no desktop não suportada; favoritas/recentes em JSON local (não sincronizadas); variabilidade de HLS/dispositivo; e a validação física em dispositivo/Android Auto/DHU continua pendente.
4. **Publicação.** Publicada em 11-12-2026 (run 48799760201); a 0.1.66 é a última release pública.

## 32. Pós-verificação 0.1.67 — redesign UI, For You e rádio global

**Data:** 11-12-2026
**Versão:** 0.1.67 (versionCode 1067; publicada em 11-12-2026, run 48832132666)

1. **Trabalho incluído.** Redesign da rádio com secções de primeiro nível **Música/Rádio/Podcasts**, uma **dock de leitor global** e um **leitor de rádio completo** com now-playing/artwork ICY, filtros de rádio e favoritas reordenáveis no telemóvel. O Android Auto ganha uma fonte nativa **For You** via `LibraryParams.isSuggested` (com pasta fallback **“Para si”**) com playlists e rádios favoritas; uma playlist recomendada começa na primeira faixa em ordem normal. A fiabilidade global da rádio acrescenta **probing de streams e caches de saúde**, **re-resolução**, países/idiomas por omissão **derivados do locale** (sem países hardcoded), **estações personalizadas**, importação **M3U/PLS** e **pesquisa global TuneIn** como segunda fonte com **kill switch**.
2. **Testes.** 797 desktop + 52 servidor = 849, 0 falhas.
3. **Residuais.** API pública/ToS/limites de taxa do TuneIn e streams apenas HTTP; diretórios Icecast/comerciais adiados; metadados ICY de HLS não analisados; suporte/cache do `isSuggested` no host do AA; seletor de ficheiros personalizado ausente; apenas playlists e rádios favoritas como recomendações; e validação física em dispositivo/Android Auto/DHU continua pendente.
4. **Publicação.** Manual e environment-gated; a 0.1.67 foi publicada em 11-12-2026 (run 48832132666, `publishedAt` `2026-12-11T17:11:37Z`), a partir do commit `1ae4b87` e tag `v0.1.67` (object `cef05ef`). A 0.1.67 passa a ser a última release pública.
