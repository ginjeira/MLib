# MLib — Registo Canónico de Achados (FINDINGS)

**Data:** 05-12-2026 (pós-remediação 0.1.44: 06-12-2026; pós-remediação 0.1.45: 06-12-2026; 0.1.46: 06-12-2026; 0.1.47: 06-12-2026; 0.1.48: 07-12-2026; 0.1.49: 07-12-2026; 0.1.50: 07-12-2026; Smart Library 0.1.51: 07-12-2026; Metadata Center M1 0.1.52: 07-12-2026; Metadata Center M2 0.1.53: 07-12-2026; Metadata Center M2 speed 0.1.54: 07-12-2026; fluxo consolidado 0.1.55: 07-12-2026; tarefa em segundo plano 0.1.56: 07-12-2026; Centro de Metadados nas Definições 0.1.57: 08-12-2026; correção P0 do crossfade 0.1.58: 08-12-2026; crossfade até 60 s 0.1.59: 09-12-2026; normalização de loudness medida P1 ao nível da faixa 0.1.60: 09-12-2026; correção do bind legacy do Android Auto 0.1.61: 09-12-2026; correção do latch de agendamento/ganho do crossfade 0.1.62: 09-12-2026; duplicados/custom EQ 0.1.63: 10-12-2026; normalização streams/on-demand 0.1.64: 10-12-2026; release 0.1.64: 11-12-2026; normalização v2 0.1.65 publicada: 11-12-2026; rádio 0.1.66 publicada: 11-12-2026; For You/rádio global 0.1.67 publicada: 11-12-2026)
**Versão:** 1.18 (consolidação RC0–RC6 + pós-remediação 0.1.44 + 0.1.45 + funcionalidades de áudio 0.1.46 + crossfade verdadeiro 0.1.47 + correção de updates e visibilidade do crossfade 0.1.48 + consolidação do crossfade 0.1.49 + deteção automática de atualizações e ganho no crossfade 0.1.50 + Smart Library A+B 0.1.51 + Metadata Center M1 0.1.52 + Metadata Center M2 0.1.53 + aceleração local-first do M2 0.1.54 + fluxo consolidado M1→M2 0.1.55 + tarefa em segundo plano 0.1.56 + Centro de Metadados nas Definições 0.1.57 + correção P0 do contrato de ganho do crossfade 0.1.58 + crossfade até 60 s 0.1.59 + normalização de loudness medida P1 track-level 0.1.60 + correção do bind legacy do Android Auto 0.1.61 + correção do latch de agendamento/ganho do crossfade 0.1.62 + duplicados/custom EQ 0.1.63 + normalização streams/on-demand 0.1.64 + normalização v2 0.1.65 + rádio 0.1.66 publicada + For You/rádio global 0.1.67)
**Fontes:** `MLib_Avaliacao_Independente_2026-12-05.md` (rev. 3) + `MLib_Plano_Correcao_Waves_2026-12-05.md`
**Natureza:** registo único de achados. Um achado que não conste aqui deve ser registado antes de ser corrigido.
**Estado global:** RC0–RC6 implementadas; verificação final registada abaixo. Os estados refletem a evidência consolidada de 05-12-2026.

## Convenções

- **Estado:** `CONFIRMADO` = verificado no código/configuração; `RISCO` = condição presente mas impacto comportamental/concorrente/runtime não reproduzido; `CONFIRMADO (design)` = decisão deliberada a validar, não defeito automático; `CORRIGIDO` = correção implementada com o teste de aceitação exigido; `ACEITE` = decisão de design deliberada, documentada e testada, sem correção por reflexo.
- **Wave (RC):** wave de correção do plano (RC0–RC6), não a Wave de produto.
- **Evidência:** referência primária; “ver também” quando aplicável.
- **Teste exigido:** teste que falharia antes da correção e que fecha o achado.

## Reconciliações

- **CI-07** é definido como achado próprio: publicação duplicada por `push` de tag **e** `workflow_dispatch`. **REL-02** é distinto: `--clobber`/assets mutáveis. **REL-01** é o gate contornável. Os três partilham o caminho de release mas têm evidência e correção próprias.
- **SYNC-06** (tombstones permanentes) e **SYNC-07** (`detach` não migra playlists) são **decisões de design/limitação**; SYNC-06 fica `ACEITE` (tombstones permanentes documentados e testados) e SYNC-07 é tratado em RC3 com teste de não-migração.
- **SV-04** é Médio e fica em P1 (não é gate de release).
- **SV-12** mantém um problema primário (executor HTTP não desligado); `Content-Length` e cursor JDBC ficam como observações (`SV-OBS-1/2` na rev. 3) e não como IDs autónomos.
- **CI-04/05/06** são IDs herdados do plano (RC2.9); `CI-04` consolida-se em REL-02 e `CI-05` sobrepõe-se parcialmente a CI-11. Ficam registados para não deixar IDs órfãos.
- **DOC-01..08** foram corrigidos em RC0 e verificados na consolidação final; os registos `DOC-*` refletem a revisão auditada (rev. 2) e passam a `CORRIGIDO` após verificação. Todos os restantes estados foram atualizados na mesma consolidação, sem alterar os IDs nem a evidência primária.

## Contagem

| Wave | Nº de IDs |
|---|---|
| RC0 | 36 |
| RC1 | 19 |
| RC2 | 17 |
| RC3 | 13 |
| RC4 | 7 |
| RC5 | 15 |
| RC6 | 11 |
| **Total** | **118** |

---

## RC0 — Verdade e governança (36)

| ID | Severidade | Área | Wave | Estado | Evidência (file:line) | Teste exigido | Notas |
|---|---|---|---|---|---|---|---|
| A1 | Baixo | Documento | RC0 | CORRIGIDO | rev.2 §4 (712/20) | Contagem `grep` reproduzível | Resolvido na rev.3: 712 e 20 verificados por contagem direta |
| A2 | Médio | Documento | RC0 | CORRIGIDO | rev.2 §1, §3.1 | `git diff` dos pontos verificados | Rev.3 usa “não detetei alterações nos pontos verificados” |
| A3 | Médio | Documento | RC0 | CORRIGIDO | rev.2 §2 | Reconciliação de impacto | Impactos comportamentais passam a RISCO |
| A4 | Baixo | Documento | RC0 | CORRIGIDO | rev.2 §5.2 SYNC-05 | Reaudição `ficheiro:linha` | Linhas corrigidas nos achados tocados |
| A5 | Médio | Documento | RC0 | CORRIGIDO | rev.2 §5.4 SV-12 | Revisão de agregação | SV-12 dividido: primário + observações |
| A6 | Baixo | Documento | RC0 | CORRIGIDO | rev.2 §5.4 SV-10 | `PRAGMA index_list` | SV-10 marcado RISCO |
| B1 | Médio | IDs | RC0 | CORRIGIDO | rev.2 §7 item 7; §8 item 3 | Verificação de IDs | CI-07 definido como achado próprio |
| B2 | Médio | IDs | RC0 | CORRIGIDO | rev.2 §1, §5.2 | Verificação de IDs | REL-01 e REL-02 separados |
| B3 | Médio | Bloqueadores | RC0 | CORRIGIDO | rev.2 §1 vs §8 | Lista única | Lista BLOQ canónica na rev.3 §1.1 |
| B4 | Médio | Priorização | RC0 | CORRIGIDO | rev.2 §7 item 1 | Revisão de plano | SV-04 movido para P1 |
| B5 | Médio | Estado | RC0 | CORRIGIDO | rev.2 §2 | Auditoria de etiquetas | Estado aplicado a todos os achados |
| B6 | Baixo | Design | RC0 | CORRIGIDO | rev.2 §5.3 SYNC-06 | Revisão de classificação | SYNC-06/07 passam a decisões de design |
| C1 | Médio | Severidade | RC0 | CORRIGIDO | rev.2 §5 | Rubrica publicada | Rubrica na rev.3 §2.2 |
| C2 | Médio | Severidade | RC0 | CORRIGIDO | rev.2 §5.2 | Modelo de ameaça | SYNC-02/ACQ-02 mantidos Altos com modelo de ameaça |
| C3 | Médio | Severidade | RC0 | CORRIGIDO | rev.2 §5.2 SV-02 | Stress test | SV-02 marcado RISCO |
| C4 | Baixo | Severidade | RC0 | CORRIGIDO | rev.2 §5.3 AND-04 | Revisão de impacto | AND-04 baixado para Baixo |
| C5 | Baixo | Cobertura | RC0 | CORRIGIDO | rev.2 §1 | Lista de lacunas | Rótulo quantitativo substituído por lacunas críticas |
| D1 | Médio | Documento | RC0 | CORRIGIDO | rev.2 título/autor | Revisão de título | “Revisão técnica estática” e autoria declarada |
| D2 | Médio | Cobertura | RC0 | CORRIGIDO | rev.2 §2 | Mapa de cobertura | Adicionado na rev.3 §2.4 |
| D3 | Médio | Âmbito | RC0 | CORRIGIDO | rev.2 Anexo B | Lista de exclusões | Adicionada na rev.3 §2.5 |
| D4 | Baixo | Método | RC0 | CORRIGIDO | rev.2 §2 | Declaração de diff | Ausência de diff Git declarada |
| D5 | Médio | Impacto | RC0 | CORRIGIDO | rev.2 §5.1/§5.2 | Reprodução | Impactos inferidos marcados RISCO |
| E1 | Médio | Estrutura | RC0 | CORRIGIDO | rev.2 documento inteiro | Sumário navegável | Sumário executivo tabular adicionado |
| E2 | Baixo | Estrutura | RC0 | CORRIGIDO | rev.2 §1/§3.3/§7/§8/Anexo A | Revisão de duplicação | Duplicação reduzida |
| E3 | Baixo | Evidência | RC0 | CORRIGIDO | rev.2 §5.3 | Referência primária | Uma referência primária por achado |
| E4 | Baixo | Change log | RC0 | CORRIGIDO | rev.2 cabeçalho | Change log | Secção 3 adicionada |
| E5 | Baixo | Nome/versão | RC0 | CORRIGIDO | rev.2 cabeçalho | Verificação de versão | rev.3 declarada no subtítulo |
| E6 | Médio | Enquadramento | RC0 | CORRIGIDO | rev.2 linha 9 | Revisão de texto | Rev.3 diz que avalia o código |
| DOC-01 | Médio | Documentação | RC0 | CORRIGIDO | `LibrarySync.kt:40`; `CloudSync.kt:62,200`; `PERSISTENCE-AND-SYNC.md:3,26,29,43` | `grep` de versões | Sync código 6 vs docs 5/4/3; AAD literal 4 |
| DOC-02 | Médio | Documentação | RC0 | CORRIGIDO | `Library.kt:18`; `architecture.md:85`; `IMPLEMENTATION-AUDIT.md:28,120` | `grep` de schema | Schema 13 vs 8 |
| DOC-03 | Médio | Documentação | RC0 | CORRIGIDO | `IMPLEMENTATION-AUDIT.md:112-117,152,226` | Revisão de doc | Identidade/versão/workflows desatualizados |
| DOC-04 | Médio | Documentação | RC0 | CORRIGIDO | `architecture.md:26,85,209,240-241,494-523` | Revisão de doc | “Sem backend”, schema 8, formato 5, `spotygram-` |
| DOC-05 | Médio | Documentação | RC0 | CORRIGIDO | `SECURITY.md:3`; `INDEPENDENT-AUDIT-REMEDIATION.md:7`; `README.md:6,69` | Revisão de política | Política de release contraditória |
| DOC-06 | Médio | Documentação | RC0 | CORRIGIDO | `INDEPENDENT-AUDIT-REMEDIATION.md:20,21,35` | Revisão de overclaims | Overclaims de remediação |
| DOC-07 | Médio | Documentação | RC0 | CORRIGIDO | `README.md:79`; `Knowledge.kt:49,99,196,245-265` | Revisão de privacidade | MusicBrainz/Wikipedia omitidos |
| DOC-08 | Médio | Documentação | RC0 | CORRIGIDO | `docs/third-party.md:8,55` | Revisão de doc | Linha truncada; OpenSSL tag/commit |

---

## RC1 — Servidor (19)

| ID | Severidade | Área | Wave | Estado | Evidência (file:line) | Teste exigido | Notas |
|---|---|---|---|---|---|---|---|
| SEC-01 | Crítico | Servidor | RC1 | CORRIGIDO | `ServerConfig.kt:20,21-23`; `HttpApi.kt:200`; `ServerMain.kt:16-17` | Arranque sem token falha; bind loopback | Bloqueador BLOQ |
| SEC-02 | Alto | Servidor | RC1 | CORRIGIDO | `HttpApi.kt:202-210`; `ServerMain.kt:80` | Token na query → 401; anúncio sem `http://` | Bloqueador BLOQ |
| SEC-03 | Médio | Servidor | RC1 | CORRIGIDO | `ServerPlatform.kt:35-41,104-116`; `ServerConfig.kt:70-78` | Teste de permissões 0700/0600 | — |
| SEC-04 | Médio | Servidor | RC1 | CORRIGIDO | `HttpApi.kt:22,131`; `MediaCache.kt:84-93` | Teste de abuso/rate-limit | Agravado por SV-01; Mitigado por pools/timeouts limitados; rate limiting por IP completo não implementado. |
| SEC-05 | Médio | Servidor | RC1 | CORRIGIDO | `HttpApi.kt:25-26,54-78` | `/healthz` só liveness | — |
| SEC-06 | Médio | Servidor | RC1 | CORRIGIDO | `MediaCache.kt:72-76` | Path traversal | Confinar `Track.path` |
| SEC-07 | Baixo | Servidor | RC1 | CORRIGIDO | `ServerMain.kt:120-129` | `readPassword` | Password 2FA ecoa; Não verificado sem TTY; usa readPassword quando existe consola. |
| SV-01 | Alto | Servidor | RC1 | CORRIGIDO | `HttpApi.kt:22,131`; `MediaCache.kt:84-93` | Carga: 8+ streams não esgotam workers | Bloqueador BLOQ; DoS inferido; Mitigado por pools/timeouts limitados; rate limiting por IP completo não implementado. |
| SV-02 | Alto | Servidor | RC1 | CORRIGIDO | `MediaCache.kt:41-62,97-107,119-131` | Stress: sem use-after-evict | Bloqueador BLOQ; corrida |
| SV-03 | Médio | Servidor | RC1 | CORRIGIDO | `MediaCache.kt:24,43,110-116` | Teste com tracks alias | Chavear por `fileId` |
| SV-04 | Médio | Servidor | RC1 | CORRIGIDO | `HttpApi.kt:80,115-119,160-161,183` | Teste HTTP por método/HEAD/`Allow` | P1, não bloqueador |
| SV-05 | Médio | Servidor | RC1 | CORRIGIDO | `HttpApi.kt:38-49` | Erro não expõe path/SQL | 500 genérico |
| SV-06 | Médio | Servidor | RC1 | CORRIGIDO | `ByteRanges.kt:16-18`; `HttpApi.kt:166-169` | Testes RFC 9110 | Multi-range/case/overflow |
| SV-07 | Médio | Servidor | RC1 | CORRIGIDO | `TdRouter.kt:23,59-77` | Create/close/reuse | Perda de updates |
| SV-08 | Médio | Servidor | RC1 | CORRIGIDO | `ServerConfig.kt:62-78` | Dois processos/corrupção | Chave atómica |
| SV-09 | Baixo | Servidor | RC1 | CORRIGIDO | `ServerPreferences.kt:38,41-55` | Teste de escrita | Preferências reportam sucesso falso |
| SV-10 | Baixo | Servidor | RC1 | CORRIGIDO | `ServerPlatform.kt:88-90`; `Library.kt:148` | `PRAGMA index_list` | Colisão de índice (inferência) |
| SV-11 | Baixo | Servidor | RC1 | CORRIGIDO | `ServerPlatform.kt:104-116` | Escrita atómica | Chave de sync |
| SV-12 | Baixo | Servidor | RC1 | CORRIGIDO | `HttpApi.kt:22,35-37` | `stop()` fecha executor | Primário; SV-OBS-1/2 fora do registo |

---

## RC2 — Integridade de release e supply chain (17)

| ID | Severidade | Área | Wave | Estado | Evidência (file:line) | Teste exigido | Notas |
|---|---|---|---|---|---|---|---|
| REL-01 | Alto | Release | RC2 | CORRIGIDO | `android-release.yml:4-6,145-146`; `auto-version-release.yml:23-30` | Push de tag sem gate não publica | Bloqueador BLOQ; gate contornável |
| REL-02 | Alto | Release | RC2 | CORRIGIDO | `android-release.yml:148-155` | Duas execuções não produzem assets diferentes | Bloqueador BLOQ; `--clobber`/mutável |
| CI-01 | Médio | CI | RC2 | CORRIGIDO | `mlib-baseline.yml:72-73,94-101`; `settings.gradle.kts:20` | `:server:test`, `assembleDebug`, lint | CI incompleto |
| CI-02 | Médio | CI | RC2 | CORRIGIDO | `android-release.yml:32-40` | Segredos só no job de assinatura | — |
| CI-03 | Médio | CI | RC2 | CORRIGIDO | `auto-version-release.yml:112-122`; `android-release.yml:98-134` | Falha de build não deixa tag pública | Tag antes de build; Falha antes da publicação dispara delete-tag-on-failure. |
| CI-04 | Baixo | CI | RC2 | CORRIGIDO | `android-release.yml:148-155` | Assets imutáveis | Consolidado em REL-02 |
| CI-05 | Baixo | CI | RC2 | CORRIGIDO | `android-release.yml:53-59`; `build-native.sh` | Toolchain fixa | Sobreposição com CI-11 |
| CI-06 | Baixo | CI | RC2 | CORRIGIDO | `android-release.yml:42-45,64-66` | Validar ref antes do checkout | Validação existe após checkout |
| CI-07 | Alto | CI | RC2 | CORRIGIDO | `android-release.yml:4-11,22-24`; `auto-version-release.yml:112-128` | Dispatch e tag não correm em paralelo | Bloqueador BLOQ; duplicação push+dispatch |
| CI-08 | Médio | CI | RC2 | CORRIGIDO | `android-release.yml:22-24,33,44` | Concurrency pela tag | `ref_name` vs tag |
| CI-09 | Médio | CI | RC2 | CORRIGIDO | `android-release.yml:19-20,42-45` | Nenhum passo de build acede a write | Token write |
| CI-10 | Médio | CI | RC2 | CORRIGIDO | `android-release.yml:32-40,145-146` | Release exige aprovação | Sem `environment` |
| CI-11 | Baixo | CI | RC2 | CORRIGIDO | `android-release.yml:53-59`; `build-native.sh` | `SOURCE_DATE_EPOCH`; toolchain fixa | Reprodutibilidade; Toolchain registada, não totalmente fixada. |
| DEP-01 | Médio | Dependências | RC2 | CORRIGIDO | `settings.gradle.kts`; `docs/third-party.md:8`; `build-native.sh:12` | Build falha com dep não verificada | Sem lockfile/SBOM; Lockfiles + verification-metadata.xml commitados; verificação Android lenient até regeneração com SDK. |
| LIC-01 | Médio | Licenças | RC2 | CORRIGIDO | `app/build.gradle.kts:103-106`; `docs/third-party.md:36-37` | APK contém avisos exigidos | AL2.0/LGPL2.1 excluídos |
| LIC-02 | Baixo | Licenças | RC2 | CORRIGIDO | `app/build.gradle.kts:26-33` | `Copy` falha se faltar licença | — |
| BUILD-01 | Alto | Build | RC2 | CORRIGIDO | `tools/build.sh:12-14`; `build-native.sh:43-44`; `android-release.yml:85-96` | Mudar pin força rebuild nativo | Bloqueador BLOQ; cache obsoleta |

---

## RC3 — Convergência do CloudSync (13)

| ID | Severidade | Área | Wave | Estado | Evidência (file:line) | Teste exigido | Notas |
|---|---|---|---|---|---|---|---|
| SYNC-01 | Crítico | CloudSync | RC3 | CORRIGIDO | `LibrarySync.kt:453,132-134,391-425`; `CloudSync.kt:564-579` | Round-trip com `art` local | Bloqueador BLOQ; “retry indefinido” inferido |
| SYNC-02 | Alto | CloudSync | RC3 | CORRIGIDO | `Library.kt:840-844,1429-1432`; `SpotygramApp.kt:708,1129`; `LibrarySync.kt:170,192` | Nenhum path no payload | Bloqueador BLOQ; modelo de ameaça na rev.3 |
| SYNC-03 | Médio | CloudSync | RC3 | CORRIGIDO | `LibrarySync.kt:391-425` vs `:187-196` | Sanitização de saída | — |
| SYNC-04 | Alto | CloudSync | RC3 | CORRIGIDO | `Library.kt:1374-1386`; `LibrarySync.kt:931-940` | Remoção converge entre 2 dispositivos | Bloqueador BLOQ |
| SYNC-05 | Alto | CloudSync | RC3 | CORRIGIDO | `Library.kt:823,840-841`; `LibrarySync.kt:820-821` | Brancos não apagam remoto | Bloqueador BLOQ |
| SYNC-06 | Médio | CloudSync | RC3 | ACEITE | `LibrarySync.kt:33-36,401-405` | Teste codifica decisão | Decisão: ressurreição vs permanência; Decisão de design: tombstones permanentes documentados e testados. |
| SYNC-07 | Médio | CloudSync | RC3 | CORRIGIDO | `LibrarySync.kt:618`; `Library.kt:306` | Troca de conta preserva playlists | Decisão: migrar ou preservar |
| SYNC-08 | Médio | CloudSync | RC3 | CORRIGIDO | `CloudSync.kt:353-359,688-702` | Memória com snapshot grande | Limite após materializar |
| SYNC-09 | Médio | CloudSync | RC3 | CORRIGIDO | `LibrarySync.kt:348-367,845-859,931-951` | Sem membros órfãos | `order` fora do conjunto retido |
| SYNC-10 | Baixo | CloudSync | RC3 | CORRIGIDO | `Library.kt:1278-1288` | Merge sem órfãos/progresso | `mergeTracks` |
| SYNC-11 | Baixo | CloudSync | RC3 | CORRIGIDO | `LibrarySync.kt:40`; `CloudSync.kt:62,200`; `SyncCrypto.kt:8-10` | Um único símbolo; compatibilidade | Constantes dispersas |
| LIB-02 | Médio | Dados locais | RC3 | CORRIGIDO | `Library.kt:594-601` | Prune inclui `album_tracks` | `pruneProfilePreviews` |
| LIB-03 | Médio | Dados locais | RC3 | CORRIGIDO | `Library.kt:1295,1316-1319`; `SettingsSheet.kt:156-166` | Export sem caminhos; IO | Export “sem segredos” |

---

## RC4 — Aquisição e dados locais (7)

| ID | Severidade | Área | Wave | Estado | Evidência (file:line) | Teste exigido | Notas |
|---|---|---|---|---|---|---|---|
| ACQ-01 | Alto | Aquisição | RC4 | CORRIGIDO | `MusicAcquisition.kt:181,515-526` | Crash durante revisão → retoma sem órfãos | Bloqueador BLOQ; revisão em memória |
| ACQ-02 | Alto | Aquisição | RC4 | CORRIGIDO | `MusicAcquisition.kt:1214-1220,1306-1309`; `SettingsSheet.kt:80`; `roadmap.md:172` | Destino recebe áudio | Bloqueador BLOQ; dedup cross-source |
| ACQ-03 | Médio | Aquisição | RC4 | CORRIGIDO | `MusicAcquisition.kt:770-783,788-789,940-951` | Rejeição falhada não aparece como sucesso | Best-effort |
| ACQ-04 | Médio | Aquisição | RC4 | CORRIGIDO | `MusicAcquisition.kt:526,537-542` vs `:684-694` | Retry de falhas parciais | — |
| ACQ-05 | Baixo | Aquisição | RC4 | CORRIGIDO | `Telegram.kt:41,112-165` | Pico sem crescimento ilimitado | Canal `updates` |
| LIB-01 | Alto | Dados locais | RC4 | CORRIGIDO | `Library.kt:926-935`; `LibraryMigrationTest.kt:139-156` | Teste-ponte 1998 → sem ano → 2024 | Bloqueador BLOQ; merge transitivo |
| MIG-01 | Baixo | Dados locais | RC4 | CORRIGIDO | `Library.kt:124-132`; `LibraryMigrationTest.kt:21-25` | Migração com `albums` pré-existente | Robustez condicional |

---

## RC5 — Segurança Android (15)

| ID | Severidade | Área | Wave | Estado | Evidência (file:line) | Teste exigido | Notas |
|---|---|---|---|---|---|---|---|
| AND-01 | Médio | Android | RC5 | CORRIGIDO | `AndroidManifest.xml:22-26`; `MainActivity.kt:39,149-163`; `AndroidPlatform.kt:429-446` | Intent pré-auth e quota | Partilha antes do lock; Verificação estática; build/instrumentação Android pendentes de runner com SDK. |
| AND-02 | Médio | Android | RC5 | CORRIGIDO | `PlaybackService.kt:96-109,468-488`; `shared/src/main/kotlin/app/spotygram/ServiceAccess.kt:4-46` | Controller não autorizado | `isTrusted` contorna allowlist; Verificação estática; build/instrumentação Android pendentes de runner com SDK. |
| AND-03 | Médio | Android | RC5 | CORRIGIDO | `MainActivity.kt:51-57`; `SpotygramApp.kt:17,1157` | Quota agregada | Bypass do lock; Verificação estática; build/instrumentação Android pendentes de runner com SDK. |
| AND-04 | Baixo | Android | RC5 | CORRIGIDO | `UpdateInstaller.kt:315-322`; `app/build.gradle.kts:15` | Update válido/inválido | Impacto limitado pelo assinante; Verificação estática; build/instrumentação Android pendentes de runner com SDK. |
| AND-05 | Médio | Android | RC5 | CORRIGIDO | `AndroidPlayer.kt:85-93` | Artwork por content URI/data | `file://`; Verificação estática; build/instrumentação Android pendentes de runner com SDK. |
| AND-06 | Médio | Android | RC5 | CORRIGIDO | `UpdateInstaller.kt:281-288` | `setPackage`/`PackageInstaller` | `ACTION_VIEW` implícito; Verificação estática; build/instrumentação Android pendentes de runner com SDK. |
| AND-07 | Médio | Android | RC5 | CORRIGIDO | `AndroidPlatform.kt:310-318,344-364` | Keystore/rotação | Sem desbloqueio; Verificação estática; build/instrumentação Android pendentes de runner com SDK. |
| AND-08 | Médio | Android | RC5 | CORRIGIDO | `MainActivity.kt:40-105,110-123` | Dispositivo sem PIN não mostra conteúdo | App-lock fail-open; Verificação estática; build/instrumentação Android pendentes de runner com SDK. |
| AND-09 | Médio | Android | RC5 | CORRIGIDO | `SettingsSheet.kt:98,750`; `CloudSync.kt:178-181` | Clipboard sensível | Verificação estática; build/instrumentação Android pendentes de runner com SDK. |
| AND-10 | Baixo | Android | RC5 | CORRIGIDO | `Library.kt:18`; `AndroidPlatform.kt:121-147`; `Telegram.kt:380-392` | Decidir cifra/FBE | BD não cifrada; Verificação estática; build/instrumentação Android pendentes de runner com SDK. |
| AND-11 | Baixo | Android | RC5 | CORRIGIDO | `AutoLibrary.kt:286-306`; `LibrarySync.kt:168-172,190-193` | Allowlist de capas | Leitura local; Verificação estática; build/instrumentação Android pendentes de runner com SDK. |
| AND-12 | Baixo | Android | RC5 | CORRIGIDO | `PlaybackService.kt:114-119,155-160,348` | Clamp de página/artwork | DoS de controlador; Verificação estática; build/instrumentação Android pendentes de runner com SDK. |
| AND-13 | Baixo | Android | RC5 | CORRIGIDO | `UpdateInstaller.kt:26,50-58,350-356`; `SettingsSheet.kt:158-166` | Limpar temporários | Verificação estática; build/instrumentação Android pendentes de runner com SDK. |
| AND-14 | Alto | Android | RC5 | CORRIGIDO | `PlaybackService.kt:96-109,468-488`; `shared/src/main/kotlin/app/spotygram/ServiceAccess.kt:4-46`; `ServiceAccessTest.kt` | `ServiceAccessTest` | Regressão do endurecimento AND-02: o controlador legacy sintético do Media3 (`LEGACY_CONTROLLER_VERSION`, package desconhecido, uid -1, não confiável) era rejeitado em `onGetSession`, pelo que `onBind` devolvia null e o Android Auto ficava a girar indefinidamente; a autorização passa a ficar em `onConnect` com o package/UID reais. |
| THEME-01 | Baixo | Android | RC5 | CORRIGIDO | `values-night/styles.xml:2`; `AndroidManifest.xml` | Tema noturno aplica | Nome `Theme.Spotygram` vs `Theme.MLib`; Verificação estática; build/instrumentação Android pendentes de runner com SDK. |

---

## RC6 — Testes, privacidade, i18n, desktop e manutenção (11)

| ID | Severidade | Área | Wave | Estado | Evidência (file:line) | Teste exigido | Notas |
|---|---|---|---|---|---|---|---|
| TEST-01 | Baixo | Testes | RC6 | CORRIGIDO | `SignedBundleTest.kt:38-63` | Bundle positivo/negativo | Teste não chega à chave |
| KNW-01 | Médio | Knowledge | RC6 | CORRIGIDO | `Knowledge.kt:30,55-60,250-271,278` | Validação de relevância | Primeiro resultado sem score |
| KNW-02 | Médio | Knowledge | RC6 | CORRIGIDO | `Knowledge.kt:220,278,283,313-338` | Cache limitada/atómica | Sem lock |
| PRIV-01 | Médio | Privacidade | RC6 | CORRIGIDO | `Knowledge.kt:219-220,49,99,196,245-265`; `README.md:79` | Divulgação/limite | MusicBrainz/Wikipedia |
| I18N-01 | Médio | i18n | RC6 | CORRIGIDO | `MusicAcquisitionRules.kt:94,144`; `MusicAcquisition.kt:573,809` | Build EN sem sentinela PT | — |
| I18N-02 | Médio | i18n | RC6 | CORRIGIDO | `Knowledge.kt:105-131`; `AcquisitionSheet.kt:304,415`; `MusicAcquisition.kt:345,347,417` | Teste de literais | Literais PT |
| ART-01 | Baixo | Artwork | RC6 | CORRIGIDO | `AutoLibrary.kt:58-63,286-319` | Limites de data URI/memória | LRU estático |
| UPD-01 | Baixo | Updates | RC6 | CORRIGIDO | `AppUpdates.kt:61-67` | Throttle de updates | `lastSuccess` não usado |
| DESK-01 | Baixo | Desktop | RC6 | CORRIGIDO | `DesktopUpdater.kt:92-101` | Downgrade rejeitado | Sem monotonicidade estrita |
| DESK-02 | Baixo | Desktop | RC6 | CORRIGIDO | `DesktopNative.kt:111-120`; `TdRouter.kt:24-35` | Integridade de nativas | Sem verificação |
| DESK-03 | Baixo | Desktop | RC6 | CORRIGIDO | `desktop.yml:46,67` | Remover `SPOTYGRAM_STATE` | Workflow desativado |

---

## Verificação final

**Data:** 05-12-2026.

| Verificação | Resultado |
|---|---|
| `:server:test` | **52 testes** verdes |
| `:desktop:test` | **210 testes** verdes |
| Verificação de dependências | `--dependency-verification=strict` passa |
| `./gradlew help` | passa |
| Build Android | **não executado** neste ambiente (sem SDK/NDK) |

**Risco residual:**

- **Runtime Android:** as correções RC5/AND-* e THEME-01 têm verificação estática; build, lint e instrumentação em dispositivo ficam pendentes de runner com SDK.
- **Telegram/TDLib reais:** auth, encaminhamento ao destino, retry/duplicados e playlists de aquisição não foram exercitados contra uma conta/bot reais.
- **Runtime de CI/release:** os workflows RC2 são verificados estaticamente; assinatura, attestation/provenance, SBOM e publicação imutável só ficam provados numa execução real de CI.

**Nota sobre os estados:** `CORRIGIDO` significa código/configuração e teste de aceitação presentes na árvore consolidada; não substitui a validação runtime acima. `ACEITE` (SYNC-06) é decisão de design deliberada.

---

## Pós-remediação 0.1.44

**Data:** 06-12-2026.

Achados descobertos depois da consolidação 0.1.43 e corrigidos no patch 0.1.44. Todos passam a `CORRIGIDO` com correção implementada e validação de build/testes.

| ID | Severidade | Área | Wave | Estado | Evidência (file:line) | Teste exigido | Notas |
|---|---|---|---|---|---|---|---|
| UI-01 | Médio | UI | Pós-0.1.43 | CORRIGIDO | `HomeScreen.kt:50-54`; `SpotygramUI.kt:875` | "Adicionadas recentemente" sem duplicados com `hide_duplicates` ativo | Home aplica `library.duplicates.view` ao conjunto tocável quando `hideDuplicates` está ligado. |
| UI-02 | Médio | UI | Pós-0.1.43 | CORRIGIDO | `HomeScreen.kt:218-274` | Nome da playlist uma única vez; capa ou arte da primeira faixa | Mosaico deixa de repetir o nome; carrega capa local (`file`/`data`) ou `http`, com fallback para a primeira faixa e presets de género. |
| BUILD-02 | Médio | Build Android | Pós-0.1.43 | CORRIGIDO | `MainActivity.kt:258-266` | `assembleDebug` compila | `ClipData.Item.description` não compilava; usa o MIME ao nível da `ClipDescription`. |
| BUILD-03 | Médio | Build desktop | Pós-0.1.43 | CORRIGIDO | `tools/desktop-dependencies.py:57-60,100-125` | Verificação de dependências do desktop passa | `digest` devolvia bytes comparados com hex; passa a `hexdigest`, com `base64→hex` para a integridade TDLib e checksum hex direto do mpv. |
| LINT-01 | Médio | Lint Android | Pós-0.1.43 | CORRIGIDO | `AndroidManifest.xml:32` | `lintDebug` sem `MissingIntentFilterForMediaSearch` | Adicionada a ação `android.media.action.MEDIA_PLAY_FROM_SEARCH` ao `PlaybackService`. |
| LINT-02 | Baixo | Lint Android | Pós-0.1.43 | CORRIGIDO | `PlaybackService.kt:18,156` | `lintDebug` sem `WrongConstant` | Usa `SessionError.ERROR_BAD_VALUE` em vez de `LibraryResult.RESULT_ERROR_BAD_VALUE`. |
| LINT-03 | Baixo | Lint Android | Pós-0.1.43 | CORRIGIDO | `AcquisitionSheet.kt:18,33,489` | `lintDebug` sem `StateFlowValueCalledInComposition` | Estado da biblioteca lido com `collectAsStateWithLifecycle()` em vez de `.state.value`. |

**Baseline verde (06-12-2026):**

- Android `assembleDebug` + `lintDebug` — verdes.
- `:server:test` — **52 testes** verdes.
- `:desktop:test` — **210 testes** verdes.
- Imagem desktop — build verde.
- `--dependency-verification=strict` e `./gradlew help` — passam.

---

## Pós-remediação 0.1.45

**Data:** 06-12-2026.

Achados de inset inferior descobertos na auditoria de UI (`docs/mlib/UI-INSET-AUDIT.md`) e corrigidos no patch 0.1.45. Todos passam a `CORRIGIDO` com correção implementada e validação de build/testes.

| ID | Severidade | Área | Wave | Estado | Evidência (file:line) | Teste exigido | Notas |
|---|---|---|---|---|---|---|---|
| UI-03 | Alto | UI — Definições | Pós-0.1.44 | CORRIGIDO | `SettingsSheet.kt:76,112,123`; `SpotygramUI.kt:449,852-853` | Conteúdo do separador Definições acima do mini-player/dock | Novo parâmetro `embeddedInDock`; no tab não aplica `navigationBarsPadding()` e usa `bottom = LocalDockInset.current + 16.dp`. A sheet mantém `navigationBarsPadding()` sem somar o inset do dock. |
| UI-04 | Médio | UI — Detalhe de artista | Pós-0.1.44 | CORRIGIDO | `ArtistsScreen.kt:195` | Últimos itens do detalhe de artista não ficam atrás do dock | Substituído `bottom = 120.dp` fixo por `LocalDockInset.current + 24.dp`. |
| UI-05 | Baixo | UI — Fila de reprodução | Pós-0.1.44 | CORRIGIDO | `PlayerScreen.kt:472-474` | Últimas linhas da fila não ficam na área de gestos | `LazyColumn` da `QueueSheet` com `contentPadding = PaddingValues(bottom = 16.dp)`. |

**Auditoria:** `docs/mlib/UI-INSET-AUDIT.md` (registo canónico dos insets por ecrã e guia para novos ecrãs).

**Baseline verde (06-12-2026):**

- Baseline CI verde no commit `ace0858` (run 47702602185): Android `assembleDebug` + `lintDebug`, testes de servidor e imagem desktop.
- O baseline vermelho de 0.1.44 foi uma falha transitória de resolução do plugin-marker Kotlin, não um defeito de código; o retry do baseline resolveu.
- `:server:test` — **52 testes** verdes.
- `:desktop:test` — **210 testes** verdes.
- `--dependency-verification=strict` e `./gradlew help` — passam.

---

## Funcionalidades de áudio (versões 0.1.46–0.1.47)

**Data:** 06-12-2026.

> **Natureza:** estas entradas são **funcionalidades de produto** do roadmap (Wave 10 / qualidade de reprodução), **não achados de remediação**. Usam o estado `IMPLEMENTADO` para as distinguir de `CORRIGIDO`; não representam defeitos em aberto.

| ID | Área | Estado | Evidência (file:line) | Teste | Notas |
|---|---|---|---|---|---|
| AUD-01 | Equalizador local | IMPLEMENTADO | `AudioQuality.kt`; `SettingsSheet.kt` (secção `audio_quality`); `AndroidPlayer.kt:setEqualizer`; `MpvPlayer.kt:setEqualizer` | `AudioQualityTest` | Presets `OFF/FLAT/ROCK/POP/JAZZ/BASS/VOCAL`, 8 bandas ±12 dB, reposição. Android `android.media.audiofx.Equalizer`; desktop filtro `equalizer` via `af` do mpv. Local por dispositivo, fora de `LibrarySync.settings`. |
| AUD-02 | Normalização / ReplayGain | IMPLEMENTADO | `ReplayGain.kt`; `SettingsSheet.kt`; `AndroidPlayer.kt:setNormalization/setTrackReplayGain`; `MpvPlayer.kt:setNormalization` | `ReplayGainTest` | Lê ID3v2 (MP3) e Vorbis comment (FLAC); limita o ganho pelo pico para evitar clipping; pré-amplificação `-12..+12 dB`. Android `LoudnessEnhancer`; desktop `replaygain`/`replaygain-preamp`/`replaygain-clip`. MP4/OGG não suportados (devolvem `null`). |
| AUD-03 | Crossfade (fade interino) | REMOVIDO (0.1.49) | `Crossfade.kt`; `PlaybackQueue.kt`; `AndroidPlayer.kt`; `MpvPlayer.kt` | `CrossfadeTest` | O fade-out/fade-in interino e o volume `base * fade` foram removidos. O crossfade é sobreposição verdadeira ou transição normal, nunca fade. |
| AUD-04 | Crossfade verdadeiro (composto) | IMPLEMENTADO (consolidado 0.1.49) | `app/src/main/java/app/spotygram/CrossfadePlayer.kt`; `app/src/main/java/app/spotygram/AudioEffects.kt`; `shared/.../Crossfade.kt` (`TrueCrossfadeMachine`); `PlaybackService.kt`; `SettingsSheet.kt` (`crossfade_seconds`); PR #12 | `TrueCrossfadeTest` (11) | Player composto por dois `ExoPlayer` com pré-carregamento, sobreposição equal-power e handoff único; efeitos (EQ/`LoudnessEnhancer`) por motor. É o motor Android por omissão; a duração é a única definição. Sem segundo motor a transição é normal; se o composto falhar, o serviço usa um motor único, também sem fade. **Pendente:** validação de áudio em dispositivo e Android Auto/DHU. |

**Chaves locais:** `equalizer_preset`, `normalize_volume`, `normalize_preamp_db`, `crossfade_seconds`. Nenhuma entra em `LibrarySync.settings`; o formato de sync não muda.

**Racional (0.1.49):** o crossfade verdadeiro é agora o comportamento normal no Android e a duração é a única definição; `true_crossfade` e o fade simples foram removidos. O CI prova a compilação/lint e a máquina pura (`TrueCrossfadeTest`), mas a validação de áudio em dispositivo e Android Auto/DHU continua pendente. Se o composto não inicializar, o serviço mantém um motor único com transição normal, sem fade.

**Detalhe:** [`AUDIO-QUALITY-PLAN.md`](AUDIO-QUALITY-PLAN.md) (design e limites) e [`AUDIO-GAPS.md`](AUDIO-GAPS.md) (estado e pendentes).

---

## Atualizações e visibilidade do crossfade (0.1.48)

**Data:** 07-12-2026.

> **Natureza:** UPD-02 é uma correção de comportamento; CFV-01/CFV-02 são funcionalidades de visibilidade do crossfade. Usam `IMPLEMENTADO` para as distinguir dos achados de remediação `CORRIGIDO`. A validação de Android Auto/DHU continua pendente.

| ID | Área | Estado | Evidência (file:line) | Teste | Notas |
|---|---|---|---|---|---|
| UPD-02 | Atualizações | IMPLEMENTADO | `AppUpdates.kt:22,31-50,90-93,110-136`; `UpdateControls.kt:128-146`; PR #14 | `UpdateThrottleTest` | O throttle silencioso de 24 h foi substituído por uma janela de sucesso de **15 min**; `UpdateState.lastChecked` e “Última verificação” aparecem nas Definições; ativar `automatic` força uma verificação imediata. As verificações manuais continuam a ignorar a janela e o `Retry-After` do GitHub é respeitado. |
| CFV-01 | Crossfade — UI Fase 1 | IMPLEMENTADO | `CrossfadeUiState.kt`; `CrossfadeUi.kt`; `PlayerScreen.kt`; `SpotygramUI.kt`; `SettingsSheet.kt:910`; `PlaybackQueue.kt`; `CrossfadePlayer.kt`; PR #13 | `CrossfadeUiStateTest` | `CrossfadeUiState` partilhado; cartão A/B com ganhos, timeline e etiquetas no player completo; badge no mini-player; marcadores de entrada/saída na fila; modo efetivo e envelope nas Definições; UI partilhada no desktop. Substituído na 0.1.49 pelo chip compacto; o detalhe histórico fica registado. |
| CFV-02 | Crossfade — notificação/Auto Fase 2 | IMPLEMENTADO | `CrossfadeMetadata.kt`; `CrossfadeArtwork.kt`; `CrossfadePlayer.kt`; `PlaybackService.kt`; PR #15 | `CrossfadeUiStateTest` | Subtítulo `Crossfade: A → B` e arte gerada com badge `XF` no início da sobreposição, limpos no handoff; logs `MLibCrossfade`; sem layout personalizado nem progresso falso. A variante FADE foi removida na 0.1.49. **Limite:** a metadata é publicada no início e não acompanha continuamente o progresso se a superfície ignorar atualizações a meio; **validação Android Auto/DHU e dispositivo pendente**. |

**Detalhe:** [`CROSSFADE-VISIBILITY.md`](CROSSFADE-VISIBILITY.md) (Fase 1+2, limite de metadata e validação pendente).

---

## Consolidação do crossfade (0.1.49)

**Data:** 07-12-2026.

> **Natureza:** consolidação funcional e de UI. Remove o estado experimental e o caminho de fade; mantém
> a sobreposição verdadeira como comportamento normal no Android.

| ID | Área | Estado | Evidência (file:line) | Teste | Notas |
|---|---|---|---|---|---|
| CFV-03 | Crossfade — configuração | IMPLEMENTADO | `SpotygramApp.kt` (`crossfadeSeconds`); `SettingsSheet.kt`; `PlaybackService.kt` | `CrossfadeTest`; `CrossfadeUiStateTest` | `crossfade_seconds` (Off/2/4/6/8/12/15/20/30/45/60) é a única definição. `true_crossfade` foi removida das preferências, strings, UI e testes. O composto é o motor Android por omissão; a duração é lida em execução. |
| CFV-04 | Crossfade — fade fallback | REMOVIDO | `Crossfade.kt`; `PlaybackQueue.kt`; `CrossfadePlayer.kt`; `AndroidPlayer.kt`; `MpvPlayer.kt` | `CrossfadeTest`; `TrueCrossfadeTest` | Removidos `CrossfadePhase.FALLBACK`, `simpleFadeGains`, `fadeFactor`, `fadeOutDelayMs`, `shouldFadeTransition`, `setFade`/`setCrossfade` e o volume `base * fade`. Sem segundo motor, a transição é normal; se o composto falhar, usa-se um motor único sem fade. |
| CFV-05 | Crossfade — UI compacta | IMPLEMENTADO | `CrossfadeUi.kt`; `PlayerScreen.kt`; `SpotygramUI.kt`; `CrossfadeMetadata.kt`; `CrossfadeArtwork.kt` | `CrossfadeUiStateTest` | O player completo mostra XF + “Crossfade · N s” e opcionalmente `A → B`; sem barras/timeline/ganhos. Mini-player e fila mantêm XF/entrada/saída. Notificação/Auto mantêm `Crossfade: A → B` e badge XF. |
| CFV-06 | Crossfade — validação | PENDENTE | — | — | Falta validar áudio em dispositivo e metadata/artwork em Android Auto/DHU. |

**Detalhe:** [`CROSSFADE-VISIBILITY.md`](CROSSFADE-VISIBILITY.md).

---

## Correção pós-0.1.49 — deteção de atualizações e ganho no crossfade

**Data:** 07-12-2026. **Branch:** `fix/update-and-crossfade-gain` (a partir de `main` 0.1.49; merged em `main` via PR #17 e publicado na 0.1.50).

| ID | Área | Estado | Evidência (file:line) | Teste | Notas |
|---|---|---|---|---|---|
| UPD-03 | Atualizações | IMPLEMENTADO | `AppUpdates.kt`; `SpotygramUI.kt`; `UpdateControls.kt` | `UpdateThrottleTest` | Removida a janela de sucesso de 15 min: cada abertura em foreground verifica novamente e uma verificação periódica de 15 min corre enquanto a UI está em `STARTED` (para quando sai de foreground; sem agendamento em background). Mantêm-se a “Última verificação”, o backoff de falha de 10 min e o `Retry-After`. Uma versão nova não dispensada gera snackbar `update_available` uma vez por versão (`notified` nas preferências), além do banner existente; as verificações manuais continuam a ignorar a janela local. |
| CFV-07 | Crossfade — ganho de entrada | IMPLEMENTADO | `PlaybackQueue.kt` (`scheduleCrossfade`, `preloadNextReplayGain`, `onCrossfadeHandoff`); `AudioEffects.kt`; `LoudnessSetting.kt` | `LoudnessSettingTest`; `TrueCrossfadeTest` | O ReplayGain da faixa de entrada é calculado e aplicado ao motor B (`setNextTrackReplayGain`) e aguardado (até 750 ms) antes de `beginCrossfade`. No handoff, o `LoudnessEnhancer` só é desativado/reativado quando o alvo muda (`loudnessNeedsUpdate`), pelo que a reaplicação é idempotente e não introduz dip. Logs `MLibCrossfade` mostram próximo/início/handoff. Sem ficheiro local/ganho não há normalização fabricada. |

> **Validação (0.1.50):** a publicação de **0.1.50** é o teste real da deteção automática a partir de 0.1.49; se a app já estiver na 0.1.50, não é esperada atualização. A validação de áudio do crossfade em dispositivo (`adb logcat -s MLibCrossfade`) e em Android Auto/DHU continua pendente.

---

## Smart Library A+B (0.1.51)

**Data:** 07-12-2026.

> **Natureza:** funcionalidade de produto (Fase A+B da Smart Library), não achado de remediação. Usa `IMPLEMENTADO`; as Fases C/D continuam pendentes e não são reivindicadas aqui.

| ID | Área | Estado | Evidência (file:line) | Teste | Notas |
|---|---|---|---|---|---|
| SL-01 | Metadados por faixa | IMPLEMENTADO | `Library.kt` (schema 14, `addTrackFacetStorage`, `backfillTrackFacets`, `updateTrackMetadata`); `TrackFacets.kt`; `LibrarySync.kt` | `SmartLibraryTest` | `tracks.year`/`tracks.genre` com índices `tracks_year`/`tracks_genre` e backfill a partir de `album_tracks`/`albums`; `TrackFacets` aplica o fallback de álbum; edição por faixa; sync LWW no descritor de faixa (wire format 6 inalterado). |
| SL-02 | Explorar / árvore de facetas | IMPLEMENTADO | `SmartLibrary.kt`; `BrowseScreen.kt`; `SpotygramUI.kt`; `shared/src/main/res/values*/strings.xml` | `SmartLibraryTest` | Entrada **Explorar** na Biblioteca; raízes Décadas/Géneros/Artistas/Álbuns/Sem metadados; drill-down Década→Género→Artista→Álbum→Faixas; Tocar tudo/Aleatório por nível; breadcrumbs; grupos desconhecidos; edição de ano/género por faixa ou pelo álbum. |
| SL-03 | Validação | IMPLEMENTADO (desktop/CI) | — | 281 desktop + 52 server | Testes verdes na 0.1.51 e baseline Android em CI; a validação em dispositivo do fluxo Explorar continua recomendada. |

**Limite:** Fase C (coleções inteligentes guardadas) e Fase D (Android Auto) **não** estão implementadas; ver [`SMART-LIBRARY-ORGANIZATION.md`](SMART-LIBRARY-ORGANIZATION.md).

---

## Metadata Center M1 (0.1.52)

**Data:** 07-12-2026.

> **Natureza:** funcionalidade de produto. O M1 é **local** (tags do ficheiro + fallback do álbum); os fornecedores externos MusicBrainz/iTunes/Deezer são M2 e **não** são reivindicados aqui.

| ID | Área | Estado | Evidência (file:line) | Teste | Notas |
|---|---|---|---|---|---|
| MC-01 | Schema/proveniência | IMPLEMENTADO | `Library.kt` (schema 15, `addTrackMetadataStorage`, `backfillTrackMetadataSources`, `createMetadataHistoryStorage`, `metadata_jobs`, `metadata_changes`); `Models.kt` | `MetadataBulkTest`; `LibraryMigrationTest` | `year_source`/`year_locked` e `genre_source`/`genre_locked`; migração aditiva; valores anteriores ficam `LEGACY` (idempotente); histórico do último lote com valores anteriores. |
| MC-02 | Sync aditivo | IMPLEMENTADO | `LibrarySync.kt` (descritor de faixa e validação) | `MetadataBulkTest`; `LibrarySyncConvergenceTest` | `*_source`/`*_locked` viajam no descritor; wire format **6** inalterado; clientes antigos ignoram os campos; locks são monotónicos (um lock não é removido por outro dispositivo). |
| MC-03 | Tags locais | IMPLEMENTADO | `MetadataTags.kt` | `MetadataTagsTest` | ID3v2.2/2.3/2.4 (`TYER`/`TDRC`, `TCON`) e FLAC/Vorbis (`DATE`/`YEAR`, `GENRE`); leitura limitada; outros contentores/ficheiros inválidos devolvem `null`; nada é escrito nos ficheiros. |
| MC-04 | Lote seguro | IMPLEMENTADO | `Library.kt` (`previewMissingMetadata`, `applyMissingMetadata`, `undoLastMetadataJob`, `updateTrackMetadata(..., protect)`) | `MetadataBulkTest` | Preenche só ano/género vazios e desbloqueados, primeiro por tag e depois pelo álbum; `USER`/`locked`/valores existentes não são tocados; undo repõe o lote e preserva edições manuais posteriores. |
| MC-05 | UI | IMPLEMENTADO | `MetadataScreen.kt`; `TrackMetadataDialog.kt`; `TrackActions.kt`; `BrowseScreen.kt`; `SpotygramUI.kt`; `values*/strings.xml` | `LocalizationGuardTest` | Chip **Metadados** na Biblioteca com contagens/filtros, preview/apply/undo; **Editar metadados** em Música e Explorar com fonte e proteção; edição manual grava `USER` e bloqueia por omissão, com desbloqueio explícito. |
| MC-06 | Validação | IMPLEMENTADO (desktop/CI) | — | 300 desktop + 52 server | Suite verde na 0.1.52; baseline Android em CI; validação em dispositivo do fluxo de metadados continua recomendada. |

**Limite:** M2 foi implementado na 0.1.53 (ver secção seguinte); M3 (fingerprint/AcoustID, edição em lote de campos, histórico mais rico) **não** está implementado. Ver [`METADATA-BULK-UPDATE.md`](METADATA-BULK-UPDATE.md).

---

## Metadata Center M2 (0.1.53)

**Data:** 07-12-2026.

> **Natureza:** funcionalidade de produto. O M2 acrescenta a pesquisa online ao Centro de Metadados, mas mantém a regra do M1: só campos vazios e desbloqueados são escritos. O M3 (fingerprint/AcoustID, edição em lote e histórico mais rico) **não** é reivindicado aqui.

| ID | Área | Estado | Evidência (file:line) | Teste | Notas |
|---|---|---|---|---|---|
| MC2-01 | Fornecedores externos | IMPLEMENTADO | `MetadataRemote.kt` (`MetadataProvider`, parsers iTunes/Deezer/MusicBrainz, `HttpMetadataRemote`) | `MetadataRemoteTest` | iTunes e Deezer por omissão no wizard; MusicBrainz opcional e mais lento. Normalização NFKD, remoção de feat/prod e rejeição de variantes karaoke/cover/tribute/live. |
| MC2-02 | Matching/confiança | IMPLEMENTADO | `MetadataRemote.kt` (`confidence`, `metadataConfidence`, `bestCandidate`, limiares 0,75/0,5) | `MetadataRemoteTest` | Pesos para artista/título/álbum/duração e score MusicBrainz; abaixo de 0,75 não escreve, 0,5–0,75 fica ambígua e um conflito de variante vale 0. |
| MC2-03 | Cache/rate limits | IMPLEMENTADO | `MetadataRemote.kt` (`MetadataLookupCache`, `nextRequestAt`, `providerLocks`) | `MetadataRemoteTest` | Cache em disco de 30 dias, 500 entradas/8 MB, escrita atómica e recuperação de corrupção; 250 ms iTunes/Deezer e 1,1 s MusicBrainz, serializados por fornecedor. |
| MC2-04 | Álbum-primeiro + fallback | IMPLEMENTADO | `MetadataEnrichment.kt` (`preview`, `AlbumGroup`, `applyMatch`) | `MetadataEnrichmentTest` | Consulta cada álbum uma vez e preenche o grupo; faixas sem álbum ou ainda em falta passam a lookup individual; ano e género podem vir de fornecedores diferentes. |
| MC2-05 | Escrita segura | IMPLEMENTADO | `MetadataEnrichment.kt` (só `year == 0`/género vazio e `!locked`); `Library.applyMissingMetadata` | `MetadataEnrichmentTest`; `MetadataBulkTest` | Só campos vazios/desbloqueados; `USER`, valores existentes e `LEGACY` protegidos; preview/apply/undo do M1; ambíguas, sem match e erros são reportados sem escrita. |
| MC2-06 | UI/privacidade | IMPLEMENTADO | `MetadataScreen.kt`; `values/strings.xml`; `values-pt-rPT/strings.xml` | `LocalizationGuardTest` | **Procurar metadados online** com seleção explícita, aviso de privacidade (só corre ao iniciar, envia artista/título/álbum/duração, sem background, cache local), progresso `feito/total`, **Cancelar**, contagens por fornecedor e aplicação pelo job/undo do M1. |
| MC2-07 | Validação | IMPLEMENTADO (desktop/CI) | — | 328 desktop + 52 server | Suite verde na 0.1.53; baseline Android em CI; validação em dispositivo do wizard (rede lenta/offline, cancelar/retomar) continua recomendada. |

**Limite:** M3 (fingerprint/AcoustID, edição em lote de campos, histórico/rollback mais rico) **não** está implementado; a pesquisa online corre em foreground e não há serviço persistente para bibliotecas muito grandes. O desbloqueio por campo existe na edição individual, não num gestor dedicado do Centro. Ver [`METADATA-BULK-UPDATE.md`](METADATA-BULK-UPDATE.md).

---

## Metadata Center M2 — velocidade local-first (0.1.54)

**Data:** 07-12-2026.

> **Natureza:** otimização de desempenho do M2. Não altera a regra de segurança do M1: só campos vazios e desbloqueados são escritos, e `USER`/`LEGACY` continuam protegidos. Não promete tempos fixos.

| ID | Área | Estado | Evidência (file:line) | Teste | Notas |
|---|---|---|---|---|---|
| MC2S-01 | Tags locais/platforma | IMPLEMENTADO | `MetadataTags.kt` (`platformYear`); `SpotygramApp.kt` (`LocalMetadataSource` chama `Platform.metadata`) | `MetadataTagsTest`; `MetadataEnrichmentTest` | `Platform.metadata(path)` cobre MP4/M4A e é tentado antes de `MetadataTags` e do álbum; preenchimentos `TAG` não geram rede. |
| MC2S-02 | Agrupamento por álbum | IMPLEMENTADO | `MetadataEnrichment.kt` (`AlbumGroup`, `localAlbums`, `groups`) | `MetadataEnrichmentTest` | Grupos a partir do álbum ligado e das tags locais de álbum/artista; cada álbum é consultado uma vez e só as faixas restantes vão a lookup individual. |
| MC2S-03 | Concorrência/limites | IMPLEMENTADO | `MetadataEnrichment.kt` (`METADATA_DEFAULT_CONCURRENCY = 4`, chunks); `MetadataRemote.kt` (`MetadataProvider`, `Semaphore`, 250/250/1100 ms) | `MetadataEnrichmentTest`; `MetadataRemoteTest` | 4 grupos/faixas por omissão; Deezer 3, iTunes 2 e MusicBrainz 1 em curso; cache não passa pelo limitador. |
| MC2S-04 | UI/progresso | IMPLEMENTADO | `MetadataScreen.kt` (contagem `TAG`, nota MusicBrainz, decorrido/ETA/ritmo); `strings.xml`/`values-pt-rPT` | `LocalizationGuardTest` | Preenchimentos locais aparecem separados e o progresso mostra decorrido, ETA e ritmo. |
| MC2S-05 | Validação | IMPLEMENTADO (desktop/CI) | — | 336 desktop + 52 server | Suite verde na 0.1.54; baseline Android em CI. Validação em dispositivo (rede lenta/offline, cancelar/retomar) continua recomendada. |

**Limites:** MusicBrainz ~1 pedido/s; quotas de iTunes/Deezer; ficheiros sem tags nem álbum continuam a precisar de lookup por faixa; não há promessa de tempo fixo. Ver [`METADATA-BULK-UPDATE.md`](METADATA-BULK-UPDATE.md).

---

## Metadata Center — fluxo consolidado M1→M2 (0.1.55)

**Data:** 07-12-2026.

> **Natureza:** consolidação de produto/UI sobre o M1 e o M2 já existentes. A regra de segurança
> não muda: só campos vazios e desbloqueados são escritos, e `USER`/`LEGACY` continuam protegidos.
> **M3 fingerprint/AcoustID não está implementado** nesta versão.

| ID | Área | Estado | Evidência (file:line) | Teste | Notas |
|---|---|---|---|---|---|
| MCC-01 | Fluxo único M1→M2 | IMPLEMENTADO | `MetadataScreen.kt` (`startCombined`, `previewAllMetadata`); `SpotygramApp.kt` | `MetadataCombinedTest` | **Preencher metadados em falta** corre primeiro a etapa local do M1 (plataforma/tags/álbum) e depois o M2 online apenas para o que falta; um único preview/apply/undo. |
| MCC-02 | Fornecedores/privacidade | IMPLEMENTADO | `MetadataScreen.kt` (seleção iTunes/Deezer/MusicBrainz, aviso); `strings.xml`/`values-pt-rPT` | `LocalizationGuardTest` | Seleção explícita e aviso de privacidade; sem fornecedores a execução é local-only e não faz rede, com aviso na UI. |
| MCC-03 | Progresso/ETA/cancelar | IMPLEMENTADO | `MetadataScreen.kt` (etapas local/online, decorrido/ETA/ritmo, cancelar) | `MetadataCombinedTest`; `LocalizationGuardTest` | Etapas visíveis, tempo decorrido, ETA e cancelamento; sem tarefa em segundo plano. |
| MCC-04 | Edição em lote filtrada | IMPLEMENTADO | `MetadataBulk.kt` (`planBulkMetadata`); `MetadataScreen.kt` (`BulkMetadataDialog`) | `MetadataCombinedTest`; `MetadataBulkTest` | Definir/limpar ano e género, proteger/desbloquear; preview das faixas afetadas; campos bloqueados só mudam com inclusão explícita. |
| MCC-05 | Segurança | IMPLEMENTADO | `MetadataBulk.kt`; `MetadataEnrichment.kt`; `Library.applyMissingMetadata` | `MetadataBulkTest`; `MetadataEnrichmentTest` | Só vazios/desbloqueados; `USER`/`LEGACY` protegidos; nenhuma correspondência abaixo do limiar é escrita; undo preserva edições manuais posteriores. |
| MCC-06 | M3 fingerprint/AcoustID | **NÃO IMPLEMENTADO** | — | — | Exige Chromaprint nativo (Android/desktop) e uma chave AcoustID; não há Chromaprint nem pedidos AcoustID no projeto. |
| MCC-07 | Validação | IMPLEMENTADO (desktop/CI) | — | 342 desktop + 52 servidor | Suite verde na 0.1.55; baseline Android em CI. Validação em dispositivo (rede lenta/offline, cancelar/retomar, lote real) continua recomendada. |

**Limite:** o M3 não está incluído; a edição em lote continua limitada a ano/género e
proteção/desbloqueio, e a pesquisa online corre em foreground. Ver
[`METADATA-BULK-UPDATE.md`](METADATA-BULK-UPDATE.md).

---

## Metadata Center — tarefa em segundo plano (0.1.56)

**Data:** 07-12-2026.

> **Natureza:** a execução do fluxo consolidado passa a sobreviver a sair do ecrã/app. A
> aplicação continua explícita: a pré-visualização Ready é persistida, mas nunca aplicada
> automaticamente. **M3 fingerprint/AcoustID continua não implementado.**

| ID | Área | Estado | Evidência (file:line) | Teste | Notas |
|---|---|---|---|---|---|
| MCB-01 | Serviço Android | IMPLEMENTADO | `MetadataService.kt` (`dataSync`, progresso/cancelar, conclusão); `AndroidPlatform.kt` | baseline Android; `MetadataJobStoreTest` | Serviço em foreground; a app pode ser minimizada ou o ecrã abandonado; ao voltar mostra Running/Ready. |
| MCB-02 | Persistência Ready | IMPLEMENTADO | `MetadataJob.kt` (`MetadataPendingStore`); `SpotygramApp.kt` (`metadata-pending.json`) | `MetadataJobStoreTest` | JSON versionado, escrita atómica, permissões privadas; **Aplicar**/**Descartar** explícitos; sem auto-apply. |
| MCB-03 | Desktop in-process | IMPLEMENTADO | `Platform.kt` (`startMetadataJob` em `app.scope`) | 348 desktop | Corre no âmbito da app e emite aviso de conclusão. |
| MCB-04 | Notificações Android 13+ | IMPLEMENTADO | `MainActivity.kt` (`POST_NOTIFICATIONS`); `AndroidManifest.xml` | baseline Android | Pedido uma vez; recusa não bloqueia a tarefa. |
| MCB-05 | Segurança | IMPLEMENTADO | `SpotygramApp.kt` (`applyMetadataJob`, `discardMetadataJob`) | `MetadataJobStoreTest`; suites de metadados | Só vazios/desbloqueados; `USER`/`LEGACY` protegidos; sem escritas silenciosas. |
| MCB-06 | M3 fingerprint/AcoustID | **NÃO IMPLEMENTADO** | — | — | Continua a exigir Chromaprint nativo e uma chave AcoustID. |
| MCB-07 | Validação | IMPLEMENTADO (desktop/CI) | — | 348 desktop + 52 servidor | Suite verde na 0.1.56; baseline Android em CI. Validação em dispositivo (Doze/OEM, permissão de notificações, rede lenta/offline, cancelar/retomar) recomendada. |

**Limites:** Doze/OEM podem atrasar ou matar o serviço; sem permissão de notificações o progresso
não é visível; a execução em segundo plano não aplica nada sozinha. Ver
[`METADATA-BULK-UPDATE.md`](METADATA-BULK-UPDATE.md).

---

## Metadata Center — entrada nas Definições (0.1.57)

**Data:** 08-12-2026.

> **Natureza:** mudança de ponto de entrada apenas. O motor de metadados, a tarefa em segundo
> plano e o fluxo consolidado num só botão não mudam. **M3 fingerprint/AcoustID continua não
> implementado**, e algumas faixas continuam sem correspondência no M2.

| ID | Área | Estado | Evidência (file:line) | Teste | Notas |
|---|---|---|---|---|---|
| MCE-01 | Entrada na UI | IMPLEMENTADO | `SettingsSheet.kt` (`ActionRow`/`metadata_center`); `SpotygramUI.kt` (`onMetadata`) | `LocalizationGuardTest` | Linha **Metadados** na área de saúde/dados das Definições, no separador e na folha; chip removido da linha de filtros da Biblioteca. |
| MCE-02 | Navegação | IMPLEMENTADO | `SpotygramUI.kt` (`metadata = true`, `closeSheet`) | baseline Android | Abrir a partir da folha fecha-a e mostra o Centro; **Voltar** regressa ao separador subjacente; a partir do separador Definições, regressa às Definições. |
| MCE-03 | Strings | IMPLEMENTADO | `values/strings.xml`, `values-pt-rPT/strings.xml` (`metadata_center_help`) | `LocalizationGuardTest` | Ajuda EN/PT em paridade. |
| MCE-04 | Motor/tarefa | INALTERADO | `MetadataEnrichment.kt`; `MetadataService.kt` | suites de metadados | Motor M2, tarefa em segundo plano e fluxo num só botão sem alterações. |
| MCE-05 | M3 fingerprint/AcoustID | **NÃO IMPLEMENTADO** | — | — | Continua a exigir Chromaprint nativo e uma chave AcoustID. |
| MCE-06 | Validação | IMPLEMENTADO (desktop/CI) | — | 52 servidor + 348 desktop | Suite verde na 0.1.57; baseline Android em CI. |

**Limites:** a mudança é apenas de entrada/navegação; o comportamento do motor e da tarefa não
muda. Ver [`METADATA-BULK-UPDATE.md`](METADATA-BULK-UPDATE.md).

---

## Crossfade — contrato de ganho/timing P0 (0.1.58)

**Data:** 08-12-2026.

> **Natureza:** correção de som/timing do crossfade; **não** é normalização de loudness. A **P1
> (normalização medida) NÃO está incluída**, e a validação de áudio em dispositivo/Android Auto
> continua pendente.

| ID | Área | Estado | Evidência (file:line) | Teste | Notas |
|---|---|---|---|---|---|
| CFP-01 | Gate de overlap | IMPLEMENTADO | `ReplayGain.kt` (`NextGainTarget`, `crossfadeTargetResolved`); `PlaybackQueue.kt` (`preloadNextReplayGain`) | `ReplayGainReadinessTest` | Sem alvo resolvido não há sobreposição; um resultado “sem tags” resolvido é um alvo válido. |
| CFP-02 | Timeout | IMPLEMENTADO | `PlaybackQueue.kt` (`withTimeoutOrNull(CROSSFADE_GAIN_WAIT_MS)`, `skipping overlap`) | `ReplayGainReadinessTest` | O timeout salta a sobreposição e usa o avanço normal, em vez de fazer fade sem ganho. |
| CFP-03 | Alvo antigo | IMPLEMENTADO | `PlaybackQueue.kt` (`preloadNextReplayGain`, `setNextTrackReplayGain(null,null)`) | `ReplayGainReadinessTest` | Limpeza síncrona do motor inativo em cada mudança de next. |
| CFP-04 | Job atrasado | IMPLEMENTADO | `PlaybackQueue.kt` (`onCrossfadeHandoff` cancela `nextReplayGainJob`) | `TrueCrossfadeTest` | Um job concluído após o handoff não é aplicado ao motor errado. |
| CFP-05 | Handoff | IMPLEMENTADO | `PlaybackQueue.kt` (`applyReplayGain(id, handoff, reason)`); `CrossfadePlayer.kt` (`finishHandoff`) | `TrueCrossfadeTest` | Sem reaplicação pós-handoff; alvo em cache aplicado sincronamente; AUTO sem alvo aplica neutro. |
| CFP-06 | Becoming-noisy | IMPLEMENTADO | `CrossfadePlayer.kt` (`transferFocus`) | `TrueCrossfadeTest` | O becoming-noisy é transferido para o motor de entrada no handoff. |
| CFP-07 | Diagnóstico | IMPLEMENTADO | `AudioEffects.kt`, `CrossfadePlayer.kt`, `PlaybackQueue.kt` | — | Logs `MLibCrossfade` com motor A/B, sessão, alvo, aplicado, volumes e foco/noisy. |
| CFP-08 | Cancel no HANDOFF | IMPLEMENTADO | `Crossfade.kt` (`TrueCrossfadeMachine.cancel`) | `TrueCrossfadeTest` | `cancel()` durante HANDOFF colapsa para IDLE. |
| CFP-09 | Normalização de loudness (P1) | **NÃO INCLUÍDO** | — | — | Continua a ser ReplayGain por tags locais em MP3/FLAC; sem LUFS/true peak/limiter. |
| CFP-10 | Validação | PENDENTE (dispositivo) | — | 52 servidor + 355 desktop; baseline Android | Falta validar áudio em dispositivo: logs, loader lento, job atrasado, nível no handoff, becoming-noisy, Android Auto/DHU. |

**Limites:** a correção garante o contrato de ganho/timing no código, mas o nível final depende do
`LoudnessEnhancer` de cada OEM, que só se valida em dispositivo. Ver
[`CROSSFADE-NORMALIZATION-AUDIT.md`](CROSSFADE-NORMALIZATION-AUDIT.md).

---

## Crossfade — durações até 60 s (0.1.59)

**Data:** 09-12-2026.

> **Natureza:** extensão da lista de durações do crossfade Android; **não** é normalização de
> loudness. A **P1 (normalização medida) NÃO está incluída** e a validação de áudio em
> dispositivo/Android Auto continua pendente.

| ID | Área | Estado | Evidência (file:line) | Teste | Notas |
|---|---|---|---|---|---|
| CFX-01 | Durações permitidas | IMPLEMENTADO | `Crossfade.kt` (`ALLOWED_CROSSFADE_SECONDS`) | `CrossfadeTest` | Lista passa a `0, 2, 4, 6, 8, 12, 15, 20, 30, 45, 60`; normalização para o valor mais próximo inalterada. |
| CFX-02 | Diálogo rolável | IMPLEMENTADO | `SettingsSheet.kt` (`heightIn(max = 420.dp).verticalScroll(...)`) | baseline Android | As 11 opções continuam alcançáveis em ecrãs pequenos. |
| CFX-03 | Faixas curtas | IMPLEMENTADO | `Crossfade.kt` (`trueCrossfadeFadeMs`, `crossfadeDelayMs`) | `CrossfadeTest`; `TrueCrossfadeTest` | A sobreposição é encurtada ao tempo restante e saltada quando não há espaço. |
| CFX-04 | Normalização (P1) | **NÃO INCLUÍDO** | — | — | Continua a ser ReplayGain por tags locais em MP3/FLAC; sem LUFS/true peak/limiter. |
| CFX-05 | Validação | PENDENTE (dispositivo) | — | suites server/desktop; baseline Android | Falta validar áudio em dispositivo e Android Auto/DHU. |

**Limites:** a lista e o scroll são a única mudança desta versão; o contrato de ganho/timing da
0.1.58 e a normalização para o valor mais próximo mantêm-se.

---

## Crossfade — latch de agendamento/ganho (0.1.62)

**Data:** 09-12-2026.

> **Natureza:** correção do latch de agendamento/ganho do crossfade; **não** é normalização de
> loudness. A **P1 (normalização medida) NÃO está incluída** e a validação de áudio em
> dispositivo/Android Auto continua pendente.

| ID | Área | Estado | Evidência (file:line) | Teste | Notas |
|---|---|---|---|---|---|
| CFL-01 | Agendamento / fade encurtado | IMPLEMENTADO | `Crossfade.kt` (`crossfadeStartDelayMs`); `PlaybackQueue.kt` (`scheduleCrossfade`) | `CrossfadeSchedulingTest` | Dentro da janela o atraso é 0 e inicia-se um fade encurtado (`trueCrossfadeFadeMs`) em vez de retornar; uma faixa já terminada devolve -1. |
| CFL-02 | Higiene da chave / retry | IMPLEMENTADO | `PlaybackQueue.kt` (`crossfadeStartKey`, `scheduleCrossfade`) | `CrossfadeSchedulingTest` | A chave só é reivindicada após validação e é limpa em todos os abortos (`id_changed`, `not_playing_after_wait`, `no_next`, `gain_not_ready`, `begin_rejected`, `ended`), permitindo que um `onEvents` posterior tente de novo. |
| CFL-03 | Ganho `NotReady` | IMPLEMENTADO | `ReplayGain.kt` (`shouldPreloadNextGain`); `PlaybackQueue.kt` (`scheduleCrossfade`) | `CrossfadeSchedulingTest`; `ReplayGainReadinessTest` | Um alvo `NotReady` sem lookup em curso volta a ser pré-carregado; a regra CF-01 (nunca fazer fade sem alvo resolvido) mantém-se. |
| CFL-04 | Composto: watchdog/ticker/handoff | IMPLEMENTADO | `Crossfade.kt` (`crossfadeMachineOverdue`); `Player.kt` (`crossfadeOverdue`); `AndroidPlayer.kt` (`crossfadeOverdue`); `PlaybackQueue.kt` (`crossfadeOverdue` check in `scheduleCrossfade`); `CrossfadePlayer.kt` (`beginCrossfade`, `tick`/`tickOnce`, `finishHandoff`, `syncNormalAdvanceIndex`) | `CrossfadeSchedulingTest`; `TrueCrossfadeTest` | Recupera um fade obsoleto/atrasado, torna o ticker seguro a exceções, pré-carrega o próximo após o handoff e auto-repara um avanço normal perdido na linha lógica. |
| CFL-05 | Retry do build do serviço | IMPLEMENTADO | `PlaybackService.kt` (`buildCrossfadePlayer`/`buildCrossfadePlayerOnce`) | baseline Android | O build do composto é tentado duas vezes com log das falhas; se ambas falharem usa um motor único nessa instância de serviço (residual: só um novo serviço/processo tenta de novo). |
| CFL-06 | Validação | PENDENTE (dispositivo) | — | 52 servidor + 426 desktop; baseline Android | Falta validar em dispositivo: seek para os últimos 15 s, faixa <15 s, ganho inicialmente `NotReady`, várias transições e ausência de `schedule skip reason=gain_not_ready` preso. |

**Limites:** a correção elimina o latch lógico no código, mas a validação de áudio real,
Android Auto/DHU e a recuperação após reinício do serviço continuam pendentes. Ver
[`CROSSFADE-NORMALIZATION-AUDIT.md`](CROSSFADE-NORMALIZATION-AUDIT.md).

---

## Normalização de loudness medida (P1, track-level) — 0.1.60

**Data:** 09-12-2026.

> **Natureza:** implementa a normalização de loudness **medida** ao nível da faixa no Android,
> mantendo a leitura de tags ReplayGain como fallback. **Não** inclui ganho de álbum, limiter
> dinâmico, ganho medido no desktop, análise remota/streaming nem validação em dispositivo.
> Detalhe operacional em [`LOUDNESS-NORMALIZATION.md`](LOUDNESS-NORMALIZATION.md).

| ID | Área | Estado | Evidência (file:line) | Teste | Notas |
|---|---|---|---|---|---|
| LN-01 | Medidor BS.1770 | IMPLEMENTADO | `Loudness.kt` (`LoudnessMeter`, `TruePeakMeter`) | `LoudnessMeterTest` | LUFS integrado com gating absoluto/relativo (-70 LUFS, -10 LU) em blocos de 400 ms/100 ms; true peak a 4x (FIR sinc 129 taps). |
| LN-02 | Política de ganho | IMPLEMENTADO | `LoudnessPolicy.kt` (`measuredGainTarget`, `resolveGainTarget`) | `LoudnessPolicyTest` | `min(alvo+preamp-LUFS, teto-truePeak)`, clamp `[-30, +12] dB`; sem true peak válido não há boost. |
| LN-03 | Cache e schema 16 | IMPLEMENTADO | `Library.kt` (16, `createLoudnessStorage`); `LoudnessStore.kt` | `LoudnessStoreTest` | Tabelas `loudness_tracks`/`loudness_links`/`loudness_albums`; invalidação por tamanho/mtime e `analysis_version`. |
| LN-04 | Decoder Android | IMPLEMENTADO | `AndroidLoudness.kt` (`MediaExtractor`/`MediaCodec`) | baseline Android | MP3/FLAC/M4A/MP4/OGG Vorbis/Opus e WAV raw; 44,1/48 kHz, mono/estéreo/5.1; layout não suportado devolve `null`. |
| LN-05 | Job em segundo plano | IMPLEMENTADO | `LoudnessService.kt`; `LoudnessJob.kt` | `LoudnessJobSelectionTest` | Serviço foreground `dataSync` com progresso/cancelamento; só mede e guarda, não altera ficheiros. |
| LN-06 | Ligação à reprodução | IMPLEMENTADO | `PlaybackGainResolver.kt`; `PlaybackQueue.kt`; `AudioEffects.kt` | `PlaybackGainResolverTest`; `ReplayGainReadinessTest` | Ganho positivo `LoudnessEnhancer`, negativo pelo volume do motor; fallback ReplayGain; medido só em Android. |
| LN-07 | Definições | IMPLEMENTADO | `SettingsSheet.kt`; `strings.xml` | baseline Android | Modos Desligado/Tags ReplayGain/Loudness medida; alvo -16 LUFS (opções -14/-16/-18/-23); teto -1 dBTP (opções -1/-2/-3/-4/-6); preamp. |
| LN-08 | Ganho de álbum | PENDENTE | — | — | Tabela `loudness_albums` existe, mas não há cálculo/UI de ganho por álbum. |
| LN-09 | Limiter dinâmico | NÃO INCLUÍDO | — | — | Só existe limitação estática pelo teto de true peak; sem limiter dinâmico/true-peak. |
| LN-10 | Desktop/remoto/streaming | NÃO INCLUÍDO | — | — | Ganho medido é Android e só ficheiros locais; desktop usa ReplayGain do mpv; sem análise remota/streaming. |
| LN-11 | Validação em dispositivo | PENDENTE (dispositivo) | — | suites server/desktop; baseline Android | Falta validar LUFS/true peak medidos e ganho aplicado em dispositivo, Bluetooth e Android Auto/DHU. |

**Limites:** o medidor aceita exatamente 44,1/48 kHz e 1/2/6 canais; layouts diferentes devolvem
`null` (categoria `UNSUPPORTED`). O true peak tem transitórios nas fronteiras por zero-padding. O
ganho final depende do `LoudnessEnhancer`/volume de cada OEM e só se valida em dispositivo.

> **Nota 0.1.98 (publicada em 14-12-2026):** a tabela acima é o baseline histórico da 0.1.60. Desde a
> 0.1.98 o modo `MEASURED` é sempre por faixa (ignora tags/registos de álbum), o alvo por
> omissão é **-18 LUFS** com opções **-14/-16/-18/-20/-23** (substitui o antigo -16/-14/-16/-18/-23)
> e há lookahead de pré-carregamento de loudness/envelopes/Mix (atual+5, 2, atual+3; repetir-uma
> salta crossfade/Mix). As definições `SettingsSheet`/strings EN/PT refletem -18/-20. Ver
> [`LOUDNESS-NORMALIZATION.md`](LOUDNESS-NORMALIZATION.md) §18 e D-047.

---

## Duplicados — ciclo de vida (0.1.63)

**Data:** 10-12-2026.

> **Natureza:** Lote 1 (duplicados #5/#6 e #7/#8) implementado localmente na 0.1.63. O tratamento
> de duplicados fica coerente na aquisição, na fusão manual e na reindexação; a fusão em massa em
> “Rever duplicados” é atómica e protegida por tombstones. A validação física em
> dispositivo/Android Auto continua pendente.

| ID | Área | Estado | Evidência (file:line) | Teste | Notas |
|---|---|---|---|---|---|
| DUP-01 | Identidade fragmentada / prevenção | CORRIGIDO | `TrackDuplicates.kt` (modelo forte/possível partilhado); `AcquisitionDedup.kt`; `MusicAcquisition.kt` (destino refrescado e fontes completas com dedup cross-source); `Library.kt` (pré-indexação) | `TrackDuplicatesTest`; `AcquisitionDedupTest` | A dedup da aquisição usa o mesmo modelo forte/possível que a Biblioteca e corre contra um destino refrescado, prevenindo duplicados no primeiro job. |
| DUP-02 | Fusão manual/opaca | CORRIGIDO | `DuplicateMergeSelection.kt` (grupos fortes/possíveis, escolha do keeper, detalhes por faixa, snapshot JSON); `Library.kt` (fusão atómica) | `DuplicateMergeSelectionTest` | “Rever duplicados” oferece fusão em massa com grupos fortes selecionados por omissão, grupos possíveis advisórios, confirmação e snapshot JSON opcional. |
| DUP-03 | Ressurreição por tombstone na reindexação | CORRIGIDO | `LibrarySync.kt`; `Library.kt` (tombstones persistentes); `DuplicateMergeSelection.kt` | `TrackDuplicatesTest`; `LibrarySyncConvergenceTest` | As faixas fundidas ficam protegidas por tombstones e não ressuscitam na reindexação nem na convergência do CloudSync. |
| DUP-04 | Fusão de faixas derivadas de perfil | CORRIGIDO | `DuplicateMergeSelection.kt` (exclusão de faixas de perfil); `TrackDuplicates.kt` | `DuplicateMergeSelectionTest` | Faixas derivadas de perfil ficam fora dos grupos fundíveis; a fusão preserva ano/género/art do melhor doador, favoritos, playlists, álbuns, downloads e progresso. |

**Limites:** os tombstones são permanentes, pelo que não existe undo real/backup restaurável; não
há fingerprint de áudio para duplicados “possíveis”, que continuam advisórios; e a validação em
dispositivo/Android Auto da fusão em massa e da ausência de ressurreição continua pendente.

---

## Normalização — streams e cache (0.1.64)

**Data:** 10-12-2026.

> **Natureza:** corrige a normalização de faixas em streaming/cache e o timing de ganho do
> crossfade. O resolver passa a ser path-independent com fallback `pending`; a análise
> on-demand mede cache TDLib completa em `MEASURED`. **Não** inclui rampa de ganho, ganho de
> álbum, limiter dinâmico, alargamento do parser de tags nem validação em dispositivo/Android
> Auto. Detalhe em [`LOUDNESS-NORMALIZATION.md`](LOUDNESS-NORMALIZATION.md).

| ID | Área | Estado | Evidência (file:line) | Teste | Notas |
|---|---|---|---|---|---|
| LOUD-01 | Resolução/streams | CORRIGIDO | `PlaybackGainResolver.kt` (`load`, `resolve`, `Ready.pending`); `LoudnessPolicy.kt` (`fallbackGainTarget`, `GainSource.FALLBACK`); `Library.kt` (`loudnessForFileKey`) | `PlaybackGainResolverTest` | Resolução path-independent por link e `fk:<fileKey>`; faixa conhecida devolve `Ready(fallback, pending=true)` em vez de `NotReady`; só identidade ausente fica `NotReady`. |
| LOUD-02 | On-demand/cache | CORRIGIDO | `LoudnessSource.kt` (`loudnessSourceFile`); `SpotygramApp.kt` (`requestTrackLoudness`, `ensureTrackLoudness`, `measureLoudness`, `loudnessInFlight`, `loudnessAnalysis`); `Platform.kt` (`supportsLoudnessAnalysis`); `AndroidPlatform.kt`; `LoudnessStore.kt` (`isPayloadKeyed`); `LoudnessJob.kt` (`selectLoudnessCandidates`) | `LoudnessOnDemandTest`; `LoudnessSourceTest`; `LoudnessJobSelectionTest` | Só ficheiro local ou cache TDLib completa; keyed `fk:`/`sha256:` com reutilização de `READY`; gatilhos playback/preload/conclusão em `MEASURED`; bulk local opcional; desktop/servidor sem linhas on-demand. |
| LOUD-03 | Timing/AUTO | CORRIGIDO | `PlaybackQueue.kt` (`start` → `applyFallbackTrackGain`; `applyReplayGain`; `reapplyCurrentGain`) | `PlaybackGainResolverTest`; `LoudnessPolicyTest` | Fallback aplicado antes do primeiro play; transição `AUTO` sem alvo aplica fallback e continua lookup (deixa de travar em neutro). |
| LOUD-04 | Ganho estale/defer | CORRIGIDO | `CrossfadePlayer.kt` (`clearEngineGain` em `setMediaItems`/`setNextMediaItem`); `PlaybackQueue.kt` (`deferredGainRefresh`, `onFileReady`, `onGainDataChanged`, `cancelCrossfadeTransition`) | `PlaybackGainResolverTest` (`invalidateDropsTheMemoizedTarget`); `TrueCrossfadeTest` | Motor limpa o alvo ao receber outro item; refresh diferido durante fade é aplicado após handoff/cancelamento. |
| LOUD-05 | Residual | PARCIAL/PENDENTE | `LoudnessPolicy.kt`; `ReplayGain.kt`; `loudness_albums`; `DEVICE-VALIDATION.md` | `LoudnessPolicyTest`; `LoudnessStoreTest` | Rampa resolvida (LOUD-10); ganho de álbum medido implementado (LOUD-09); parser ReplayGain cobre ID3v2/FLAC/Ogg/Opus (R128)/MP4/M4A (LOUD-08); limiter de segurança inter-sample implementado (LOUD-11), não true-peak sample-accurate; validação Android/AA pendente. |
| LOUD-06 | Modo automático/UI | CORRIGIDO | `SpotygramApp.kt` (`storedLoudnessMode`, `changeNormalizeVolume`, `changeLoudnessMode`); `SettingsSheet.kt` (diálogo de modo, sem ação em massa); `LoudnessPolicy.kt` (`migrateLoudnessMode`, `defaultLoudnessEnabled`) | `LoudnessModeMigrationTest` | Modo legacy ReplayGain-only + UI de análise em massa significavam que streams nunca eram medidos; Android migra para `MEASURED` automático com tags de fallback e medição on-demand de ficheiros completos, sem tarefa manual. Instalações Android novas passam a ficar em Automático por omissão; `loudness_mode=OFF`/`normalize_volume=false` explícito é respeitado; `changeLoudnessMode` sincroniza o flag legacy. |
| LOUD-07 | Álbum/tags | CORRIGIDO (tags/modo) | `ReplayGain.kt` (`ReplayGainInfo.albumGainDb`/`albumPeak`, parser ID3v2/FLAC); `AlbumGain.kt` (`isAlbumPlayback`); `Models.kt` (`albumIdByTrack`); `LoudnessPolicy.kt` (`replayGainTarget`); `PlaybackQueue.kt` (reapply/defer); `MpvPlayer.kt` (`setReplayGainAlbum`); `Player.kt` | `AlbumGainTest`; `ReplayGainTest`; `LoudnessPolicyTest`; `PlaybackGainResolverTest` | Tags `REPLAYGAIN_ALBUM_GAIN`/`REPLAYGAIN_ALBUM_PEAK` (ID3v2/FLAC) e modo álbum automático por `Album.id` (sequencial, sem shuffle/reverse/repeat-one, ≥2 faixas); mpv `replaygain=album`, Android aplica o alvo resolvido. Álbum **medido** implementado em LOUD-09; Ogg/Opus/MP4/M4A, ramp/limiter implementados (LOUD-08/10/11); validação em dispositivo por fazer. |
| LOUD-08 | Tags Ogg/Opus/MP4 | CORRIGIDO (iTunNORM residual) | `ReplayGain.kt` (deteção Ogg/MP4); `ReplayGainOgg.kt` (Vorbis/Opus comments, R128 `raw/256 + 5.0`); `ReplayGainMp4.kt` (`moov/udta/meta/ilst` freeform, `com.apple.iTunes:replaygain_*`) | `ReplayGainOggTest` (8); `ReplayGainMp4Test` (9); `ReplayGainTest` (13) | Ogg/Vorbis e Opus leem tags de faixa/álbum, com ReplayGain explícito a vencer R128; MP4/M4A leem freeform ReplayGain e espelham álbum-único em faixa. Parsers limitados (Ogg 2 MB, MP4 8 MB) e malformados devolvem sem tags. `iTunNORM` intencionalmente ignorado; Android on-demand continua autoritativo; M4A desktop sem tags fica sem normalização. Residuais: iTunNORM, `moov` > 8 MiB, `meta` QuickTime legacy, álbum medido, ramp/limiter e Android 15. |
| LOUD-09 | Álbum medido | CORRIGIDO (membership estale residual) | `AlbumLoudness.kt` (`aggregateAlbumLoudness`, fingerprint SHA-256); `Library.kt` (`loudnessAlbum`/`saveLoudnessAlbum`); `SpotygramApp.kt` (`refreshAlbumLoudness`, gatilhos on-demand/bulk, `account=0`); `PlaybackGainResolver.kt` (prioridade tags→medido→faixa, memo com album id/analyzedAt/fingerprint) | `AlbumLoudnessTest` (10); `PlaybackGainResolverTest` (23) | Agregado energy-weighted `10*log10(Σ10^(lufs/10)*dur/Σdur)`, true peak máximo e fingerprint de membros; só grava com todos os membros READY/atuais/finitos; resolver usa tags de álbum → álbum medido → faixa. Residual: membership/fingerprint estale até refresh; iTunNORM, limiter/Android 15. |
| LOUD-10 | Rampa de ganho | CORRIGIDO | `GainRamp.kt` (`rampGainDb`, `dbToVolumeFactor`, `GAIN_RAMP_MS`/`GAIN_RAMP_STEP_MS`); `AudioEffects.kt` (`startGainRamp`, `applyGainValue`, `onVolumeFactorChanged`, cancelamento por geração/handler); `CrossfadePlayer.kt`/`AndroidPlayer.kt` (reaplicam volume) | `GainRampTest` (7) | Degrau eliminado: rampa linear de 250 ms em dB com passos de 20 ms; negativo por `volumeFactor`, positivo por `LoudnessEnhancer`; reattach retoma do ganho aplicado; release/disable cancelam. Residual: sem limiter; boost positivo depende do `LoudnessEnhancer` OEM; validação em dispositivo/Android 15. |
| LOUD-11 | Limiter de segurança | CORRIGIDO | `LimiterConfig.kt` (`LimiterConfig`, `limiterConfig`); `AudioEffects.kt` (`attachLimiter`/`releaseLimiter`, `DynamicsProcessing.Limiter`, `setLimiterAllChannelsTo`); `Player.kt`/`AndroidPlayer.kt`/`CrossfadePlayer.kt` (`setNormalizationLimiter`); `PlaybackQueue.kt` (aplica por modo/teto) | `LimiterConfigTest` (5) | Estágio inter-sample de segurança via `DynamicsProcessing` (API 28+), anexado por motor/sessão quando a normalização está ligada, com fallback para o teto estático se a API/sessão/o efeito falhar; config em segundos convertido para ms na API nativa. Não é um limiter true-peak sample-accurate e a ordem com `LoudnessEnhancer`/`Equalizer` é definida pelo dispositivo. Residual: true peak sample-accurate, validação do effect chain em dispositivo, Android 15. |
| LOUD-12 | Android 15 / CTA-2075 | DOCUMENTADO | Media3 **1.8.0** `MediaCodecAudioRenderer` → `androidx.media3.exoplayer.mediacodec.LoudnessCodecController` (API 35+); app usa `DefaultRenderersFactory` sem `RenderersFactory` personalizado | — (sem alteração de código) | O CTA-2075 da plataforma é automático no Android 15 por herdar o renderer padrão do Media3 1.8.0: **AAC/xHE-AAC com metadados** apenas; **AC-4 não aceite** no caminho API 35/36; MP3/FLAC/Opus/PCM recaem em tags/medido. Sem interruptor a nível da app sem renderer personalizado; possível **stacking** CTA-2075 + ganho da app. Mantêm-se tags/medido como fallback (AAC sem metadados, não-AAC, AC-4, API < 35). Validação de stacking em dispositivo e crossfade A/B pendente em [`DEVICE-VALIDATION.md`](DEVICE-VALIDATION.md). |

**Limites:** o fallback `pending` garante nível definido e crossfade; o upgrade para a medição é
suavizado pela rampa da Fase 2 (LOUD-10). A normalização v2 foi publicada na 0.1.65 (run
48776234502, 11-12-2026). A contagem global de RC não muda; este bloco é pós-0.1.63.

---

## Rádio via Radio Browser (0.1.66)

**Data:** 11-12-2026.

> **Natureza:** regista o Lote 5a (Rádio) e a retomada automática no Android Auto. O rádio é
> reproduzido pelo composite/MediaSession existente; favoritas e recentes são JSON local (não
> sincronizado). A contagem global de RC não muda; este bloco é pós-0.1.65 e foi publicado na 0.1.66 (run 48799760201, 11-12-2026).

| ID | Área | Estado | Evidência (file:line) | Teste | Notas |
|---|---|---|---|---|---|
| RAD-01 | Limite de tabs AA / reprodução externa | DOCUMENTADO | `AutoLibrary.kt` (raiz Home/Library/Radio); `RadioBrowserClient.kt`; `Changelog.kt` | `RadioBrowserClientTest`; `RadioRepositoryTest`; `RadioStoreTest` | A raiz do Android Auto tem no máximo quatro tabs (Início/Biblioteca/Rádio) para respeitar o limite de tabs do carro; a pesquisa de rádio no AA não está disponível (apenas pesquisa de faixas). O rádio toca por reprodução externa no composite/sessão existente. Residuais: sem metadados ICY now-playing nem reconexão de stream, rádio não suportada no desktop e validação em dispositivo/Android Auto/DHU pendente. |

---

## For You e fiabilidade global da rádio (0.1.67)

**Data:** 11-12-2026.

> **Natureza:** regista o redesign da rádio, o For You nativo do Android Auto e a fiabilidade global
> da rádio publicados na 0.1.67 (run 48832132666, 11-12-2026). A contagem global de RC não muda; este
> bloco é pós-0.1.66 e não altera os totais históricos.

| ID | Área | Estado | Evidência (file:line) | Teste | Notas |
|---|---|---|---|---|---|
| REC-01 | Android Auto For You (`isSuggested` + fallback) | IMPLEMENTADO / PENDENTE | `PlaybackService.kt` (`onGetLibraryRoot` com `params?.isSuggested`); `AutoLibrary` | `AutoLibraryTest`; `RecommendationEngineTest`; `RecommendationPlaybackTest`; `RecommendationSourcesTest` | Fonte nativa via `LibraryParams.isSuggested` com pasta fallback “Para si”, lista plana e apenas playlists/rádios favoritas; uma playlist recomendada começa na primeira faixa em ordem normal. Residual: o suporte/cache do `isSuggested` depende do host do AA e a validação física AA/DHU está pendente. |
| RAD-02 | Fiabilidade global da rádio | IMPLEMENTADO / PENDENTE | `RadioHealthStore`; `RadioProbe`; `RadioLocaleDefaults`; `RadioCustomStationStore`; `RadioTuneInClient`; parser M3U/PLS; `RadioNowPlaying` | `RadioHealthStoreTest`; `RadioProbeTest`; `RadioLocaleDefaultsTest`; `RadioCustomStationStoreTest`; `RadioTuneInClientTest`; `RadioPlaylistParserTest`; `RadioNowPlayingTest` | Probing de streams e caches de saúde, re-resolução, países/idiomas por omissão derivados do locale (sem países hardcoded), estações personalizadas, importação M3U/PLS e TuneIn como segunda fonte com kill switch. Residuais: API pública/ToS/limites de taxa do TuneIn, streams apenas HTTP, Icecast/comerciais adiados, metadados ICY de HLS não analisados e seletor de ficheiros personalizado ausente; validação em dispositivo/Android Auto/DHU pendente. |
