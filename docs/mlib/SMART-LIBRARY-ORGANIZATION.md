# MLib — Organização musical: “Smart Library”

**Data:** 07-12-2026
**Tipo:** proposta de produto/arquitetura. **Fase A+B IMPLEMENTADO na 0.1.51**; a 0.1.52 acrescenta o Metadata Center M1 (schema 15), a 0.1.53 o M2 de pesquisa online, a 0.1.55 consolida M1+M2 num único fluxo com edição em lote da lista filtrada e a 0.1.56 corre esse fluxo em segundo plano; a 0.1.57 move o Centro de Metadados da Biblioteca para as Definições (linha **Metadados**), sem alterar o motor. Fases C/D/E pendentes; o M3 fingerprint/AcoustID não está incluído.
**Pergunta:** organizar por Anos 80 → Rock → AC/DC, tocando em qualquer nível.

---

## 0. Estado de implementação (0.1.51; schema 15 na 0.1.52; M2 online na 0.1.53; fluxo consolidado na 0.1.55; segundo plano na 0.1.56; entrada nas Definições na 0.1.57)

> **Estado do schema (09-12-2026):** o schema **15** foi o estado do M1/metadados descrito abaixo; o schema atual da aplicação é **16** (0.1.60 acrescenta a cache de loudness medida). As referências a schema 14/15 nesta secção são históricas dessa fase.

As secções 1–12 abaixo mantêm-se como o documento de proposta original. O que já existe no
código e o que falta:

**Fase A — Metadados (IMPLEMENTADO)**
- Schema **14**: `tracks.year INTEGER NOT NULL DEFAULT 0` e `tracks.genre TEXT NOT NULL DEFAULT ''`,
  com índices `tracks_year` e `tracks_genre`. A migração `13→14` adiciona as colunas e faz backfill
  a partir de `album_tracks`/`albums` (`Library.kt`). Ano `0` e genre vazio são os valores
  “desconhecido”, não erros. A 0.1.52 acrescenta o schema **15** com `year_source`/`year_locked`
  e `genre_source`/`genre_locked`, backfill `LEGACY`, `metadata_jobs`/`metadata_changes` e sync
  aditivo dos locks.
- Fallback de álbum no cálculo de facetas (`TrackFacets.kt`: `LibraryState.facets`,
  `albumYearByTrack`/`albumGenreByTrack`); `decadeStart` e `genreTokens` tratam ano/género.
- Edição por faixa (`Library.updateTrackMetadata(id, year, genre)`) e por álbum (metadados do
  álbum existentes).
- Sync: `year`/`genre` passam no descritor de faixa (`LibrarySync.kt`) com LWW por campo; o
  wire format mantém-se **6** (`mlib-sync/6`).
- A 0.1.53 acrescenta a pesquisa online (M2) sobre a mesma base de proveniência/locks, com
  iTunes/Deezer/MusicBrainz, confiança, cache e limites por fornecedor; não altera o schema 15
  nem o wire format 6 e continua a preencher apenas campos vazios e desbloqueados.
- A 0.1.54 acelera o M2 (resolução local-first, agrupamento por álbum e concorrência limitada) e a
  0.1.55 consolida M1+M2 num só botão **Preencher metadados em falta** (local primeiro, online só
  para o que falta, apenas local sem fornecedores, preview/apply/undo único) e acrescenta a
  edição em lote da lista filtrada para ano/género e proteção/desbloqueio. A 0.1.56 corre esse
  fluxo em segundo plano (serviço Android `dataSync` e in-process no desktop) e a 0.1.57 move o
  ponto de entrada do Centro de Metadados para as Definições (linha **Metadados**), removendo o
  chip da Biblioteca, sem alterar o motor. O M3 fingerprint/AcoustID não está incluído: exige
  Chromaprint nativo e uma chave AcoustID.

**Fase B — Árvore de facetas (IMPLEMENTADO)**
- `SmartLibrary.kt`: `FacetFilter`/`FacetPath`/`FacetOption`, `browseTracks`, `tracksFor`,
  `needsMetadata`, `decades`, `genres`, `artists`, `albums`; filtros acumulados, dedupe e
  `hide_duplicates`.
- `BrowseScreen.kt` + entrada **Explorar** na Biblioteca: raízes Décadas/Géneros/Artistas/Álbuns/
  Sem metadados, drill-down Década→Género→Artista→Álbum→Faixas, **Tocar tudo**/**Aleatório** em
  cada nível, breadcrumbs, grupos “Sem ano/género/artista” e edição de ano/género.
- Testes: `SmartLibraryTest` (desktop) + atualizações de UI/strings EN/PT; 342 testes desktop e
  52 de servidor verdes na validação da 0.1.55 (328 desktop na 0.1.53, 300 na 0.1.52, 281 na 0.1.51).

**Pendente**
- **Fase C — Coleções inteligentes:** builder de regras, fixar/editar no menu, “Guardar como
  coleção”, sync de regras e tabela `smart_collections`. **Não implementado.**
- **Fase D — Android Auto:** expor coleções/facetas, play-all/shuffle por nível, paginação e
  validação em DHU/head-unit. **Não implementado.**
- **Fase E — Pastas de playlists (opcional):** curadoria sobre playlists manuais. **Não
  implementado**; ver `PLAYLIST-TREE-PLAN.md` e a revisão histórica `PLAYLIST-TREE-PLAN-REVIEW.md`.

---

## 1. Opinião de utilizador

Se o objetivo é ter a música **totalmente organizada**, uma árvore de playlists manual é tentadora, mas é a ferramenta errada como base. O caso “Anos 80 → Rock → AC/DC” não é uma coleção que o utilizador quer construir à mão; é uma **consulta sobre metadados** que o MLib já devia saber responder. Uma árvore manual:

- obriga a criar e manter “Anos 80”, “Anos 80 Rock”, “Anos 80 Rock AC/DC”, etc.;
- duplica faixas ou exige aliases quando a mesma faixa pertence a mais do que um sítio (80s, Rock, Favoritos, Ao Vivo…);
- fica desatualizada quando entra música nova;
- acrescenta schema, sync, ciclos, promoção de filhos e complexidade de Android Auto.

Para o exemplo dado, a melhor experiência é: **abrir “Anos 80”, ver “Rock”, abrir “Rock”, ver “AC/DC”, abrir “AC/DC” e tocar tudo — sem criar playlists nenhumas.** Se quiser fixar “Anos 80 Rock” no menu, guarda essa vista como **coleção inteligente**; se quiser uma seleção pessoal (“Viagem”, “Festa”), usa uma **playlist manual** normal.

**Recomendação:** uma **Smart Library** (árvore de facetas calculada a partir de metadados + coleções inteligentes guardadas), mantendo as playlists manuais e, mais tarde, pastas de playlists só para curadoria.

---

## 2. Porque a árvore de playlists não deve ser a base

| Critério | Árvore de playlists manual | Smart Library (facetas) |
|---|---|---|
| “80s / Rock / AC/DC” | Criar e manter playlists por combinação | Automático a partir de ano/género/artista |
| Nova música | Não aparece até ser adicionada | Aparece automaticamente no sítio certo |
| Mesma faixa em vários sítios | Duplicar ou alias | A mesma faixa aparece em várias vistas, sem duplicar |
| Ordem pessoal | Excelente | Não é o objetivo (para isso há playlists) |
| Sync | parent/posição/ciclos/promoção/tombstones | Regras pequenas + metadados |
| Android Auto | Árvore manual profunda | Coleções/facetas com “Play all” |
| Manutenção | Alta | Baixa (exceto metadados em falta) |

A árvore de playlists continua a fazer sentido para **curadoria** (ordem pessoal, mixes, “Viagem”, “Festa”), não para **taxonomia**.

---

## 3. Solução proposta: Smart Library

Três camadas, todas sobre a biblioteca plana atual:

### 3.1 Árvore de facetas (calculada, não persistida)
Uma vista hierárquica gerada a partir de metadados:

- **Décadas** → 2020s, 2010s, …, 1980s, 1970s, “Sem ano”
- **Géneros** → Rock, Pop, Jazz, …, “Sem género”
- **Artistas** → A–Z, “Sem artista”
- **Álbuns** → por artista/ano
- **Faixas** → resultado final

Em cada nó: **Tocar tudo** e **Aleatório**, contagem e duração. O nó é um filtro, não uma pasta. A mesma faixa pode aparecer em “80s”, “Rock” e “AC/DC” sem duplicação.

### 3.2 Coleções inteligentes (guardadas)
Vistas com regras declarativas, fixadas no menu:

- “Anos 80” = ano 1980–1989
- “Anos 80 Rock” = década 80 + género Rock
- “Anos 80 Rock AC/DC” = década 80 + género Rock + artista AC/DC
- “Favoritos 80s”, “Offline Rock”, “Recentes 90s”, etc.

As regras são pequenas e sincronizáveis; **não** guardam listas de faixas. Atualizam-se sozinhas. O utilizador pode criar/editar uma coleção com um construtor de filtros, ou “Guardar como coleção” a partir de qualquer nó.

### 3.3 Playlists manuais (curadoria)
As playlists atuais mantêm-se para ordem pessoal e mixes. Pastas de playlists (o plano anterior) podem ser adicionadas **depois**, só para organizar essas playlists curadas — não para a taxonomia.

---

## 4. O exemplo “Anos 80 → Rock → AC/DC”

1. **Biblioteca → Décadas → Anos 80** → lista de faixas e géneros presentes.
2. **Rock** → “Anos 80 Rock” (filtro acumulado).
3. **AC/DC** → “Anos 80 Rock AC/DC”.
4. Em qualquer nível: **Tocar tudo** ou **Aleatório**; breadcrumb “Biblioteca > Anos 80 > Rock > AC/DC”.
5. “Guardar como coleção” cria “Anos 80 Rock AC/DC” no menu, atualizada automaticamente.
6. Para ouvir só AC/DC dos 80s, o mesmo caminho; para ouvir todo o rock dos 80s, sobe um nível; para todos os 80s, sobe outro.

Uma faixa 80s/Rock/AC/DC aparece nos três sítios sem ser duplicada na biblioteca; o que muda é a **vista**, não os dados.

---

## 5. Metadados: o que existe e o que falta

**Existe hoje:**
- `Track`: título, artista, duração, fonte, data, artwork, path (`Models.kt:5-28`). **Não tem ano/género/álbum por faixa.**
- `Album`: título, artista, ano, género, capa, faixas (`Models.kt:133-144`); tabela `albums` com `year`, `genre`, `cover_url` (`Library.kt:130`).
- `AlbumEnrichment` e criação/edição de álbuns com ano/género (`Library.kt:839-886`).
- `ArtistCatalog` agrupa por artista normalizado (`ArtistCatalog.kt:26-78`).

**Falta para a Smart Library:**
1. **Ano e género por faixa** (ou derivados do álbum) — sem isto, muitas faixas caem em “Sem ano/género”.
2. **Edição manual** de ano/género/artista/álbum (individual e em lote) e um bucket **“Precisa de metadados”**.
3. **Normalização de género** (Rock vs Classic Rock vs Hard Rock), aliases e multi-género.
4. **Normalização de artista** (AC/DC vs ACDC) — o `ArtistCatalog` mantém variantes de propósito; precisa de merge/alias explícito.
5. **Ano de release vs data adicionada** — usar tag/álbum; fallback claro.

**Estratégia de metadados:**
- Começar pelo **álbum** (já tem ano/género) para faixas ligadas a álbuns.
- Ler tags no import/scan (ID3/Vorbis: ano, género, álbum, artista) para faixas soltas.
- Permitir **override manual**; o override ganha ao tag.
- “Sem ano/género/artista” são nós válidos, não erros.
- Opcional: sugestão via MusicBrainz/Wikipédia (já existe `Knowledge`) **com confirmação**, nunca automática.

---

## 6. Modelo de dados e sync (mínimo e aditivo)

Sem árvore persistida; sem parent/posição/ciclos.

- `tracks`: adicionar `year INTEGER NULL`, `genre TEXT NOT NULL DEFAULT ''` (ou `track_genres(track, genre)` para multi-género); `album` pode ser derivado de `album_tracks`.
- `albums`: já tem `year`/`genre`; usar como fallback.
- `smart_collections(id INTEGER PK AUTOINCREMENT, sync_id TEXT UNIQUE, account INTEGER, name TEXT, rules TEXT NOT NULL, position INTEGER, created_at, updated_at)`.
- `rules` JSON versionado, ex.:
  `{"v":1,"decades":[1980],"genres":["Rock"],"artists":["AC/DC"],"favorites":false,"offline":false}`.
- Índices: `tracks(year)`, `tracks(genre)`/`track_genres(genre)`, `albums(year)`, `albums(genre)`, `smart_collections(account, position)`.
- Sync:
  - metadados de faixa/álbum (`track/<uid>/year|genre`, `album/<uid>/year|genre`) com LWW por campo;
  - `collection/<uid>/name|rules|position` com LWW; regras pequenas;
  - sem listas de faixas duplicadas, sem parent/posição de árvore, sem ciclos;
  - `portable()`/snapshot têm de reter faixas/álbuns referenciados por regras? As regras não referenciam faixas, por isso não há retenção especial; apenas metadados.
- Migração: schema 13→14 (colunas/tabela), backfill a partir de álbuns, “Sem ano/género” para o resto; sem migração de playlists.

Isto evita exatamente os bloqueadores do plano de árvore (schema incompatível, sync de parent/posição, ciclos, promoção de filhos, AA de containers).

---

## 7. Reprodução e fila

- Qualquer nó/coleção resolve para uma **lista plana** de faixas no momento de tocar.
- **Tocar** um nó: todas as faixas que correspondem aos filtros acumulados; **Aleatório** embaralha essa lista.
- **Origem da fila:** guardar `originKind` + `originId` estável (ex.: `collection:<sync_id>` ou `facet:decade=1980/genre=Rock`) + snapshot de display para breadcrumbs. A fila continua plana.
- **Dedupe:** respeitar `hide_duplicates`/`TrackDuplicates`; opção “manter duplicados” por fila, sem alterar a preferência global.
- **Repeat:** repeat-one/repeat-all aplicam-se à lista gerada pelo nó; “repeat subárvore” deixa de ser um problema de árvore — é só a lista.
- **Playlist manual:** tocar uma playlist toca só as suas faixas; não continua para facetas vizinhas.
- **Cap:** materializar até um limite configurável (ex. 5.000 faixas) com aviso; ou expansão incremental.

---

## 8. UI/UX

**Desktop/tablet:** sidebar com `Guardadas`, `Décadas`, `Géneros`, `Artistas`, `Álbuns`, `Playlists`.
**Telemóvel:** separador **Explorar** com drill-down (lista, não sidebar), breadcrumbs e chips de filtro ativos.

Elementos:
- Cabeçalho do nó: título, contagem/duração, **Tocar tudo**, **Aleatório**, **Guardar como coleção**.
- Breadcrumb: `Biblioteca > Anos 80 > Rock > AC/DC`.
- Pesquisa limitada ao nó atual.
- Edição de metadados (long-press/seleção múltipla): ano, género, artista, álbum; “Precisa de metadados”.
- “Sem ano/género/artista” no fim de cada faceta, para o utilizador limpar a biblioteca.
- Acessibilidade: texto, não só cor; alvos grandes; empty states claros.

---

## 9. Android Auto

- Expor **Coleções guardadas** (as que o utilizador fixou) e, no máximo, `Décadas`, `Géneros`, `Artistas` como pastas navegáveis.
- Cada nó tem **Play all**/**Shuffle** por nível; se o host não expuser a ação, um pseudo-item “Tocar tudo” como primeira linha.
- Evitar árvores profundas no carro: priorizar coleções guardadas; profundidade 2–3.
- Sem canvas/animação; usar o `MediaLibraryService`/`AutoLibrary` atual, com media IDs estáveis para facetas/coleções.
- Paginação por nível; `notifyChildrenChanged` quando os metadados/coleções mudam.
- Validar no DHU/head-unit.

---

## 10. Fases e esforço

| Fase | Entrega | Esforço |
|---|---|---|
| **A. Metadados** | ano/género por faixa, fallback de álbum, overrides, “sem metadados”, índices, normalização/aliases | 3–5 dias |
| **B. Árvore de facetas (read-only)** | Décadas/Géneros/Artistas/Álbuns, tocar/aleatório por nó, breadcrumbs, contagens | 5–7 dias |
| **C. Coleções inteligentes** | builder de regras, fixar/editar, sync de regras, “guardar como coleção” | 3–5 dias |
| **D. Android Auto** | coleções + facetas, play-all, paginação, DHU | 2–4 dias |
| **E. Pastas de playlists (opcional)** | curadoria; reutiliza o plano anterior revisto | 5–10 dias |

**Total Smart Library:** 13–21 dias + validação em dispositivo/DHU; menos risco do que a árvore de playlists completa e sem os bloqueadores de schema/sync.

---

## 11. Riscos

- **Qualidade de metadados:** é o maior risco. Sem ano/género, a árvore fica incompleta; overrides e “sem metadados” são obrigatórios.
- **Taxonomia de género:** livre vs canónica; multi-género; normalização; não bloquear o utilizador.
- **Artista:** variantes AC/DC vs ACDC; merge/alias explícito.
- **Performance:** contagens/duração por nó, agrupamentos em bibliotecas grandes; cache e índices.
- **Android Auto:** profundidade e paginação; hosts variam; testar cedo.
- **Sync:** regras de coleção e overrides de metadados; LWW; sem listas de faixas.
- **Expectativa:** uma árvore de facetas não substitui ordem manual; para isso há playlists.

---

## 12. Recomendação

**Avançar com a Smart Library, não com a árvore de playlists como base.**

1. **Fase A** (metadados) e **Fase B** (árvore de facetas read-only) entregam o exemplo “Anos 80 → Rock → AC/DC” com tocar em qualquer nível.
2. **Fase C** (coleções inteligentes) dá o “guardar no menu” sem manutenção.
3. **Fase D** leva as coleções ao Android Auto.
4. **Fase E** (pastas de playlists) fica para curadoria, se e quando for necessária.

Isto respeita o MLib atual: biblioteca plana, fila plana, sync aditivo e sem árvore persistida. É a solução mais interessante, automática e viável para quem quer a música totalmente organizada.
