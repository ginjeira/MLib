# Avaliação do Relatório `MLib_Avaliacao_Independente_2026-12-05.md`

**Data:** 05-12-2026
**Objeto avaliado:** `MLib_Avaliacao_Independente_2026-12-05.md` (revisão 2, 371 linhas, ~40 achados)
**Tipo:** meta-avaliação do documento (não é nova auditoria ao código)
**Método:** leitura integral do relatório; verificação por amostragem de ~12 afirmações no código; análise de estrutura, consistência, rastreabilidade e priorização. Não alterei o relatório avaliado.

> Nota: este documento avalia **o relatório**, não o MLib. A avaliação ao código está no próprio relatório avaliado.

---

## 1. Opinião global sobre o relatório

É um **bom relatório técnico**: rico em evidência `ficheiro:linha`, com impacto e correção por achado, separação por severidade, pontos fortes, limitações e um plano P0–P3 acionável. A segunda revisão melhora a primeira ao corrigir erros próprios (`detach`, `UpdateDownloadReceiver`, versão do Media3) e ao acrescentar achados materiais bem isolados (SYNC-04, SYNC-05, SV-01, SV-02, BUILD-01, REL-02).

As afirmações factuais que verifiquei por amostragem **resistem**:

- `detach` migra álbuns para conta 0 e não playlists (`LibrarySync.kt:618`).
- `portable()` retém descritores por `favorite`/`member`, **não** por `order` (`LibrarySync.kt:348-367`).
- `isTrusted` contorna a allowlist (`PlaybackService.kt:83-86`).
- App-lock sem `else` quando o dispositivo não tem PIN (`MainActivity.kt:110-123`).
- APK exclui `META-INF/{AL2.0,LGPL2.1}` (`app/build.gradle.kts:105`).
- Knowledge usa `limit=1`/`srlimit=1` e TTL de 30 dias (`Knowledge.kt:245,261,278`).
- Capa de playlist gravada crua (`Library.kt:1429-1432`).

Os problemas do documento **não são de substância dos achados**, mas de **forma e garantia**: IDs indefinidos, lista de bloqueadores inconsistente, convenção de estado não aplicada, números precisos sem método, ausência de rubrica de severidade e de mapa de cobertura, e alguma confusão entre "defeito" e "decisão de design". Para publicação como "avaliação independente", precisaria de uma revisão 3.

**Nota qualitativa:** 7,5/10 como relatório técnico interno; 5,5/10 como documento publicável "independente".

---

## 2. Pontos fortes do documento

- **Evidência específica e verificável.** A maioria dos achados tem `ficheiro:linha` e trecho curto, o que permite auditoria.
- **Estrutura por severidade com impacto e correção.** Bom para decisão técnica.
- **Plano P0–P3.** Traduz os achados em ordem de execução.
- **Honestidade sobre limites.** Declara o que não foi executado e inclui Anexo de verificação.
- **Delta e autocorreção.** A secção 3 corrige explicitamente erros da rev. 1, o que aumenta a credibilidade.
- **Equilíbrio.** Reconhece pontos fortes reais (cripto, updater, supply chain) sem desculpar os críticos.
- **Cobertura ampla.** Android, shared, servidor, desktop, CI, dependências, licenças e documentação.

---

## 3. Problemas encontrados

### 3.1 Rigor factual e evidência

| # | Problema | Onde | Correção |
|---|---|---|---|
| A1 | Números precisos sem método reproduzível: “712 `<string>`”, “20 `uses`” | §4, linhas 100 e 102 | Citar o comando/script que os produz ou substituir por “paridade confirmada” / “todas as Actions fixadas por SHA” |
| A2 | “O código-fonte nos pontos críticos está inalterado” e “Não há correções aplicadas desde a rev. 1” são afirmações globais baseadas em spot checks | §1 linha 17; §3.1 linha 69 | Reescrever como “não detetei alterações nos pontos verificados (Anexo A)”; sem `git diff` não se pode afirmar globalmente |
| A3 | “Os achados de severidade alta foram reconfirmados diretamente” é forte para itens comportamentais (DoS, `isTrusted`, retry indefinido) | §2 linha 57 | Qualificar: “reconfirmados no código; impacto comportamental marcado como RISCO” |
| A4 | Algumas referências de linha estão imprecisas (ex.: `Library.kt:823-824` cobre na realidade 823-825) | §5.2 SYNC-05, linha 129 | Reauditar as linhas na publicação; usar uma referência primária por achado |
| A5 | `SV-12` agrega três problemas não relacionados (Content-Length, executor, cursor JDBC) | §5.4, linha 261 | Dividir em três achados ou escolher um e mover os outros para “observações” |
| A6 | `SV-10` (colisão de índice) é inferência de baixo impacto sobre nomes de índice, sem teste | §5.4, linha 259 | Marcar como RISCO e confirmar com `PRAGMA index_list` ou teste de esquema |

### 3.2 Consistência interna e rastreabilidade de IDs

| # | Problema | Onde | Correção |
|---|---|---|---|
| B1 | **`CI-07` é citado mas não existe** no documento (foi fundido em REL-02) | §7 P0 item 7, linha 319; §8 item 3, linha 352 | Definir `CI-07` como achado próprio ou substituir as referências por `REL-02` |
| B2 | **`REL-02` é usado no veredicto/P0**, mas só existe a secção conjunta “REL-01 / REL-02”; `REL-02` nunca é definido isoladamente | §1 linha 47; §3.3 linha 85; §5.2 linha 163; §7 linha 319 | Separar `REL-01` (gate contornável) e `REL-02` (duplicação/`--clobber`) com evidência e correção próprias |
| B3 | **Lista de bloqueadores do veredicto omite High findings** (`SYNC-02`, `SEC-02`, `ACQ-02`, `REL-01`), enquanto §8 cita `SEC-01/02` e `REL-01/02` | §1 linha 47 vs §8 linhas 350-352 | Uma única lista canónica de bloqueadores, usada em todo o documento |
| B4 | P0 inclui `SV-04`, que é **Médio** em §5.3 | §7 item 1, linha 313 | Mover para P1 ou justificar explicitamente por que é pré-release |
| B5 | Convenção “CONFIRMADO/RISCO” é definida mas **nunca aplicada** nos achados | §2 linha 61 | Adicionar coluna “Estado” às tabelas e etiquetas inline; marcar `AND-02`, `SV-01`, `SYNC-01` como RISCO no impacto |
| B6 | `SYNC-06` (tombstones permanentes) é apresentado como defeito, mas há teste que codifica o comportamento | §5.3 linha 200 | Reclassificar como “decisão de design/limitação”; só é defeito se houver dano demonstrado |

### 3.3 Severidade e priorização

| # | Problema | Onde | Correção |
|---|---|---|---|
| C1 | **Não há rubrica de severidade.** “Crítico/Alto/Médio” é subjetivo e não reproduzível | Título §5 | Definir regra curta: Crítico = exposição remota não autenticada ou perda irreversível; Alto = quebra de função central/integridade de release; Médio = impacto limitado/condicional; Baixo = qualidade/robustez |
| C2 | Possível inflação: `SYNC-02` (fuga de caminhos via sync entre dispositivos do mesmo dono) e `ACQ-02` (dedup) são Alto sem modelo de ameaça | §5.2 linhas 158-171 | Adicionar modelo de ameaça de uma linha e justificar cada Alto; considerar Médio se o canal de sync for privado |
| C3 | `SV-02` (corrida) é Alto apoiado em inspeção; a exploração depende de concorrência real | §5.2 linha 138 | Marcar como “Alto se reproduzível; RISCO até teste de stress” |
| C4 | `AND-04` (versionCode) é Médio mas o impacto é limitado pela verificação de assinante | §5.3 linha 221 | Baixar para Baixo ou explicar o vetor |
| C5 | Cobertura de testes classificada “Média-baixa”, mas não há métrica (linhas/%, módulos cobertos) | §1 linha 39 | Trocar por “lacunas críticas não cobertas” com lista, em vez de rótulo quantitativo |

### 3.4 Metodologia e transparência

| # | Problema | Onde | Correção |
|---|---|---|---|
| D1 | Título “Avaliação Independente” é **overclaim** para uma autoavaliação estática | Título, linha 1; Autor, linha 6 | Usar “Revisão técnica estática” e declarar autoria/método; reservar “independente” para terceira parte |
| D2 | Não há **mapa de cobertura** (quantos ficheiros revistos, o que ficou de fora) | §2 | Tabela módulo → ficheiros revistos → excluídos |
| D3 | Não há lista explícita de **exclusões de âmbito** (bot MCat de terceiros, licenciamento de artwork, internals do TDLib, Waves futuras) | §2/Anexo B | Acrescentar “fora de âmbito” |
| D4 | “Não foi executado” está bem, mas falta dizer que **não houve diff completo nem histórico Git** | §2 linha 59 | Acrescentar essa limitação (liga-se a A2) |
| D5 | Impactos como “sync entra em retry indefinido” e “8 pedidos = DoS” são inferências plausíveis, não observações | §5.1/§5.2 | Etiquetar como “inferência de código; confirmar com teste/repro” |

### 3.5 Estrutura e legibilidade

| # | Problema | Onde | Correção |
|---|---|---|---|
| E1 | 371 linhas e ~40 achados sem **tabela executiva** única (ID/severidade/área/estado) | Documento inteiro | Adicionar “Sumário de achados” no início; mover Baixos/Info para apêndice |
| E2 | **Duplicação** entre §1, §3.3, §7, §8 e Anexo A | Várias | Manter §3 como changelog curto; remover repetições do veredicto/plano |
| E3 | Células “Evidência” com múltiplos intervalos dificultam auditoria | §5.3 tabelas | Uma referência primária por achado + “ver também” |
| E4 | Falta um **change log** explícito da rev. 2 (o que mudou vs rev. 1) | Cabeçalho | Secção “Mudanças nesta revisão” com lista curta |
| E5 | O nome do ficheiro não indica a revisão; o cabeçalho diz “rev. 2” | Cabeçalho/§1 | Incluir `rev2` no nome ou no subtítulo e data/hora |
| E6 | “Enquadramento” fala de `AvaliaMLib_...` mas o ficheiro é `MLib_...`; pode confundir o leitor sobre o que é avaliado | Linha 9 | Dizer explicitamente: “este relatório avalia o código; não avalia um documento pré-existente” |

---

## 4. Correções concretas prioritárias (para uma rev. 3)

1. **Resolver IDs órfãos:** definir `CI-07` ou substituí-lo por `REL-02`; separar `REL-01`/`REL-02`.
2. **Unificar a lista de bloqueadores** do veredicto com o plano P0/P1 e o §8.
3. **Adicionar rubrica de severidade** e a coluna “Estado” (`CONFIRMADO`/`RISCO`) em todas as tabelas.
4. **Mover `SV-04` para P1** ou justificar a sua presença em P0.
5. **Reclassificar `SYNC-06`/`SYNC-07`** como design/limitação quando não houver dano demonstrado.
6. **Qualificar números e afirmações globais** (“712”, “20”, “código inalterado”).
7. **Adicionar mapa de cobertura e exclusões de âmbito**, e declarar a ausência de diff Git.
8. **Adicionar sumário executivo tabular** e reduzir duplicação.
9. **Trocar “Independente” por “Revisão técnica estática”** no título, salvo revisão externa.
10. **Reauditar as referências de linha** e dividir achados agregados (`SV-12`).

---

## 5. Revisão sugerida da estrutura (rev. 3)

1. Cabeçalho com versão, data/hora, autor, método e âmbito.
2. **Sumário executivo** (1 página): veredicto, tabela de achados (ID/severidade/área/estado), 5 bloqueadores.
3. Método, cobertura e exclusões (com limitações e ausência de diff Git).
4. Pontos fortes (curto).
5. Achados por severidade, cada um com: evidência primária, estado, impacto, correção, teste que faltaria.
6. Documentação vs código.
7. Lacunas de teste e validação.
8. Plano P0–P3 com critérios de aceitação por item.
9. Change log da revisão.
10. Anexos: verificação por amostragem, exclusões, limitações.

---

## 6. Veredicto sobre o documento

**Recomendação:** usar internamente **sim**, publicar como “avaliação independente” **não** sem uma rev. 3 e, idealmente, sem uma revisão por alguém que não tenha participado da avaliação.

O relatório é tecnicamente útil e, no essencial, correto. O que impede a publicação é a **forma**: IDs indefinidos, lista de bloqueadores inconsistente, severidade sem rubrica, afirmações globais sem diff e números não rastreáveis. Nenhum desses problemas exige refazer a auditoria — exigem uma edição de consistência e transparência.

**Resumo em uma frase:** a substância é boa; a garantia documental ainda não está ao nível da substância.
