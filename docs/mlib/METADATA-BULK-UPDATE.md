# MLib — Atualização de metadados em lote

**Data:** 07-12-2026
**Contexto:** 1434 de 1618 faixas com “Ano desconhecido”; não existe edição individual em Música; a atualização global foi evitada para não reescrever edições manuais.
**Tipo:** proposta de produto/arquitetura. **M1 implementado na 0.1.52**; **M2 (motor + UI) implementado na 0.1.53, otimizado na 0.1.54 e consolidado com o M1 num único fluxo na 0.1.55**; **tarefa em segundo plano implementada na 0.1.56**; **Centro de Metadados movido para as Definições na 0.1.57**; M3 pendente.

---

## 0. Estado de implementação (0.1.57)

> **Nota (09-12-2026):** o comportamento de metadados está inalterado na **0.1.60**; o schema atual da aplicação é **16** (a 0.1.60 acrescenta a cache de loudness). O schema **15** referido abaixo é o estado do M1/metadados desta funcionalidade.

**M1 — Base segura: IMPLEMENTADO.**

**M2a — Motor de metadados externos (sem UI): IMPLEMENTADO.**

**M2b — Wizard online no Centro de Metadados: IMPLEMENTADO.**

**M1+M2 — Fluxo consolidado num só botão: IMPLEMENTADO na 0.1.55.**

**Tarefa em segundo plano: IMPLEMENTADA na 0.1.56.**

Na **0.1.55** o botão **Preencher metadados em falta** deixa de separar M1 e M2 em duas ações. A
execução começa sempre pela etapa local do M1 (metadados da plataforma, `MetadataTags` e álbum
ligado); os fornecedores online selecionados só procuram depois os campos que continuam em falta.
O utilizador escolhe iTunes/Deezer/MusicBrainz e vê o aviso de privacidade; se não selecionar
nenhum fornecedor, a execução fica **apenas local** e não faz pedidos de rede. Há progresso por
etapas (local/online), tempo decorrido, ETA e cancelamento, e um único preview/apply/undo para
toda a execução. A mesma área passa a ter uma pequena **edição em lote da lista filtrada** para
definir/limpar ano e género e proteger/desbloquear campos, com pré-visualização das faixas
afetadas. O M3 (fingerprint/AcoustID) **não** está incluído.

Na **0.1.56** a execução deixa de estar presa ao ecrã. No Android, **Preencher metadados em
falta** corre num serviço em foreground (`dataSync`) com notificação de progresso e **Cancelar**,
notificação de conclusão, e a app pode ser minimizada ou usada durante a tarefa; ao voltar ao
Centro de Metadados, o estado observável `app.metadataJob` mostra Running ou Ready. A
pré-visualização pronta é persistida em `filesDir/metadata-pending.json` (escrita atómica e
permissões privadas quando suportadas) e só é aplicada com **Aplicar** ou descartada com
**Descartar** — nunca há aplicação automática. No desktop a mesma tarefa corre em processo no
âmbito da app (`app.scope`) e emite um aviso de conclusão. No Android 13+ é pedida a permissão
`POST_NOTIFICATIONS`; a recusa não impede a tarefa, apenas esconde o progresso e as notificações.
A segurança não muda: só campos vazios e desbloqueados, `USER`/`LEGACY` protegidos e nenhuma
escrita silenciosa.

Na **0.1.57** o ponto de entrada do Centro de Metadados muda: o chip **Metadados** desaparece da
linha de filtros da Biblioteca e passa a existir uma linha **Metadados** na área de saúde/dados da
biblioteca, nas Definições (separador e folha). Abrir a linha fecha a folha e mostra o Centro de
Metadados existente; **Voltar** regressa ao separador subjacente e, a partir do separador
Definições, regressa às Definições. O motor, a tarefa em segundo plano e o fluxo consolidado num
só botão não mudam.

O motor M2a acrescenta iTunes, Deezer e MusicBrainz com correspondência por confiança
(limiar de 0,75; abaixo disso a faixa fica ambígua ou sem correspondência e nada é escrito),
cache em disco de 30 dias/500 entradas e limites por fornecedor (250 ms iTunes/Deezer;
1,1 s MusicBrainz), pré-visualização segura e aplicação pelo job/undo do M1. O M2b liga esse
motor ao Centro de Metadados com seleção explícita de fornecedores, aviso de privacidade,
início manual, progresso/cancelamento e relatório de correspondências. Não há consulta
automática nem escrita em segundo plano.

Na **0.1.54** o M2 fica mais rápido e local-first. Antes de qualquer chamada externa, cada faixa
passa por `Platform.metadata(path)` (que cobre MP4/M4A, além de MP3/FLAC), depois por
`MetadataTags` e pelo álbum ligado; os campos resolvidos localmente ficam com fonte `TAG` e não
geram pedidos de rede. As faixas são agrupadas pelo álbum ligado ou pelas tags locais de
álbum/artista, pelo que cada álbum é consultado uma única vez, e só as faixas que continuam em
falta seguem para lookup individual. Os grupos de álbuns e as consultas por faixa correm em
paralelo limitado (4 por omissão), com um limitador por fornecedor (`Semaphore`): Deezer 3, iTunes
2 e MusicBrainz 1 pedido em curso, e inícios espaçados em 250/250/1100 ms. Os acertos de cache não
passam pelo limitador. A UI separa os preenchimentos locais `TAG`, avisa que o MusicBrainz está
limitado a ~1 pedido/s e mostra progresso com tempo decorrido, ETA e ritmo. A segurança não mudou:
só campos vazios e desbloqueados são escritos, `USER`/`LEGACY` ficam protegidos, nada é escrito
abaixo do limiar de confiança e a pesquisa continua a exigir início explícito, pré-visualização,
aplicação e desfazer, sem tarefa em segundo plano.

O que já funciona:

- **Schema 15:** `tracks.year_source`/`year_locked` e `genre_source`/`genre_locked`, com migração
  aditiva e backfill de valores existentes como `LEGACY` (idempotente). Tabelas
  `metadata_jobs`/`metadata_changes` guardam o último lote e os valores anteriores.
- **Sync aditivo:** proveniência e locks viajam no descritor de faixa (wire format 6 inalterado);
  os locks são monotónicos e clientes antigos ignoram os campos novos.
- **Edição individual:** **Editar metadados** em Música (ações de faixa) e em Explorar, com a
  mesma caixa de diálogo, fonte por campo e proteção. Uma edição manual grava `USER` e bloqueia
  o campo por omissão; é possível desbloquear explicitamente.
- **Centro de Metadados:** linha **Metadados** nas Definições (área de saúde/dados da biblioteca)
  com total, sem ano, sem género, bloqueadas e legado; o antigo chip **Metadados** da Biblioteca
  foi removido na 0.1.57. **Preencher metadados em falta** é agora um único fluxo: primeiro o M1
  local (metadados da plataforma, tags e álbum) e depois o M2 online apenas para o que continuar
  em falta, com seleção de fornecedores e aviso de privacidade. Sem fornecedores selecionados
  corre apenas localmente, sem rede. Mostra progresso por etapas com tempo decorrido, ETA e
  **Cancelar**, uma única pré-visualização (contagens locais/online e exemplos), aplicação e
  **Desfazer última atualização**.
- **Tarefa em segundo plano (0.1.56):** no Android corre num serviço em foreground (`dataSync`)
  com notificação de progresso/cancelar e de conclusão; a app pode ser minimizada ou o ecrã
  abandonado e, ao voltar, o Centro mostra Running/Ready. A pré-visualização Ready fica em
  `filesDir/metadata-pending.json` e exige **Aplicar** ou **Descartar** — nunca aplica sozinha.
  No desktop corre em processo no âmbito da app, com aviso de conclusão. `POST_NOTIFICATIONS`
  (Android 13+) é opcional para a execução.
- **Pesquisa online (M2):** usa iTunes/Deezer (por omissão) e MusicBrainz opcional. A pesquisa
  é álbum-primeiro e só recorre a faixas individuais para o que continuar em falta. Reporta
  contagens por fornecedor, ambíguas, sem correspondência, erros e exemplos com confiança; a
  aplicação usa o mesmo job/undo do M1. Só campos vazios e desbloqueados são escritos.
- **Edição em lote da lista filtrada:** definir/limpar ano, definir/limpar género e
  proteger/desbloquear, com pré-visualização do número de faixas afetadas e dos campos
  bloqueados ignorados; campos bloqueados só mudam com inclusão explícita.
- **Preenchimento seguro:** só ano/género vazios e desbloqueados; a fonte é primeiro a tag local
  (`MetadataTags`: ID3v2 `TYER`/`TDRC`/`TCON`, FLAC/Vorbis `DATE`/`YEAR`/`GENRE`) e depois o
  álbum ligado. Valores existentes, edições manuais e `LEGACY` não são reescritos.
- **Testes:** `MetadataTagsTest` e `MetadataBulkTest` (parser, prioridade tag→álbum, locks,
  preview/aplicação/undo, migração), `MetadataRemoteTest` (parsers iTunes/Deezer/MusicBrainz,
  matching/confiança, cache), `MetadataEnrichmentTest` (álbum-primeiro, fallback por faixa,
  locks, ambíguas/sem match, cancelamento) e `MetadataJobStoreTest` (persistência versionada,
  round-trip do preview e restauro de Ready) além da suite desktop/servidor.

O que **não** está incluído:

- **Limites de dispositivo:** a tarefa em segundo plano depende do sistema. Doze, gestores de
  bateria de fabricantes (OEM) e a morte do processo/serviço podem atrasar ou interromper a
  execução; a permissão de notificações no Android 13+ pode ser recusada (a tarefa continua, mas
  sem progresso visível). A validação em dispositivo real (Doze/OEM, rede lenta/offline,
  cancelar/retomar) continua recomendada.
- **M3 — fingerprint/AcoustID: NÃO IMPLEMENTADO.** Não há Chromaprint no projeto nem pedidos
  AcoustID. Esta etapa exige uma biblioteca nativa Chromaprint empacotada para Android/desktop e
  uma chave de API AcoustID; sem ambas não é possível gerar fingerprints nem resolver AcoustID.
  Também não há edição em lote de artista/álbum, desbloqueio por campo a partir do Centro nem
  histórico/rollback mais rico.
- **UI de gestão de locks:** o desbloqueio existe na edição individual; não há ainda um gestor
  dedicado de bloqueios no Centro.

---

## 1. Opinião

Atualização de metadados em lote **não é um extra; é uma necessidade**. Uma biblioteca com 89% das faixas sem ano não está “organizada”, e a Smart Library fica limitada a “Sem metadados”. O utilizador não pode corrigir 1434 faixas à mão.

A tua ideia — assinalar campos a excluir da atualização geral — está certa, mas deve ser mais fina:

- **Bloqueio por campo** (ano, género, artista, álbum), não só por faixa.
- **Proveniência** de cada valor (manual, tag, álbum, MusicBrainz, iTunes/Deezer, legado).
- **Modo por omissão: preencher apenas vazios** — nunca tocar em valores existentes.
- **Pré-visualização + desfazer** para qualquer atualização que possa alterar valores.
- **Inclusão explícita** de campos/faixas manuais ou bloqueados, nunca por omissão.
- **Nada de adivinhar**: sem correspondência confiável, a faixa fica em “Sem metadados”; o utilizador edita.

A edição manual passa a ser o que descreves: uma **correção** quando a fonte está errada, e essa correção fica protegida por omissão.

---

## 2. Princípios

1. **Nunca silencioso.** Toda a alteração em lote mostra um preview (contagem + diffs) e exige confirmação.
2. **Preencher vazios por omissão.** O modo seguro só escreve onde `year=0`/`genre=''`/etc.
3. **Manual ganha.** Edição manual marca o campo como `USER` e bloqueia-o; o lote ignora-o salvo opt-in explícito.
4. **Proveniência e confiança.** Cada valor sabe de onde veio; a UI mostra a fonte e a confiança.
5. **Desfazer.** Guardar valores anteriores por lote; “Desfazer última atualização”.
6. **Sem falsos positivos.** Correspondência ambígua fica pendente; não se inventa ano/género.
7. **Local primeiro.** Tags e álbum antes de chamadas externas; modo offline disponível.
8. **Privacidade.** Consultas externas enviam artista/título/álbum; divulgar e permitir modo local.

---

## 3. Modelo de dados (proveniência, bloqueios e histórico)

### 3.1 Por campo
Adicionar a `tracks` (schema 15), por campo relevante:

```text
year INTEGER, year_source TEXT, year_locked INTEGER
genre TEXT,  genre_source TEXT,  genre_locked INTEGER
artist TEXT, artist_source TEXT, artist_locked INTEGER
album_id TEXT, album_source TEXT, album_locked INTEGER
```

- `*_source`: `USER`, `TAG`, `ALBUM`, `MUSICBRAINZ`, `ITUNES`, `DEEZER`, `LEGACY`, `UNKNOWN`.
- `*_locked`: 1 = nunca atualizar automaticamente.
- Alternativa mais extensível: tabela genérica `track_metadata(track, field, value, source, locked, updated_at)` mantendo as colunas atuais para queries rápidas. Escolher na implementação; o importante é o conceito.

### 3.2 Migração e “legado”
Os valores existentes não têm proveniência. Para não reescrever edições manuais antigas:

- Migrar valores existentes como `source=LEGACY`, `locked=0`, mas **protegidos por omissão** no modo de atualização que altera valores.
- A UI mostra “origem desconhecida”; o utilizador pode:
  - **Bloquear** (proteger);
  - **Permitir atualização** (marcar como não-protegido);
  - Incluir no lote com opt-in.
- O modo “preencher apenas vazios” não toca em `LEGACY` de qualquer forma.

### 3.3 Histórico/undo
- `metadata_jobs(id, scope_json, started_at, finished_at, status, applied_count)`.
- `metadata_changes(job_id, track, field, old_value, new_value, old_source, new_source, applied)`.
- “Desfazer último lote” restaura `old_value`/`old_source`; manter os últimos N lotes localmente.
- Sincronizar valores e locks; o histórico pode ficar local (ou sincronizar só o último lote, opcional).

---

## 4. Fontes e prioridade

### 4.1 Ordem recomendada
1. **Manual/locked** (sempre vence).
2. **Tags do ficheiro**: ID3v2 (`TDRC`/`TYER`, `TCON`, `TPE1`, `TALB`), Vorbis/FLAC, MP4 quando suportado.
3. **Álbum**: ano/género do álbum ligado; deteção/completamento de álbuns.
4. **MusicBrainz**: pesquisa por artista+título/álbum; ano, género/tags, release.
5. **iTunes/Deezer**: ano/género/capa do álbum.
6. **Fingerprint/AcoustID** (fase posterior): para singles ambíguos; exige Chromaprint.
7. **Desconhecido**: não inventar.

A prioridade pode ser configurável (“preferir tags” vs “preferir online”), mas os locks manuais são invioláveis sem opt-in.

### 4.2 O que já existe no MLib
- `Track.year`/`genre` e `TrackFacets` (schema 15 acrescenta proveniência e locks), com fallback de álbum (`Models.kt`/`TrackFacets.kt`).
- `MetadataTags` lê ano/género de ID3v2 e FLAC/Vorbis localmente; `previewMissingMetadata`/`applyMissingMetadata`/`undoLastMetadataJob` implementam o lote seguro (schema 15).
- Álbuns com `year`/`genre` e enriquecimento (iTunes/Deezer; `AlbumEnrichment`).
- `Knowledge`/MusicBrainz para informação musical (com atribuição/cache).
- `ReplayGain` (parser ID3v2/Vorbis) já demonstra que a leitura de tags é viável; pode ser estendida para tags de metadados.
- **A data da mensagem Telegram (`date`) não é ano de lançamento** — nunca usar como `year`.

### 4.3 Realidade dos 1434
- Muitas faixas são singles sem álbum/tag; **tags + álbum** podem resolver uma parte; **lookup externo** resolve outra; algumas ficarão em “Sem metadados”.
- O lote deve reportar: resolvidas, ambíguas, sem correspondência, bloqueadas.
- Não prometer 100%; prometer **zero overwrites silenciosos** e **revisão**.

---

## 5. Modos de atualização

| Modo | O que faz | Quando usar |
|---|---|---|
| **Preencher vazios** (default) | Só escreve onde o campo está vazio/0; nunca altera existentes | Primeiro passo; resolve a maioria dos “Sem ano” sem risco |
| **Atualizar não confirmados** | Atualiza valores de fonte (`TAG`/`ALBUM`/online), mas não `USER`/`locked`/`LEGACY` sem opt-in | Corrigir metadados antigos de fonte |
| **Atualização completa** | Pode substituir qualquer valor; exige preview e opt-in para `USER`/`locked`/`LEGACY` | Limpeza consciente |
| **Seleção manual** | Só faixas selecionadas/filtradas | Correções pontuais em lote |

Sempre com preview, contagem e undo.

---

## 6. UX

### 6.1 Centro de Metadados
Local: Biblioteca → **Metadados** (ou Settings → Saúde da biblioteca).

- Resumo: faixas totais, sem ano, sem género, sem artista, sem álbum, bloqueadas, origem desconhecida.
- Filtros: “Sem ano”, “Sem género”, “Sem álbum”, “Sem artista”, “Editado manualmente”, “Bloqueado”, “Origem desconhecida”.
- Ações:
  - **Atualizar metadados** (wizard);
  - **Gerir bloqueios**;
  - **Rever alterações**;
  - **Desfazer último lote**;
  - **Marcar legado como atualizável** (com confirmação).

### 6.2 Wizard de atualização
1. **Âmbito:** toda a biblioteca / só vazios / filtro atual / seleção.
2. **Campos:** ano, género, artista, álbum (checkbox por campo).
3. **Fontes:** tags, álbum, MusicBrainz, iTunes/Deezer; ordem; modo offline.
4. **Proteção:** excluir `USER`/`locked`/`LEGACY` (default); incluir manualmente (checkbox explícito).
5. **Preview:** tabela `faixa | campo | atual | novo | fonte | confiança`; aceitar/desfazer por linha; contagens.
6. **Aplicar:** progresso, cancelar, resumo (aplicadas/ignoradas/ambíguas/sem match).
7. **Undo:** “Desfazer este lote”.

### 6.3 Edição individual (também em Música!)
- Adicionar **“Editar metadados”** ao menu/ação de faixa em **Música** (hoje só existe em Explorar).
- Campos: ano, género, artista, álbum; mostrar **fonte** e **cadeado** por campo.
- Editar marca `source=USER` e `locked=1` por omissão; botão “Permitir atualizações futuras” para desbloquear.
- “Repor da fonte” remove o override e volta ao valor de tag/álbum/externo.
- Edição em lote da seleção: definir/limpar ano/género, bloquear/desbloquear.

### 6.4 “Sem metadados”
- Página dedicada com as faixas sem ano/género; ações de edição e “tentar atualizar”.
- Mostrar por que ficou sem metadados (sem tag, sem álbum, sem match).

---

## 7. Sync e compatibilidade

- Sincronizar `year`/`genre` (já feito) e adicionar `year_locked`/`genre_locked`/`year_source`/`genre_source` de forma **aditiva**.
- `LEGACY` é um estado local/migrado; ao editar/bloquear, passa a `USER`/`locked`.
- Não sincronizar o histórico completo por omissão (privacidade/tamanho); opcional último lote.
- Conflitos: LWW por campo; lock vence sempre; se um dispositivo bloqueia, o valor não é sobrescrito noutro.
- Testar compatibilidade: cliente antigo ignora campos novos; novo cliente trata ausência como `LEGACY`/desconhecido.

---

## 8. Desempenho, rede e privacidade

- 1618 faixas: tags/álbum são rápidos; chamadas externas são o gargalo.
- MusicBrainz ~1 req/s; iTunes/Deezer com limites; cache agressiva; backoff; pausar/retomar.
- Job em **foreground** com notificação/progresso e cancelamento; nunca bloquear a UI.
- Modo **offline/local** (tags+álbum) sem chamadas externas.
- Divulgar o que é enviado (artista/título/álbum) e permitir desativar online.
- Resultado do job: resolvidas, ambíguas, sem match, bloqueadas; exportar relatório local.

### 8.1 Local-first e concorrência (0.1.54)

- **Ordem local:** `Platform.metadata(path)` → `MetadataTags` → álbum ligado → fornecedores. Os
  campos já resolvidos localmente não gastam rede.
- **Um lookup por álbum:** grupos a partir do álbum ligado e das tags locais de álbum/artista;
  lookup individual apenas para as faixas restantes.
- **Paralelismo limitado:** 4 grupos/faixas por omissão, com resultados aplicados em sequência
  (sem corridas nos contadores).
- **Limites por fornecedor:** Deezer 3, iTunes 2, MusicBrainz 1 em curso; inícios a 250/250/1100 ms.
  A cache (30 dias) não é sujeita ao limitador.
- **Limites que se mantêm:** MusicBrainz ~1 pedido/s; quotas de iTunes e Deezer; ficheiros sem
  tags nem álbum continuam a precisar de lookup por faixa. **Não é prometido um tempo fixo** — a
  duração depende da rede, dos fornecedores e da cache.

### 8.2 O que cada etapa faz no fluxo único (0.1.55)

- **M1 (sempre, local):** preenche apenas ano/género vazios e desbloqueados a partir dos
  metadados da plataforma (incluindo MP4/M4A), das tags do ficheiro e do álbum ligado. Não usa
  rede; os valores ficam com fonte `TAG`/`ALBUM`.
- **M2 (depois, online opcional):** procura apenas os campos que continuam em falta, primeiro por
  álbum e depois por faixa, nos fornecedores selecionados, com confiança, cache e limites. Sem
  fornecedores selecionados esta etapa é ignorada e a execução termina local-only.
- **Uma só operação:** ambas as etapas alimentam o mesmo preview, a mesma aplicação e o mesmo
  undo; a segurança é comum (vazios/desbloqueados, `USER`/`LEGACY` protegidos, sem escrita abaixo
  do limiar).

### 8.3 Segundo plano e persistência (0.1.56)

- **Android — serviço em foreground:** `MetadataService` corre com tipo `dataSync`, mostra uma
  notificação de progresso com **Cancelar** e uma notificação de conclusão. Sair do ecrã ou
  minimizar a app não cancela a tarefa; ao voltar, a UI observa `app.metadataJob` e mostra
  Running/Ready. `POST_NOTIFICATIONS` é pedido no Android 13+; a recusa não bloqueia a tarefa.
- **Persistência do preview:** ao terminar, o preview Ready é guardado em
  `filesDir/metadata-pending.json` por `MetadataPendingStore` (JSON versionado, escrita atómica,
  permissões privadas quando suportadas). Ao arrancar, a app restaura esse preview como Ready.
- **Aplicação explícita:** **Aplicar** usa o caminho normal de `applyMetadataJob` e **Descartar**
  remove o ficheiro; não existe auto-apply nem escrita silenciosa. O ficheiro só contém o preview,
  nunca valores já aplicados.
- **Desktop:** a plataforma predefinida corre a tarefa em processo no `app.scope` e emite um aviso
  de conclusão; fechar a app encerra a tarefa.
- **Limites de dispositivo:** Doze, gestores de bateria de fabricantes (OEM) e a morte do
  processo/serviço podem atrasar ou interromper a execução. Sem permissão de notificações o
  progresso não é visível. A validação em dispositivo real (Doze/OEM, rede lenta/offline,
  cancelar/retomar) continua recomendada.

---

## 9. Testes

- Unidade: prioridade de fontes; locks; modos (vazios/não confirmados/completo); `LEGACY`; preview; undo; sync de locks; migração.
- Providers falsos (tag/álbum/MB/iTunes) para deterministicidade.
- Performance: 1.600+ faixas; progresso/cancelamento; cache. Na 0.1.56, 348 testes desktop + 52
  de servidor verdes, incluindo o fluxo combinado M1→M2 (contagens, apenas-local sem
  fornecedores, preview único), a edição em lote da lista filtrada e a persistência/restauro do
  preview Ready (`MetadataJobStoreTest`).
- UI: edição individual em Música; wizard; preview; filtros; “Sem metadados”.
- Dispositivo: lote real, rede lenta/offline, cancelar/retomar, sync entre dispositivos.

---

## 10. Fases e esforço

| Fase | Entrega | Esforço |
|---|---|---|
| **M1 — Base segura** | schema 15 com `source`/`locked`; migração `LEGACY`; edição individual em Música + Explorar; lote “preencher vazios” com tags/álbum; preview/undo; filtros “Sem metadados” — **IMPLEMENTADO na 0.1.52** | 4–6 dias |
| **M2 — Fontes externas** | MusicBrainz/iTunes/Deezer; matching/confiança; cache/rate-limit; modo offline; relatório — **IMPLEMENTADO (motor + UI); otimizado na 0.1.54; consolidado com o M1 num só botão na 0.1.55** | 4–6 dias |
| **M3 — Avançado** | fingerprint/AcoustID; edição em lote de campos; histórico/rollback mais rico; sync de proveniência — **PENDENTE**; o fingerprint exige Chromaprint nativo (Android/desktop) e uma chave AcoustID, que não estão no projeto | 3–5 dias |

**Total M1+M2:** ~8–12 dias + validação. O M1 já resolve muitos “Sem ano” (tags/álbum) sem risco e dá a base de locks/preview/undo.

---

## 11. Riscos e decisões

- **Proveniência dos valores atuais:** sem histórico, `LEGACY` + proteção por omissão é o compromisso seguro.
- **Matching externo:** falsos positivos; usar confiança, preview e “sem match” em vez de adivinhar.
- **Género:** taxonomia livre; normalizar/tokens; multi-género; não bloquear.
- **Custo/limites:** MusicBrainz 1 req/s; lote pode demorar; comunicar progresso.
- **Storage/tags:** ficheiros Telegram podem não ter tags; download para ler tags tem custo.
- **Sync:** locks/proveniência aditivos; testar clientes antigos.
- **Privacidade:** consultas externas; opt-in e divulgação.

---

## 12. Recomendação

**M1 foi implementado na 0.1.52** (schema 15, edição individual com locks, Centro de Metadados,
lote “preencher apenas vazios” com tags + álbum, preview e undo). **M2 foi implementado** com
iTunes/Deezer/MusicBrainz, confiança, cache, rate-limit, modo offline e wizard online, **ficou
mais rápido na 0.1.54** com resolução local-first, agrupamento por álbum e concorrência limitada,
e **foi consolidado com o M1 na 0.1.55**: um só botão corre o local primeiro e o online só para o
que falta, com uma edição em lote da lista filtrada. **Na 0.1.56 a execução passa a correr em
segundo plano** — serviço em foreground no Android com notificação/progresso/cancelar e
persistência do preview Ready, e em processo no desktop — mantendo **Aplicar**/**Descartar**
explícitos e sem auto-apply. **M3 fingerprint/AcoustID fica depois** e exige Chromaprint nativo e
uma chave AcoustID; não está nesta versão.
