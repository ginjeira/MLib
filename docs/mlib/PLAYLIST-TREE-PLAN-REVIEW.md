# Avaliação independente — `PLAYLIST-TREE-PLAN.md`

**Data:** 07-12-2026
**Objeto:** `docs/mlib/PLAYLIST-TREE-PLAN.md` (201 linhas; link em `docs/mlib/README.md:18`)
**Tipo:** revisão do documento (não é implementação)
**Estado:** **histórico.** Mantém-se como evidência da revisão. A decisão de produto foi a **Smart Library** (Fase A+B implementada na 0.1.51), não a árvore de playlists como base; as pastas de playlists ficam como Fase E opcional para curadoria.
**Método:** leitura integral; confronto com o schema atual, `LibrarySync`, `PlaybackQueue`, `AutoLibrary`/`PlaybackService` e o estado do projeto (0.1.50).

> **Nota de estado atual (09-12-2026):** esta revisão foi escrita na 0.1.50. Mantém-se histórica; para o estado corrente e o plano de execução ver [`roadmap.md`](../../roadmap.md). O schema atual é 16.

---

## 1. Opinião global

O plano é **conceptual e arquiteturalmente bom**: distingue pasta de playlist, mantém o motor de reprodução plano, resolve a árvore para uma lista no momento de tocar, e antecipa os problemas certos do Android Auto (pastas navegáveis, não “tocáveis”; evitar prefetch recursivo). A ideia de camada de organização por cima da fila existente é a decisão correta.

Mas **não está pronto para implementação**. O documento:

- afirma que “nenhuma mudança de protocolo ou UI é implicada” (`:4`), o que é falso — propõe schema, sync, UI e Android Auto;
- propõe um schema (`playlist_nodes(id TEXT PK)`, `playlist_tracks(node_id TEXT)`) que **não encaixa** no modelo atual (`playlists.id INTEGER`, `playlist_tracks.playlist INTEGER`, `sync_id`, `account`);
- deixa o **sync** (chaves, conflitos, ciclos, promoção de filhos, tombstones, compatibilidade) ao nível de intenção, sem contrato executável;
- tem uma **contradição** sobre tocar uma playlist: “só as suas faixas” vs “continua pela subárvore”;
- não define o contrato de **Android Auto** (media IDs, `onGetChildren`/`onPlayFromMediaId`, play-all/shuffle por nível, paginação);
- não define **identidade de origem da fila** (hoje a fila não guarda origem), nem migração/versão de schema/sync, nem critérios de teste.

**Veredicto:** bom documento de descoberta; **não é um plano de execução**. Recomendo uma **Fase 0** curta (2–3 dias) para fechar schema/sync/AA/semântica, seguida de uma **Fase 1 reduzida**. A afirmação de “risco limitado” (`:198`) é otimista: o risco está exatamente no sync, migração e Android Auto, não na UI.

---

## 2. Pontos fortes

- **Modelo de dois tipos** (Folder/Playlist) evita a ambiguidade de nós que contêm faixas e filhos (`:13-16`, `:43-50`).
- **Restrições explícitas**: um pai, posição entre irmãos, sem ciclos, profundidade máxima, pasta vazia válida (`:52-59`).
- **Reprodução plana**: achatar a subárvore no momento de tocar e reutilizar a fila/retoma/histórico existentes (`:82-92`).
- **Semântica inicial** de flatten, start point, dedupe, shuffle, repeat, fim de subárvore e identidade de fila (`:65-78`).
- **Android Auto**: pastas navegáveis e não playable, referência ao retrocesso da 0.1.39, play-all/shuffle por nível, sem prefetch recursivo (`:152-160`).
- **Casos-limite** relevantes: aliases, duplicados, mover para descendente, apagar com promoção, pastas vazias, export, smart playlists (`:162-175`).
- **Faseamento** e recomendação de começar por um nível de pastas (`:177-201`).
- **Alinhamento com boas práticas já aprendidas**: metadados não podem reconstruir membership (`:128-129`), LWW por campo para nome/descrição, movimentos como registos explícitos (`:133-134`).

---

## 3. Achados

Severidade: **Bloqueador** (impede planear), **Alto** (muda arquitetura/esforço), **Médio** (precisa decisão), **Baixo/Info**.

### 3.1 Bloqueadores

#### B1 — A afirmação de âmbito é falsa e induz em erro
- **Evidência:** `:3-4` (“optional post-1.0 capability; no protocol or UI change is implied by this document”).
- **Realidade:** o documento propõe schema novo (`:98-120`), regras de sync (`:122-137`), UI (`:139-150`) e Android Auto (`:152-160`). É, por definição, mudança de protocolo, schema e UI.
- **Impacto:** quem lê o cabeçalho subestima o esforço e o risco; planeamento e priorização ficam errados.
- **Correção:** substituir por uma declaração de impacto honesta: “requer migração de schema, extensão aditiva do sync, nova UI de organização e contrato de Android Auto; não altera o motor de reprodução”.

#### B2 — O schema proposto não encaixa no modelo atual
- **Evidência no plano:** `playlist_nodes(id TEXT PRIMARY KEY, kind, parent_id, position, …)` e `playlist_tracks(node_id TEXT, …)` (`:98-118`).
- **Evidência no código:** `playlists(id INTEGER PRIMARY KEY AUTOINCREMENT, name, description, cover_url, created_at, updated_at, position)` (`Library.kt:42`), com `sync_id TEXT` e `account INTEGER` adicionados depois (`LibrarySync.kt:371-373`), e `playlist_tracks(playlist INTEGER, track TEXT, position, PK(playlist,track))` (`Library.kt:44`). O modelo de domínio usa `Playlist.id: Long` (`Models.kt:112-116`). O sync usa `playlistId(db, id: Long)` e `playlist/<uid>/…` (`LibrarySync.kt:611-627`).
- **Impacto:** `id TEXT PK` e `node_id TEXT` substituem as chaves locais inteiras e obrigam a reescrever queries, modelo, sync, AA e migração. O plano não menciona `sync_id`, `account`, IDs locais vs UUIDs de sync, nem o que acontece às playlists existentes.
- **Correção:** escolher explicitamente uma das vias e documentá-la:
  - **Opção A (menos invasiva):** manter `playlists` e `playlist_tracks`; adicionar `parent_id INTEGER` (nullable) e `position` à tabela `playlists`; criar `playlist_folders(id INTEGER PK AUTOINCREMENT, sync_id TEXT UNIQUE, account INTEGER, parent_id INTEGER, position, name, description, cover_url, created_at, updated_at)`; `playlist_tracks` fica intacta. Pastas não têm trilhas; playlists podem ter `parent_id` para pasta.
  - **Opção B (unificada):** `playlist_nodes(id INTEGER PK AUTOINCREMENT, sync_id TEXT UNIQUE, account, kind, parent_id INTEGER, position, name, …)` com migração das playlists existentes e `playlist_tracks.node_id`; mais trabalho e mais risco.
  - Separar sempre **ID local** de **UUID de sync**.

#### B3 — O sync está ao nível de intenção, sem contrato
- **Evidência no plano:** “CloudSync must treat `parent_id` and `position` as their own records” (`:126`), “moves should be explicit records and validated on apply” (`:133-134`), “prefer additive records” (`:135-137`).
- **Realidade do código:** chaves atuais `playlist/<uid>/name`, `/metadata`, `/order`, `/member/<track>`, `/deleted` (`LibrarySync.kt:288-290`, `:394-404`, `:1058-1093`); `portable()` retém descritores referidos por favoritos/membros/order (`:473-506`); `repairEmptyCollections()` reconstrói membership (`:670-768`); `materialize` cria playlists a partir de `name`/`order` (`:1042-1141`). Não há conceito de pasta, `parent`, `position` de nó, nem namespace de pasta.
- **Impacto:** sem chaves e regras exatas, o sync pode: perder pastas, criar órfãos, aceitar ciclos vindos de outro dispositivo, promover filhos de forma não atómica, ou fazer `repairEmptyCollections` tratar pastas como playlists vazias. A compatibilidade com clientes antigos é afirmada, mas não testada.
- **Correção:** acrescentar uma secção “Sync protocol” com:
  - namespace de pasta (ex.: `folder/<uid>/name|parent|position|metadata|deleted`) e de playlist (`playlist/<uid>/parent|position`), ou justificar um namespace unificado;
  - chaves e valores exatos, LWW por campo, movimentos explícitos;
  - validação no apply: ciclo → rejeitar/reparentar para raiz de forma determinística; pai apagado → promover; profundidade máxima;
  - atomicidade da promoção de filhos ao apagar uma pasta (tombstone + novos `parent` na mesma operação lógica);
  - retenção no `portable()`/snapshot (pastas referenciadas por playlists não podem ser podadas);
  - `repairEmptyCollections` e `materialize` ignoram/não confundem pastas;
  - `detach`/migração de conta para pastas;
  - testes old/new client (cliente antigo vê lista plana; novo vê árvore; ausência de `parent` = raiz).
- **Nota:** a estratégia aditiva é boa; falta o contrato que a torna segura.

### 3.2 Altos

#### A1 — Contradição na semântica de tocar uma playlist
- **Evidência:** tabela `:49` (“Playlist … Own tracks, then subtree context if nested”); regra 2 `:67-68` (“playing a playlist … continues through the flattened subtree”); regra 6 `:75-76` (“stop at the end… continuing into the next sibling is an explicit preference”).
- **Impacto:** não se sabe se tocar uma playlist dentro de uma pasta toca só a playlist ou continua para os irmãos/seguinte subárvore. É a decisão de UX mais importante do feature.
- **Correção:** definir sem ambiguidade:
  - **Tocar playlist** → só as faixas dessa playlist (origem = playlist).
  - **Tocar pasta** → achatar a subárvore depth-first (origem = pasta).
  - **“Tocar a partir daqui”** numa faixa → continuar dentro do contentor selecionado (playlist ou pasta), com opção explícita de continuar para a subárvore/irmãos.
  - Repeat/shuffle/fim aplicam-se ao contentor que gerou a fila; documentar por contentor.

#### A2 — A fila atual não guarda identidade de origem
- **Evidência no plano:** “persist the origin path… breadcrumbs and play from here” (`:77-78`, `:86`).
- **Evidência no código:** a fila persiste `ids`, `path`, `cursor`, `position`, `shuffle`, `order`, `repeat` (`PlaybackQueue.kt:165-174`); não há origem/path de coleção/breadcrumb.
- **Impacto:** sem um campo de origem estável, não há breadcrumbs, “play from here”, repeat de subárvore, nem restauro correto após mover/renomear/apagar nós. Guardar um **path textual** é frágil (muda com rename/move).
- **Correção:** guardar `originKind` + `originSyncId` (estável) + snapshot de display (`originTitle`/`originPath` para UI). Definir migração da fila existente (origem desconhecida → raiz) e comportamento quando a origem é apagada/movida. Documentar que a fila continua plana; a origem é apenas metadado.

#### A3 — Dedupe da árvore vs política global de duplicados
- **Evidência no plano:** dedupe por `track.id`, “keep duplicates” opcional (`:69-70`, `:165`).
- **Realidade:** a app já tem `TrackDuplicates`/`hide_duplicates` e `localRecordingCount` (usados na Biblioteca/Início). Uma segunda política de dedupe na árvore pode contradizer a UI e o que o utilizador vê.
- **Impacto:** a mesma faixa pode aparecer uma vez na Biblioteca e duas na pasta (ou vice-versa); “keep duplicates” por fila vs preferência global.
- **Correção:** definir a relação: a árvore usa `TrackDuplicates`/`hide_duplicates` como política base; “keep duplicates” é uma opção **daquela fila** e não altera a preferência global; documentar a ordem de dedupe (primeira ocorrência no flatten) e o efeito de aliases.

#### A4 — Contrato de Android Auto em falta
- **Evidência no plano:** pastas browsable, play-all/shuffle por nível, “Play all” pseudo-item, sem prefetch recursivo (`:152-160`).
- **Realidade do código:** `AutoNode` tem `playable`/`playableCollection` (`AutoLibrary.kt:8-17`); `folder()` é não-playable e `collection()` é browsable+playable (`:210-215`); `children()` trata `PLAYLISTS` (`:114-115`); `childrenOfFolder` trata `PLAYLIST_PREFIX`/artista/álbum (`:171-192`); `PlaybackService.collectionTracks` expande apenas `playableCollection` um nível (`:361-373`); `pageMediaItems` pagina (`:414-429`).
- **Impacto:** o plano não define como pastas entram no `MediaLibrarySession`; sem media IDs, flags e handlers, a implementação fica ambígua e o risco de “pasta playable” (regressão 0.1.39) mantém-se.
- **Correção:** acrescentar um contrato:
  - media ID de pasta (ex.: `folder:<syncId>` ou `folder:<localId>`) e resolução em `AutoLibrary.item`/`children`;
  - `isBrowsable`/`isPlayable` explícitos; pastas não playable;
  - `onGetChildren` por nível/paginado; `notifyChildrenChanged` para pastas e playlists quando a árvore muda;
  - `onPlayFromMediaId`/`onSetMediaItems` para uma pasta: achatar subárvore, dedupe, shuffle, cap, origem;
  - “Play all” pseudo-item (ID, título, artwork, não é faixa, não conta para duplicados) como fallback quando o host não expõe play/shuffle por nível;
  - pastas vazias: esconder/desativar; profundidade no carro (2–3); testes no DHU.

### 3.3 Médios

| ID | Achado | Evidência | Correção |
|---|---|---|---|
| M1 | “Phase 1 limited UI, sync and playback risk” é otimista | `:198-199` | Phase 1 continua a exigir schema, migração, sync aditivo, AA e testes. Reduzir o âmbito da UI e medir o risco no sync/AA, não na UI. |
| M2 | Limites sem valores | `:57`, `:87-88`, `:175` | Fixar: profundidade máxima (ex. 4; carro 2–3), cap de flatten (ex. 5.000 faixas), página AA, comportamento ao exceder (aviso/truncar/incremental). |
| M3 | Capa de pasta por mosaico e contagens recursivas sem performance | `:146-147` | Definir cache, limite de imagens, fallback, custo de CTE recursiva, índices e testes com 1.000 playlists/10.000 faixas. |
| M4 | Aliases e “playlist em duas pastas” adiados, mas afetam semântica | `:18-19`, `:50`, `:164`, `:191` | Fixar Phase 1 = um pai apenas; aliases só Phase 3; documentar que duplicar uma playlist cria uma cópia, não um alias. |
| M5 | Apagar pasta com promoção e tombstones não é atómico | `:130-132`, `:167` | Definir transação lógica tombstone + reparent; propagação em cadeia; comportamento se o pai também foi apagado; testes de sync. |
| M6 | Export/import JSON sem schema/versão | `:171-172`, `:193` | Definir schema versionado, validação, limites e segurança de paths; M3U8 por playlist; não importar árvore em Phase 1. |
| M7 | UI: drag-and-drop, multi-select, duplicate, mosaic, subtree search e undo no Phase 1 | `:143-150`, `:179-183` | Phase 1 mínima: criar pasta na raiz, mover playlist por menu, breadcrumbs, contagens; drag/drop/multi-select/mosaico/search/undo para Phase 2. |
| M8 | Sem critérios de teste/aceitação | todo o documento | Adicionar matriz: flatten, dedupe, ciclos, profundidade, vazias, aliases, migração, sync, AA, UI, performance, dispositivo/DHU. |

### 3.4 Baixos / informativos

- `:3` “post-1.0” — o projeto está em 0.1.50; clarificar se é “depois da estabilização” e não uma promessa de 1.0.
- `:35-36` “host supports level-wide play/shuffle” — confirmar no DHU; hosts variam; o fallback “Play all” deve ser o caminho principal, não exceção.
- `:145` “tapping a folder opens it rather than playing it” — bom; falta o gesto para tocar a pasta (botão “tocar tudo” no cabeçalho ou item “Play all”).
- `:168` “empty folders optionally hidden in the car” — decidir e testar; uma pasta vazia pode confundir no carro.
- `:173-174` smart playlists como folhas — bom; falta dizer se contam para depth/limites.

---

## 4. Contradições internas (a corrigir no documento)

1. **`:4`** “no protocol or UI change” vs todo o documento (schema/sync/UI/AA).
2. **`:49`** “Playlist: own tracks, then subtree context if nested” vs **`:67-68`** “continues through the flattened subtree” vs **`:75-76`** “stop at end, next sibling is explicit”.
3. **`:57`** “max depth 3-4; car 2-3” vs **`:175`** “configurable constants” sem valores nem comportamento.
4. **`:135-137`** “bump sync format only when older clients cannot safely ignore” vs a necessidade de novos registos de pasta/parent/position; falta a matriz de compatibilidade.
5. **`:198`** “limited risk” vs o próprio documento reconhecer sync/migração/AA complexos.

---

## 5. Correções propostas ao documento

Adicionar/reescrever estas secções:

1. **Âmbito e impacto real** (substituir `:3-5`): schema + sync + UI + AA + migração; motor de reprodução inalterado.
2. **Modelo de dados atual e migração**: tabelas existentes, escolha A/B, IDs locais vs sync, `sync_id`/`account`, schema 13→14, backfill de playlists como raiz, índices, rollback.
3. **Contrato de sync**: namespace de pasta, chaves exatas, LWW/moves, validação de ciclos/profundidade no apply, promoção atómica, retenção no snapshot, old/new client, `detach`/conta.
4. **Semântica de reprodução definitiva**: playlist tap = só playlist; folder tap = subárvore; “play from here”; repeat/shuffle/fim por contentor; dedupe vs `hide_duplicates`; queue origin estável.
5. **Contrato de Android Auto**: media IDs, flags, handlers, play-all/shuffle, paginação, notificações, vazias, profundidade, DHU.
6. **Limites/performance**: valores concretos (depth, flatten cap, page size, artwork), comportamento ao exceder, cache de contagens/capas.
7. **UI Phase 1 mínima** e o que fica para Phase 2/3 (drag/drop, multi-select, mosaic, search, undo, aliases, JSON).
8. **Matriz de testes e critérios de aceitação** (migração, sync, AA, UI, performance, dispositivo).
9. **Esforço/risco/dependências**: estimativa por fase; dependência de schema/sync/AA; não prometer “limited risk”.
10. **Decisões em aberto** (lista curta): esquema A/B, semântica playlist vs subárvore, dedupe vs hide-duplicates, promoção de filhos, aliases, play-all no Auto, cap/depth, export/import.

---

## 6. Plano revisto sugerido

### Fase 0 — Decisão e desenho (2–3 dias)
- Escolher schema A ou B; escrever migração 13→14.
- Escrever contrato de sync (chaves, conflitos, ciclos, promoção, retenção, compatibilidade).
- Escrever contrato de Android Auto (IDs/handlers/play-all/paginação).
- Fechar semântica playlist vs pasta vs “play from here”; origem da fila.
- Definir limites e matriz de testes.
- **Saída:** documento atualizado + migração/contrato revistos; nenhum código de feature.

### Fase 1 — Um nível de pastas (5–10 dias)
- Schema/migração; criar/mover/apagar pasta de um nível; playlists na raiz/pasta.
- UI mínima: lista de pastas + lista de playlists, criar pasta, mover por menu, breadcrumbs, contagens.
- Sync aditivo (`folder/...`, `parent`/`position`) com validação de ciclos/promoção.
- AA: pastas browsable; “Play all” por nível; paginação; sem playable container.
- Testes: migração, flatten/dedupe, sync, AA, performance básica.

### Fase 2 — Edição profunda (5–8 dias)
- Profundidade, drag-and-drop, multi-select, mover/duplicar, breadcrumbs completos, subtree search, undo, mosaico, capas.

### Fase 3 — Composição avançada (5–8 dias)
- Aliases/references, políticas configuráveis, JSON import/export, smart leaves.

**Total indicativo:** 17–29 dias + validação em dispositivo/DHU; o risco concentra-se na Fase 1 (migração/sync/AA), não na UI.

---

## 7. Matriz de testes mínima

| Área | Testes |
|---|---|
| Flatten | depth-first, ordem de irmãos, playlists vazias, pastas vazias, cap, profundidade |
| Dedupe | primeira ocorrência, keep duplicates, interação com `hide_duplicates`/`TrackDuplicates`, aliases |
| Semântica | playlist tap = só playlist; folder tap = subárvore; play from here; repeat/shuffle/fim; repeat-one |
| Schema/migração | 13→14, playlists existentes como raiz, tracks preservadas, sync_id/account, rollback |
| Sync | mover/renomear/apagar, promoção atómica, ciclo concorrente, pai apagado, snapshot retém pastas, cliente antigo |
| Android Auto | pasta browsable/não playable, play-all/shuffle, paginação, notificações, vazias, profundidade, DHU |
| UI | criar/mover/apagar, breadcrumbs, contagens, undo, acessibilidade, empty states |
| Performance | 1.000 playlists/10.000 faixas, CTE recursiva, mosaico, subtree search |
| Dispositivo | áudio/fila, rotação, background, AA head-unit |

---

## 8. Recomendação final

**Não implementar já o documento como está.** O conceito é bom e deve avançar, mas primeiro:

1. **Fase 0** para fechar schema/sync/AA/semântica/origem da fila.
2. **Fase 1 reduzida** (um nível de pastas; UI mínima; sync aditivo; AA browsable + play-all).
3. Só depois drag-and-drop, aliases, JSON e smart playlists.

A frase “limited risk” deve ser removida: o risco está no sync/migração/AA. Com a Fase 0 e a matriz de testes acima, o plano passa de “boa ideia” a “executável”.
