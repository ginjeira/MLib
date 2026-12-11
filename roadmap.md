# MLib — roadmap de implementação por waves

**Versão:** 1.0  
**Data:** 20-11-2026  
**Âmbito:** Android primeiro. Desktop permanece congelado.  
**Documentos de referência:** `docs/mlib/PRODUCT-UX-PROPOSAL.md`, `docs/mlib/MCAT-PLAYER-PORT-STATUS.md`, `docs/mlib/PORTABILITY-GAPS-REPORT.md`, `docs/mlib/PORTABILITY-CONTRACT.md`.

Este é o plano de execução corrente. O histórico detalhado permanece em `docs/mlib/ROADMAP.md`.

## 0. Estado das versões 0.1.27 a 0.1.67

Verificado em **11-12-2026**.

| Item | Estado |
|---|---|
| Última release pública | **v0.1.66** ([release](https://github.com/ginjeira/MLib/releases/tag/v0.1.66)) |
| Versão corrente | **v0.1.67 (preparada, não publicada)** — Redesign da rádio, For You no Android Auto e fiabilidade global da rádio: secções de primeiro nível Música/Rádio/Podcasts, dock de leitor global e leitor de rádio completo com now-playing/artwork ICY, filtros e favoritas reordenáveis; For You nativo via `isSuggested` (com pasta fallback “Para si”) com playlists e rádios favoritas e início da playlist recomendada na primeira faixa em ordem normal; probing de streams/caches de saúde, re-resolução, países/idiomas por omissão derivados do locale (sem países hardcoded), estações personalizadas, importação M3U/PLS e pesquisa global TuneIn com kill switch. Testes: 797 desktop + 52 servidor = 849. Validação em dispositivo/Android Auto/DHU pendente |
| Versão anterior | **v0.1.66** (Rádio Lote 5a e retomada automática no Android Auto; publicada em 11-12-2026). |
| Baseline de consolidação RC0–RC6 (histórico) | **v0.1.43** (tag local/histórica; ver log de release). |
| Tags `v0.1.44`–`v0.1.66` | **Publicadas** com builds e assets em GitHub Releases; a tag `v0.1.43` é local/histórica e **não foi publicada**. O SHA-256 canónico de cada versão publicada é o respetivo `SHA256SUMS.txt` (não duplicado aqui) |
| Tag v0.1.62 | **Publicada** (run `48365630245`); publicada em 09-12-2026 (`publishedAt` `2026-12-09T17:52:45Z`) |
| Tag v0.1.63 | **Publicada** (commit `f4fbbaa`; run `48566849774`); publicada em 10-12-2026 (`publishedAt` `2026-12-10T14:29:26Z`) |
| Tag v0.1.64 | **Publicada** (commit `1e73083`; run `48680057806`); publicada em 11-12-2026 (`publishedAt` `2026-12-11T00:22:12Z`) |
| Tag v0.1.65 | **Publicada** (commit `2cf6db6`; run `48776234502`); publicada em 11-12-2026 (`publishedAt` `2026-12-11T11:54:03Z`) |
| Tag v0.1.66 | **Publicada** (commit `4143221`; run `48799760201`); publicada em 11-12-2026 (`publishedAt` `2026-12-11T14:32:03Z`) |
| Tag v0.1.67 | **Preparada** (local, não publicada; sem commit/tag/push nesta preparação) |
| Tag `v0.1.27` | **Criada** (`fda3eb0`); build `45039489724` |
| Tag `v0.1.28` | **Criada** (`6ccff1b`); build `45043559683` |
| Tag `v0.1.29` | **Criada** (`b8c5162`); build `45047965275` |
| Tag `v0.1.30` | **Criada** (`980d09f`); build `45061552047` |
| Tag `v0.1.31` | **Criada** (`f4d08ca`); build `45088467464` |
| Tag `v0.1.32` | **Criada** (`6c2a3a0`); build `45803904113` |
| Tag `v0.1.33` | **Criada** (`0532428`); build `45823768450` |
| Tag `v0.1.34` | **Criada** (`17974f8`); build `45842109901` |
| Tag `v0.1.35` | **Criada** (`b6e8e4b`); build `46946245452` |
| Tag `v0.1.36` | **Criada** (`a03646e`); build `47089454311` |
| Tag `v0.1.37` | **Criada** (`dd5f04c`); build `47149533451` |
| Tag `v0.1.38` | **Criada** (`3970657`); build `47204461568` |
| Tag `v0.1.39` | **Criada** (`661fa71`); build `47212268243` |
| Tag `v0.1.40` | **Criada** (`41b950c`); build `47379064887` |
| Tag `v0.1.41` | **Criada** (`a7d3b85`); build `47387165799` (attempt 2 após HTTP 429 do Maven Central) |
| Tag `v0.1.42` | **Criada** (`836c79a`); build `47559324488` |
| Packages | 0.1.27 / 1027, 0.1.28 / 1028, 0.1.29 / 1029, 0.1.30 / 1030, 0.1.31 / 1031, 0.1.32 / 1032, 0.1.33 / 1033, 0.1.34 / 1034, 0.1.35 / 1035, 0.1.36 / 1036, 0.1.37 / 1037, 0.1.38 / 1038, 0.1.39 / 1039, 0.1.40 / 1040, 0.1.41 / 1041, 0.1.42 / 1042, 0.1.43 / 1043, 0.1.44 / 1044, 0.1.45 / 1045, 0.1.46 / 1046, 0.1.47 / 1047, 0.1.48 / 1048, 0.1.49 / 1049, 0.1.50 / 1050, 0.1.51 / 1051, 0.1.52 / 1052, 0.1.53 / 1053, 0.1.54 / 1054, 0.1.55 / 1055, 0.1.56 / 1056, 0.1.57 / 1057, 0.1.58 / 1058, 0.1.59 / 1059, 0.1.60 / 1060, 0.1.61 / 1061, 0.1.62 / 1062, 0.1.63 / 1063, 0.1.64 / 1064, 0.1.65 / 1065, 0.1.66 / 1066 e 0.1.67 / 1067 |
| Assinatura | `6e8fc1d09b55e70c6183b8cbbebad96d935f01a24558af356b697a942541e200` |
| Publicação automática | **Desativada**; cada versão é acordada com o owner |
| Próxima versão | **A acordar** (após a 0.1.67, que está preparada e não publicada) |

**Hashes publicados (histórico até 0.1.42):**

- `mlib-0.1.42-arm64.apk` — `aafd2ce0fa179391ef219c37e02e9d083bbd2e409f29fae40fe5f4842dc3f1a7`
- `mlib-0.1.42-x86_64.apk` — `0aafbbc84aa5b578a3f71bc51687422a808032af33c6d8555055611a89924f2b`
- `SHA256SUMS.txt` — `e3d9adea0fd7a80ab737a21fc31ac9fbf604919db1cfbace41e4785cb48a9f0c`

**Hashes publicados (0.1.41):**

- `mlib-0.1.41-arm64.apk` — `e8a07c0df9b2a0281fd04eeb2ef577353f38cad26c7b4dd5d277987c4cf70cea`
- `mlib-0.1.41-x86_64.apk` — `efcad5899af1e7845c7f0e37373654fabbc1fe0ca307cfa4f5d39df69cf9fbcb`
- `SHA256SUMS.txt` — `84a494e3ca9f762128ee7e1ec4d07a8704810a116e3a3fa5245809d3fcbb8167`

**Hashes publicados (0.1.40):**

- `mlib-0.1.40-arm64.apk` — `3ebbb1503afc180cbd235dbb53a3a684b9b72bae023af5d64144d9eed903fe6a`
- `mlib-0.1.40-x86_64.apk` — `cb37408a341eb7b76f1973bcb4dc7f4e8d9e0c10a260cca36f9e559344ab8c1e`
- `SHA256SUMS.txt` — `424ba7162ec0cad6b2ea635fbaecf3717b1eedead4401c66adfbc9540e521fce`

**Hashes publicados (0.1.39):**

- `mlib-0.1.39-arm64.apk` — `916678c69aa6be99aec844530b5886c692b5375c9d5eacbd2d0bb894bc884f60`
- `mlib-0.1.39-x86_64.apk` — `1269c6de04aeab2c91b0470b6a032e526a1b91a4973e94d670fd1b983e72ab2f`
- `SHA256SUMS.txt` — `9e962665fdc2262b4969fbc592615e46b0a5cc9adaf60eb8140734b0f7d2c1e4`

**Hashes publicados (0.1.38):**

- `mlib-0.1.38-arm64.apk` — `e79a5544b6ed99e3409d24aa89d4343b5ae2b5a0a6b9af30c146eb37fc1c8c97`
- `mlib-0.1.38-x86_64.apk` — `31111525281b780223d508dff0466a75a7bae7fae1fdf16a6433d5fa51af8750`
- `SHA256SUMS.txt` — `6a0e81010b8e86026b71f77bfb109cfc015739cc15cd0e43674129e04ccbe6af`

**Hashes publicados (0.1.37):**

- `mlib-0.1.37-arm64.apk` — `359bd06b92ec11ce29e131c6ad3378c1977029ab535707bc454ae9426a193725`
- `mlib-0.1.37-x86_64.apk` — `4847062fbb343d5fd046cd6098211e80a2e56401a677e9a7dedfd1e482c1a890`
- `SHA256SUMS.txt` — `2a25cdc41dd721110a042aa049529e136f96f17a38a0cfe72cfce9b4d9a89bb3`

**Hashes publicados (0.1.36):**

- `mlib-0.1.36-arm64.apk` — `8c4e763ff63abe55c3e362e83bc5feaefc43bda63bed73e7b60dadd664402c01`
- `mlib-0.1.36-x86_64.apk` — `94418aa17a1165794331561bdeb0618888c364e7e87da1a687f09658f002509f`
- `SHA256SUMS.txt` — `0ca0b2aa4971642031da0b20e568c4956b860096e93600466333635f0c0ae8fb`

**Hashes publicados (0.1.35):**

- `mlib-0.1.35-arm64.apk` — `2b76af72ab3c80c2cc49d897176ec95ebb90d9522f67a9bac57c6c971a1f005c`
- `mlib-0.1.35-x86_64.apk` — `3ec08aab78c63e7cb99b739b98f30511a98e8cf33cf4586d52a212cd1e2a12b6`
- `SHA256SUMS.txt` — `3b3de881b83596e77cdfb073221567539163dbff64bfda9a489d739158c122e5`

**Hashes publicados (0.1.34):**

- `mlib-0.1.34-arm64.apk` — `a415c9b16af9116ba8da192f97a4595dd9a68e72a5b54e06dad898898ac15464`
- `mlib-0.1.34-x86_64.apk` — `c726db6c3c07f83a19a537580ade3e961fcd0bdbfd833fefdabf724a227ee199`
- `SHA256SUMS.txt` — `6589f3f5814d9efe7919364ebb3ecf6a8075919338896a9adc16d4074ebc89ca`

**Hashes publicados (0.1.33):**

- `mlib-0.1.33-arm64.apk` — `19e435630b5fa2904252b791842ba63bb10e23d915aba313956067e78588917d`
- `mlib-0.1.33-x86_64.apk` — `198890e6be00f94c87e3a390cef393137f744dccc5c21fc5b8edd3ea9f9f91f3`
- `SHA256SUMS.txt` — `e56eedbb07f1cd8ebf267bc34259ae5f4399c674a711379e24f37420ceffacf7`

**Hashes publicados (0.1.32):**

- `mlib-0.1.32-arm64.apk` — `1c41e9eece29859556c8785f9d6bcdd856abe53342e49829321e4ece3f491593`
- `mlib-0.1.32-x86_64.apk` — `79a3b3bb59b8fe8497f34f52162c2bfc2024d984af027c645d249eb1375bd0eb`
- `SHA256SUMS.txt` — `5e4e7d3f5507765e37dcf472e599f9b8c9af0034e2314094c2c90ee85864f940`

**Hashes publicados (0.1.31):**

- `mlib-0.1.31-arm64.apk` — `29487e747d7e200b8d1a869c2d31e5b1c435519f67acf3c24231e2f33559eb1c`
- `mlib-0.1.31-x86_64.apk` — `1c3ded77fe0d1419de7bac4734a96906105ed178a8771a249d93dffa93f62c2c`
- `SHA256SUMS.txt` — `e55279021365bda77e69cb83f65c75cb673cc2c1af069353c6f2fa887aa87a28`

**Hashes publicados (0.1.30):**

- `mlib-0.1.30-arm64.apk` — `6e9c06cbcc4962de08fdcbbdd5457ce240cbbcc7afe4b33129bbc48f0070fec5`
- `mlib-0.1.30-x86_64.apk` — `0a0d261e6457d220151cda5c9841dfd534b35740831620a8a2c3ee62ab74f455`
- `SHA256SUMS.txt` — `76b677ced0e06a66d3b869f3a51b03a8571962f62dd2bdd0fcd5d32ebf459fd6`

**Hashes publicados (0.1.29):**

- `mlib-0.1.29-arm64.apk` — `2c2f74c6dc597d245a60d52d36f683f517c36fd9546784d67e25764c7b563e7b`
- `mlib-0.1.29-x86_64.apk` — `38fee437d4bddd69e3f325d13dc54e5f878445c51d53b3c625ea1d1ff35d0848`
- `SHA256SUMS.txt` — `f0f28f722a5ed15711f646b7e1d5317d00812c1f0106492b8acf8c45661c8eea`

**Hashes publicados (0.1.28):**

- `mlib-0.1.28-arm64.apk` — `efab5104a5feffe24fb2e8126ba8e4f27d3c146ab0180ad83ee3242883f1584c`
- `mlib-0.1.28-x86_64.apk` — `5da8eb4bf25f7b3f00d2dbb45ca8a90fa77ea001e83b0b55495de0f4d46efe47`
- `SHA256SUMS.txt` — `cf66a27baa03d0e4194951e4b88cc0681ecbe8e402896733f05803d18836b6e7`

**Hashes publicados (0.1.27):**

- `mlib-0.1.27-arm64.apk` — `cff337aaa7eb77da5dc831e4569ab3f06c9abea5331e5bfa8381e56cc5280879`
- `mlib-0.1.27-x86_64.apk` — `6e388daf030e6fa4969666644a95d4d166226dcc51a00ab90597f192c141a7d9`
- `SHA256SUMS.txt` — `4eb98fb62b4c4d4b80059abcfca9d96b5d936d3a22ba43ee9d09c258a14ab4ae`

> A partir da **0.1.44** (primeira release publicada depois da 0.1.42; a 0.1.43 foi apenas uma consolidação local/histórica), o SHA-256 canónico é o `SHA256SUMS.txt` de cada release em GitHub Releases; não se duplicam aqui todos os hashes. A lista acima é histórica e termina na 0.1.42.

**Conteúdo por versão:**

- **0.1.27:** fix de “Completar álbum”, revisão de aquisição antes de escrever na biblioteca, app lock, Wave 8 (conhecimento com fonte e cache), capas personalizadas, anel de completude, temas AMOLED/contraste e reparação de biblioteca.
- **0.1.28:** Android Auto completo para reprodução (Início, pesquisa por voz na biblioteca, notificações e capas personalizadas).
- **0.1.29:** Wave 2 — navegação de 4 destinos, Início, Biblioteca com chips e artistas, Procurar, Definições em ecrã completo, gradiente da arte no player e superfícies sólidas.
- **0.1.30:** correções — recolha de playlists espera a contagem anunciada, cancelamento de pesquisa silencioso, cancelamento de obtenção com `/cancel` ao bot, página de artista e conhecimento localizado, aquisição pré-preenchida e confirmação de downloads offline.
- **0.1.31:** CloudSync transporta capas de faixa (favoritas já viajavam), formato 6 compatível com pacotes antigos e segredos sempre excluídos.
- **0.1.32:** correção do Android Auto — escolher uma faixa inicia a reprodução em vez de limpar a fila partilhada com o telemóvel.
- **0.1.33:** Android Auto com play e anterior/seguinte em playlists, álbuns, artistas, favoritas, offline, recentes e todas as faixas; a lista visível passa a ser a fila ao escolher uma faixa.
- **0.1.34:** reparar o CloudSync cria mesmo um canal novo e ignora o antigo; uma chave recriada deixa de ficar presa a pacotes antigos e uma chave errada é indicada explicitamente.
- **0.1.35:** listas de Início, álbuns e artistas deixam de ficar escondidas atrás do mini-player; capas locais e arte de faixa passam a aparecer no Android Auto para álbuns, playlists e artistas.
- **0.1.36:** a aquisição deixa de confundir anos no título com contagem de faixas, reconhece mais mensagens de conclusão do bot e mostra o progresso de envio durante o encaminhamento.
- **0.1.37:** o CloudSync preserva e repara os membros de álbuns/playlists em atualizações só de metadados; capas locais de playlists carregam corretamente e há uma imagem de género como fallback.
- **0.1.38:** capas http/https voltam a carregar com o fetcher de rede do Coil; capas locais aparecem nas listagens de álbuns e há fallback para mosaico/arte de faixa quando uma capa falha.
- **0.1.39:** no Android Auto, tocar numa playlist, álbum ou artista abre o conteúdo em vez de iniciar reprodução; as coleções continuam tocáveis pelo respetivo ID.
- **0.1.40:** ordenação em todos os separadores da Biblioteca — Faixas, Favoritos, Playlists, Álbuns, Artistas e Origens — com campo + direção, comparação sensível ao locale, valores em falta no fim e escolha persistida por separador; menu de ordenação reutilizável.
- **0.1.41:** a obtenção de música continua em segundo plano quando o painel é fechado ou perde o foco; o progresso passa a ocupar o lugar da zona de escolha e há aviso de continuidade; o estado deixa de ficar preso em cancelamento.
- **0.1.42:** playlists ordenáveis por data de criação/última alteração, faixas ordenáveis por álbum e ordem personalizada de playlists com arrastar; BD v13 com `created_at`/`updated_at`/`position`.
- **0.1.43:** consolidação RC0–RC6 — servidor seguro por omissão com pools/timeouts limitados, convergência do CloudSync, aquisição recuperável, endurecimento Android, integridade de CI/release e supply chain (lockfiles + verificação de dependências), com testes de servidor/desktop alargados. Versão local; publicação depende de build Android em CI com SDK.
- **0.1.44:** patch consolidado pós-0.1.43 — Início respeita ocultar duplicados (sem duplicados em "Adicionadas recentemente"), mosaicos de playlists mostram capa/arte da primeira faixa sem repetir o nome, correções de build/lint Android (`ClipData`, `MEDIA_PLAY_FROM_SEARCH`, `SessionError`, `collectAsStateWithLifecycle`) e correção do checksum das dependências do desktop. Baseline CI verde (Android assembleDebug+lint, testes de servidor, imagem desktop).
- **0.1.45:** patch de UI pós-0.1.44 — separador Definições deixa de ficar escondido atrás da barra do now-playing (`embeddedInDock`), detalhe de artista passa a reservar `LocalDockInset + 24.dp` em vez de 120dp fixos, e a folha da fila de reprodução ganha padding inferior. Auditoria de insets registada em `docs/mlib/UI-INSET-AUDIT.md`; baseline CI verde (`ace0858`, run 47702602185).
- **0.1.46:** qualidade de áudio local por dispositivo — secção “Qualidade de reprodução” com equalizador (`OFF/FLAT/ROCK/POP/JAZZ/BASS/VOCAL` e reposição; `Equalizer` no Android, filtro `af` no mpv), normalização/ReplayGain em MP3/FLAC com limitação por pico e pré-amplificação (`LoudnessEnhancer` no Android, `replaygain` no mpv) e transição com fade-out/in em faixas automáticas (`0/2/4/6/8/12 s`, explicitamente sem sobreposição). Chaves locais fora de `LibrarySync.settings`; crossfade sobreposto fica para a evolução com dois motores/`AudioProcessor`. Mantém as correções de inset da 0.1.45.
- **0.1.47:** crossfade verdadeiro/sobreposto em beta — `CrossfadePlayer` composto por dois `ExoPlayer` com pré-carregamento, sobreposição e handoff, efeitos (EQ/normalização) por motor, e recuo para o fade simples quando o segundo motor não está disponível. Novo interruptor local `true_crossfade` (desligado por omissão) em Definições → Qualidade de reprodução; o serviço lê a flag no arranque. Mantém a 0.1.46; requer validação de áudio em dispositivo.
- **0.1.56:** tarefa de metadados em segundo plano. No Android, **Preencher metadados em falta** corre num serviço em foreground (`dataSync`) com notificação de progresso/cancelar e notificação de conclusão, pelo que a app pode ser minimizada ou o ecrã abandonado e continua utilizável; ao voltar, o Centro de Metadados mostra Running/Ready. A pré-visualização pronta é persistida em `filesDir/metadata-pending.json` e só é aplicada com **Aplicar** ou descartada com **Descartar** — nunca há aplicação automática. No desktop a tarefa corre em processo no âmbito da app, com aviso de conclusão. `POST_NOTIFICATIONS` é pedido no Android 13+; recusar não bloqueia a tarefa. A segurança mantém-se: só campos vazios e desbloqueados, `USER`/`LEGACY` protegidos e sem escritas silenciosas. **M3 fingerprint/AcoustID não está incluído.** Validação: 348 testes desktop + 52 de servidor e baseline Android em CI; validação em dispositivo (Doze/OEM, permissão de notificações) recomendada.
- **0.1.67:** redesign da rádio, For You no Android Auto e fiabilidade global da rádio (preparada localmente, não publicada). Secções de primeiro nível **Música/Rádio/Podcasts**, uma **dock de leitor global** e um **leitor de rádio completo** com now-playing/artwork ICY, filtros de rádio e favoritas reordenáveis no telemóvel. O Android Auto ganha uma fonte nativa **For You** via `LibraryParams.isSuggested`, com uma pasta fallback **“Para si”**, uma lista plana e playlists/favoritas como recomendações; uma playlist recomendada começa na primeira faixa em ordem normal. A fiabilidade da rádio acrescenta **probing de streams e caches de saúde**, **re-resolução**, países/idiomas por omissão **derivados do locale** (sem países hardcoded), **estações personalizadas**, importação **M3U/PLS** e **pesquisa global TuneIn** como segunda fonte com **kill switch**. Testes: 797 desktop + 52 servidor = 849. Residuais: API pública/ToS/limites de taxa do TuneIn e streams apenas HTTP, diretórios Icecast/comerciais adiados, metadados ICY de HLS não analisados, suporte/cache do `isSuggested` no host do AA, seletor de ficheiros personalizado ausente e apenas playlists/favoritas como recomendações; validação em dispositivo/Android Auto/DHU por fazer.
- **0.1.66:** Rádio (Lote 5a) e retomada automática no Android Auto (publicada em 11-12-2026, run 48799760201). Nova área Radio Browser com pesquisa e estações populares, favoritas e reproduzidas recentemente, reprodução em direto através da MediaSession existente com suporte HTTP/HTTPS e HLS, estações apenas HTTPS e erros retentáveis; Rádio no Android Auto (Favoritas/Recentes) com raiz Início/Biblioteca/Rádio mais simples. A definição de retomada automática do Android Auto passa a honrar a última reprodução: reinicia a última estação de rádio ou retoma a última fila de música. A rádio é em direto/não pesquisável e fica excluída do crossfade e da normalização medida, mantendo EQ e limiter de segurança. Testes: 669 desktop + 52 servidor = 721. Residuais: metadados now-playing ICY e reconexão de stream, sem pesquisa de rádio no AA (apenas faixas), rádio no desktop não suportada, favoritas/recentes em JSON local (não sincronizadas) e variabilidade de HLS/dispositivo; validação em dispositivo/Android Auto/DHU por fazer.
- **0.1.65:** normalização de streaming v2 completa (publicada em 11-12-2026, run 48776234502). A normalização de loudness passa a ser automática e ligada por omissão no Android: tags ReplayGain/R128 lidas de MP3/FLAC/Ogg/Opus/MP4-M4A com fallback medido; medição on-demand de ficheiros locais/cache TDLib completos sem tarefa para toda a biblioteca; streams resolvidos por `fileKey` antes de existir caminho local, com fallback não positivo e upgrade automático; ganho de álbum para reprodução sequencial (tags ou agregado medido ponderado por energia) e ganho de faixa em playlists/aleatório; rampa de 250 ms, limiter de segurança `DynamicsProcessing` além do teto estático de -1 dBTP e CTA-2075 automático do Android 15 via Media3 para AAC/xHE-AAC. A ação de análise em massa foi removida, o Desligado explícito é respeitado e o modo legado ReplayGain migra para Automático. Testes: 609 desktop + 52 servidor = 661. Publicada em 11-12-2026. Residuais: sem limiter true-peak sample-accurate, iTunNORM ignorado, CTA-2075 apenas AAC/xHE-AAC (pode empilhar com o ganho da app), fingerprints de álbum refrescados na medição e validação em dispositivo/Android Auto por fazer.
- **0.1.64:** Lote 3 — EQ por superfície e normalização de streaming. O equalizador passa a ter perfis separados **DEVICE** e **Android Auto**, selecionados automaticamente quando um controlador de media de carro (car-host) se liga e mostrados no diálogo do EQ com um seletor Telemóvel/tablet vs Android Auto; o perfil de carro herda o perfil de dispositivo até ser personalizado e fica guardado localmente. A normalização de loudness passa a funcionar em faixas de streaming: o ganho é resolvido pelo `fileKey` do Telegram mesmo sem caminho local concluído, um fallback não positivo mantém a reprodução definida e deixa o crossfade prosseguir, e o ficheiro completo em cache é analisado a pedido (não em massa) no modo MEASURED, com re-resolução na conclusão do download. A primeira reprodução/manual começa no fallback, as transições **AUTO** deixam de ficar neutras e um refresh de ganho diferido é aplicado após handoff/cancelamento do crossfade. Testes: 533 desktop + 52 servidor = 585. Validação em dispositivo/Android Auto pendente. Residuais: ganho em degraus (sem rampa), sem ganho de álbum nem tags ReplayGain mais amplas, sem limiter de true peak, deteção de carro AAOS/OEM limitada a packages e validação em dispositivo/Android Auto por fazer.
- **0.1.63:** Lote 1+2 — duplicados e equalizador personalizado. O tratamento de duplicados fica coerente: a dedup da aquisição corre contra um destino refrescado (e fontes completas quando a dedup cross-source está ativa) com um modelo forte/possível partilhado; as faixas fundidas ficam protegidas por tombstones; e **Rever duplicados** oferece uma fusão em massa com grupos fortes selecionados por omissão, grupos possíveis advisórios, detalhes por faixa, escolha do keeper, confirmação e snapshot JSON opcional. A fusão é atómica e preserva ano/género/art do melhor doador, favoritos, playlists, álbuns, downloads e progresso; faixas de perfil ficam de fora. A Biblioteca mostra um filtro **No dispositivo** com label em Todas as músicas e a ajuda da duração mínima do áudio fica visível inline. O equalizador ganha o modo **Personalizado** com oito bandas (60 Hz–8 kHz, ±12 dB) e preamp 0–−12 dB, aplicado em live no Android e no mpv, guardado localmente (não sincronizado). Testes: 496 desktop + 52 servidor = 548. Validação física em Android Auto/dispositivo pendente. Fora do âmbito: undo real/backup restaurável (tombstones permanentes), fingerprint de áudio para duplicados possíveis e perfis de EQ por superfície.
- **0.1.62:** correção do latch de agendamento/ganho do crossfade. O crossfade podia deixar de começar em todas as faixas seguintes até um force-stop: o `scheduleCrossfade` prendia `crossfadeStartKey` e voltava a sair sem agendar sempre que o atraso calculado era `<= 0`. O agendamento passa a usar `crossfadeStartDelayMs`, que devolve 0 dentro da janela e inicia um fade encurtado (`trueCrossfadeFadeMs`) em vez de saltar; a chave só é reivindicada depois da validação e é limpa em todos os abortos, para que um `onEvents` posterior tente de novo. Um ganho `NotReady` da faixa seguinte volta a ser pré-carregado quando não há lookup em curso, mantendo a regra CF-01 (nunca fazer fade sem alvo resolvido). O composto recupera um fade obsoleto/atrasado (`crossfadeMachineOverdue`), tem um ticker seguro a exceções (`tick`/`tickOnce`), pré-carrega o próximo após o handoff e `syncNormalAdvanceIndex` auto-repara um avanço normal perdido. O serviço tenta o build do composto duas vezes e regista as falhas; se ambas falharem usa um motor único nessa instância de serviço (residual: só um novo serviço/processo tenta de novo). Todos os regressos antecipados registam `schedule skip reason=...` em `MLibCrossfade`. Novo `CrossfadeSchedulingTest` (16 testes); total desktop 426 (410 + 16) + 52 de servidor = 478. Validação em dispositivo/Android Auto/DHU pendente.
- **0.1.61:** correção do bind legacy do Android Auto. O `onGetSession` do `PlaybackService` rejeitava o controlador sintético `LEGACY_CONTROLLER_VERSION` que o Media3 entrega no bind por `android.media.browse.MediaBrowserService`; o `onBind` devolvia `null` e o Android Auto ficava a girar sem abrir. O bind legacy passa a ser aceite e a autorização real continua em `onConnect`, com o package/UID reais; a política foi extraída para `ServiceAccess.kt` (`FULL`/`LIMITED`/`REJECT`) e coberta por `ServiceAccessTest` (13 testes). Mantém-se a allowlist de projeção/sistema, os controllers trusted fora dela ficam transport-only e os não confiáveis são rejeitados. Validação em head-unit/DHU físico pendente.
- **0.1.60:** normalização de loudness medida no Android (P1, ao nível da faixa). As Definições ganham os modos **Desligado / Tags ReplayGain / Loudness medida**, alvo **-16 LUFS** por omissão (opções -14/-16/-18/-23), teto de true peak **-1 dBTP** por omissão (opções -1/-2/-3/-4/-6), pré-amplificação e uma tarefa de **análise de loudness** local/offline. O medidor implementa LUFS integrado **EBU R128 / ITU-R BS.1770** com gating e true peak a 4x; o ganho é `min(alvo+preamp-LUFS, teto-truePeak)`, com **ganho positivo via `LoudnessEnhancer`** e **negativo pelo volume do motor**, e **fallback para tags ReplayGain**. A análise corre num serviço em foreground (progresso/cancelamento), **não altera ficheiros** e usa **cache schema 16** (`loudness_tracks`/`loudness_links`/`loudness_albums`). Formatos locais: MP3/FLAC/M4A/MP4/OGG Vorbis/Opus/WAV raw a 44,1/48 kHz, mono/estéreo/5.1. Durações de crossfade até 60 s mantêm-se. **Limitações honestas:** apenas ao nível da faixa (**sem ganho de álbum**), **sem limiter dinâmico** além do teto estático, **percurso medido apenas Android e só ficheiros locais** (sem ganho medido no desktop, sem análise remota/streaming) e **validação em dispositivo/Android Auto pendente**.
- **0.1.59:** crossfade no Android até 60 s. A lista de durações passa a **Desligado/2/4/6/8/12/15/20/30/45/60 s** e o diálogo das Definições passa a ter scroll para que todas as opções continuem utilizáveis em ecrãs pequenos. As sobreposições longas são encurtadas ao tempo restante da faixa e saltadas quando não há espaço. A normalização para o valor mais próximo mantém-se inalterada; **a normalização de loudness (P1) não está incluída** e continua a ser leitura opcional de tags ReplayGain locais em MP3/FLAC. A validação de áudio em dispositivo, incluindo Android Auto, continua pendente.
- **0.1.58:** correção P0 do contrato de ganho/timing do crossfade. A sobreposição só começa quando o alvo ReplayGain da faixa seguinte está resolvido; se não estiver dentro da janela, o timeout **salta a sobreposição** e usa o avanço normal, em vez de fazer fade sem ganho. O alvo do motor inativo é limpo sincronamente em cada mudança de next, o job de ganho atrasado é cancelado no handoff, o `applyReplayGain` deixa de reaplicar o ganho depois do handoff, um alvo em cache (incluindo “sem tags”) é aplicado sincronamente, e uma transição automática sem alvo resolvido aplica ganho neutro. O becoming-noisy é transferido para o motor de entrada, e `AudioEffects`/`MLibCrossfade` registam motor A/B, sessão, alvo e ganho aplicado. **A normalização de loudness (P1) não está incluída**: continua a ser leitura opcional de tags ReplayGain locais em MP3/FLAC, não normalização medida. Validação de áudio em dispositivo, loader lento, job atrasado, nível no handoff e becoming-noisy continuam pendentes.
- **0.1.57:** Centro de Metadados movido para as Definições. O chip **Metadados** é removido da linha de filtros da Biblioteca e as Definições ganham uma linha **Metadados** na área de saúde/dados da biblioteca, tanto no separador Definições como na folha. Abrir a linha fecha a folha e mostra o Centro de Metadados existente; **Voltar** regressa ao separador subjacente e, a partir do separador Definições, regressa às Definições. O motor de metadados, a tarefa em segundo plano e o fluxo consolidado num só botão não mudam. **Algumas faixas continuam sem correspondência no M2** e o **M3 fingerprint/AcoustID não está incluído**. Validação: 52 testes de servidor + 348 desktop e baseline Android em CI.
- **0.1.55:** fluxo consolidado do Metadata Center. **Preencher metadados em falta** passa a ser um único botão: o M1 local corre sempre primeiro (metadados da plataforma/MP4-M4A, tags e álbum ligado) e o M2 online procura depois apenas os campos que continuam em falta, com seleção explícita de fornecedores e aviso de privacidade; sem fornecedores selecionados a execução é apenas local, sem rede. Há progresso por etapas (local/online), ETA, cancelamento e um único preview/apply/undo. A mesma área ganha uma pequena edição em lote da lista filtrada para definir/limpar ano/género e proteger/desbloquear campos. A segurança mantém-se: só campos vazios e desbloqueados, `USER`/`LEGACY` protegidos e nenhuma correspondência abaixo do limiar é escrita. **M3 fingerprint/AcoustID não está incluído** — exige Chromaprint nativo e uma chave AcoustID. Validação: 342 testes desktop + 52 de servidor e baseline Android em CI.
- **0.1.54:** Metadata Center M2 mais rápido. Antes da rede, cada faixa usa `Platform.metadata(path)` (MP4/M4A incluídos), depois `MetadataTags` e o álbum ligado; os campos resolvidos localmente ficam `TAG` e não geram pedidos. As faixas são agrupadas pelo álbum ligado ou pelas tags locais de álbum/artista, com um lookup por álbum e recurso a faixas apenas para o que continuar em falta. Os grupos e as faixas correm em paralelo limitado (4 por omissão) e um limitador por fornecedor permite Deezer 3, iTunes 2 e MusicBrainz 1 pedido em curso, com inícios a 250/250/1100 ms; a cache não passa pelo limitador. A UI separa os preenchimentos `TAG`, avisa do limite de ~1 pedido/s do MusicBrainz e mostra decorrido, ETA e ritmo. A segurança mantém-se: só campos vazios e desbloqueados, `USER`/`LEGACY` protegidos, sem correspondências fracas, início explícito, preview/apply/undo e sem tarefa em segundo plano. Limites: MusicBrainz ~1 pedido/s, quotas iTunes/Deezer, ficheiros sem tags/álbum ainda por faixa e sem promessa de tempo fixo. Validação: 336 testes desktop + 52 de servidor e baseline Android em CI.
- **0.1.53:** Metadata Center M2. **Procurar metadados online** no Centro de Metadados com seleção explícita de iTunes, Deezer e MusicBrainz, aviso de privacidade e início manual (sem tarefa em segundo plano), progresso e cancelamento. A pesquisa é álbum-primeiro e recorre a faixas quando falta algo; usa confiança e rejeita correspondências abaixo do limiar, reportando ambíguas, sem correspondência e erros. Cache de 30 dias com limite de entradas e limites por fornecedor (250 ms iTunes/Deezer, 1,1 s MusicBrainz). Só preenche ano/género vazios e desbloqueados, com preview/apply/undo do M1; edições manuais e `LEGACY` ficam protegidas. O preenchimento local mantém-se; M3 (fingerprint/AcoustID, edição em lote e histórico mais ricos) continua pendente.
- **0.1.52:** Metadata Center M1. A Biblioteca ganha o chip **Metadados** com resumo e filtros (total, sem ano, sem género, bloqueadas, legado), pré-visualização, aplicação e desfazer de **Preencher metadados em falta** usando apenas tags locais (ID3/Vorbis) e o fallback do álbum; só são preenchidos campos vazios e desbloqueados. **Editar metadados** passa a existir em Música e Explorar (ano/género), com fonte e proteção, e uma edição manual fica `USER` e bloqueada por omissão. Schema 15 com `*_source`/`*_locked`, `metadata_jobs`/`metadata_changes`, backfill `LEGACY` e sync aditivo com locks monotónicos. M2 ficou para a 0.1.53.
- **0.1.51:** Smart Library Fase A+B. As faixas passam a guardar ano e género próprios (schema 14, índices e backfill a partir dos álbuns, com o álbum como fallback e sincronização por faixa); nova entrada **Explorar** na Biblioteca com árvore Décadas/Géneros/Artistas/Álbuns/Sem metadados, drill-down Década→Género→Artista→Álbum→Faixas, Tocar tudo/Aleatório por nível, breadcrumbs, grupos de desconhecidos e edição de ano/género por faixa ou pelo álbum. Faixas sem ano nem género após o fallback aparecem em “Sem metadados”. Fases C (coleções inteligentes) e D (Android Auto) continuam pendentes.
- **0.1.50:** deteção automática de atualizações e ganho no crossfade. As verificações automáticas passam a correr em cada abertura em foreground e a cada 15 min enquanto a UI está em foreground (sem agendamento em segundo plano), mantendo “Última verificação”, o backoff de falha e o `Retry-After`; uma versão nova gera snackbar uma vez por versão, além do banner, e as verificações manuais continuam a ignorar a janela local. A janela de sucesso de 15 min deixou de suprimir verificações. No crossfade, o ReplayGain da faixa de entrada é aplicado ao motor B antes da sobreposição e a reaplicação do `LoudnessEnhancer` no handoff é idempotente, removendo o dip de nível no fim da transição; logs `MLibCrossfade` registam próximo/início/handoff. A validação Android Auto/DHU continua pendente.
- **0.1.49:** crossfade consolidado. A duração (Desligado/2/4/6/8/12 s) é a única definição; o interruptor experimental `true_crossfade` e o fade-out/fade-in simples foram removidos. O Android usa sempre o player de dois motores (`CrossfadePlayer`) e, se o segundo motor não estiver pronto ou o composto falhar, a transição é normal (sem fade). O leitor completo mostra um chip compacto XF + “Crossfade · N s” em vez de barras A/B/timeline; o mini-player e a fila mantêm indicadores XF; a notificação e o Android Auto mantêm `Crossfade: A → B` e arte XF. As Definições mostram apenas a duração (anotada “Apenas Android” no desktop). A validação Android Auto/DHU continua pendente.
- **0.1.48:** verificação automática de atualizações a cada 15 min (em vez de 24 h), com “Última verificação” nas Definições e verificação imediata ao ativar o interruptor; as verificações manuais continuam a ignorar a janela e o `Retry-After` é respeitado. Visibilidade do crossfade Fase 1+2: cartão A/B com ganhos, linha temporal e etiquetas no leitor completo, badge no mini-player, marcadores de entrada/saída na fila, modo efetivo e pré-visualização do envelope nas Definições; subtítulo `Crossfade: A → B` / `Fade: ...` e arte gerada com badge `XF`/`FADE` na notificação e no Android Auto. O crossfade verdadeiro continua em beta, desligado por omissão, com recuo para o fade simples; o Android Auto precisa de validação com DHU/dispositivo.

## 0.1 Entregue em `main` depois da tag `v0.1.26` (histórico; entretanto publicado em versões posteriores)

- Revisão antes de escrever na biblioteca: `AcquisitionReview`, `commitReview(selectedIds)` e rejeição com remoção das mensagens encaminhadas.
- App lock opcional com o bloqueio do dispositivo (`Platform.supportsAppLock`, `app_lock`).
- Reparação global de faixas indisponíveis em Definições (branch `feat/library-repair`).
- Wave 8 (MVP): `Knowledge.album()` com MusicBrainz + Wikipédia, dialog “Sobre este álbum” com fonte, data, tipo e géneros.
- Wave 4: “Completar álbum” passou a mostrar a lista de faixas existentes e em falta (Deezer, fallback iTunes) e deixou de ficar aninhado no dialog de edição.
- Wave 4: capas personalizadas de álbum e playlist a partir do dispositivo, guardadas como data URI em `cover_url` (persistem e sincronizam); presets Unsplash substituídos por placeholder explícito; anel de completude no detalhe do álbum.
- Wave 8: cache em disco do conhecimento (TTL 30 dias, 300 entradas), licença por fonte, data de recolha e parsers com fixtures.
- Temas AMOLED e alto contraste, com validação de sync e testes.
- Android Auto completo para reprodução: Início, pesquisa por voz (biblioteca), notificações de todas as ramificações e capas personalizadas; aquisição continua fora do carro por política do Android Auto.
- Correções pós-0.1.29: recolha de playlists espera pela contagem anunciada (o silêncio de 9 s já não fecha 1 de 27), “Procurar no Telegram” abre o diálogo pré-preenchido sem pesquisar, confirmação de descarregar offline por artista e conhecimento na língua da app.
- Validação local: `:desktop:test` com **111 testes, 0 falhas**; `:app:compileDebugKotlin` e `:app:processDebugResources` verdes.

## 0.2 Progresso por wave — 21-11-2026

| Wave | Estado | Progresso | Notas |
|---|---|---:|---|
| Wave 0 — release/update | **Concluída** | 100% | v0.1.12 validada pelo owner; actualização in-app e reparação de playlist confirmadas. Screenshots antigas removidas para `screenshots/legacy/`; captura actual fica para a próxima passagem de documentação. |
| Wave 1 — aquisição fiável | **Concluída e testada** | 100% | Destino persistido, confirmação, pré-indexação, revalidação de fontes/perfis, dedup por destino, saúde e rótulo **Completar álbum**. Validação do owner em 21-11-2026. Simulação completa, latência e testes >2.000 passam para Wave 1.1. |
| Wave 2 — UI/navegação | **Fechada no âmbito atual** | 100% (âmbito) | 4 destinos (Início, Biblioteca, Procurar, Definições), Home com shelves, chips Faixas/Favoritos/Playlists/Álbuns/Artistas, página de artista com álbuns, faixas, fontes e “Sobre”, gestão de fontes em Definições, pesquisa local com hand-off e mini-player. Definições em ecrã completo, gradiente ambiente no player e superfícies sólidas. Falta apenas validação de acessibilidade e captura de screenshots em dispositivo. |
| Wave 3 — confiança/biblioteca | **Fechada no âmbito atual** | 100% | Saúde, reparação, merge de duplicados, exportação para ficheiro e pesquisa unificada. Limitações em Wave 3.1. |
| Wave 4 — álbuns/capas | **Fechada no âmbito atual** | 100% | Completar álbum com faixas existentes/em falta e anel de completude, enriquecimento, capas personalizadas de álbum e playlist a partir do dispositivo (persistem via `cover_url` e sincronizam), placeholder explícito. Gradiente/artwork grande e faixas ambíguas passam para Wave 4.1. |
| Wave 5 — setup/jobs | **Fechada no âmbito atual** | 100% | `/start` apenas no setup, canal de arquivo, jobs persistidos e re-pesquisa. Testes crash/restart e gestão de fontes passam para Wave 5.1. |
| Wave 6 — descoberta/poder | **Fechada no âmbito atual** | 100% (âmbito) | Sleep timer, Android Auto Offline/Recent/Artists, auto-download, enriquecimento, pesquisa unificada, app lock, exportação JSON, temas AMOLED/alto contraste e reparação de biblioteca. Widgets, scrobbling, smart playlists, voz, estatísticas e backup completo passam para Wave 6.1. |
| Wave 7 — plataformas | **Congelada** | 0% | Google TV adiada por decisão do owner (22-11-2026); tablet/TV/perfis e desktop continuam fora de âmbito. |
| Wave 8 — conhecimento musical | **Fechada no âmbito MVP** | 100% (MVP) | Álbum com MusicBrainz + Wikipédia, data, tipo, géneros, resumo, licença por fonte, link e data de recolha; cache em disco com TTL de 30 dias e limite de 300 entradas; parsers com fixtures. Páginas de artista, discografia, créditos e ETag passam para Wave 8.1. |

**Wave 0 encerrada em 21-11-2026:** o ciclo de release e actualização in-app está provado; a v0.1.13 é a próxima release de correcções e não reabre a Wave 0.

**Leitura rápida:** o produto já é utilizável para o ciclo principal (biblioteca + aquisição + update), mas a paridade de produto está sobretudo nas Waves 1, 3, 4 e 5. A Wave 2 é a maior alteração visual e deve entrar depois de fechar a confiabilidade da biblioteca.

## 1. Regras do roadmap

- Cada wave termina com **código, testes, documentação e evidência de release**.
- Nenhuma wave declara concluída uma feature sem teste automatizado e, quando aplicável, teste live.
- Alterações destrutivas exigem pré-visualização, confirmação e undo.
- Não se misturam refactors amplos com correcções de release.
- Android é a prioridade; desktop continua congelado e fail-closed.
- A publicação automática a partir de `main` foi usada até `v0.1.25` e fica **desativada por omissão**; o bump automático exige `MLIB_AUTO_RELEASE=true`. **Estado atual (RC2):** a publicação é manual e com gate (environment `release` com reviewers); um push de tag `v*`, por si só, não publica. O maintainer faz dispatch do workflow com uma tag existente; o job de build verifica os APKs e o job de publicação assina e publica. Se o build ou a publicação falhar antes de existir uma release, um job de limpeza guardado apaga a tag. Novas versões exigem concordância do owner.
- Cada release tem notas com: objectivo, alterações, limitações, testes e riscos.
- **Cada nova versão obriga a atualizar a documentação no mesmo ciclo:** `roadmap.md` (última release, tag/build, package/versionCode, hashes SHA-256 e conteúdo por versão); `docs/mlib/PERSISTENCE-AND-SYNC.md` quando o schema/migrações mudam; `docs/mlib/PRODUCT-UX-PROPOSAL.md` e/ou `docs/mlib/DECISIONS.md` quando o comportamento ou as decisões mudam. O ciclo só fecha depois do commit de documentação (tipicamente `docs: record X.Y.Z release and hashes`, após os assets existirem).

## 2. Waves

### Wave 0 — Publicar releases de avaliação e validar actualização

**Objectivo:** provar o ciclo release → download → instalação in-app.

**Dependências:** autenticação GitHub, secrets de assinatura e Telegram já existentes.

**Tarefas**

- [x] Commit das docs pendentes.
- [x] Push de `main`; baseline verde.
- [x] Release `v0.1.12` pública, non-draft e non-prerelease.
- [x] Confirmar APKs arm64/x86_64, `SHA256SUMS.txt` e fingerprint do assinante.
- [x] Instalar `v0.1.11`/`v0.1.12` e confirmar actualização in-app.
- [x] Confirmar a reparação da playlist na 0.1.12.
- [ ] Smoke test live de aquisição completa (movido para a aceitação da Wave 1).
- [x] Corrigir o texto hardcoded `"Estado: …"` em `AcquisitionSheet.kt` (branch `fix/playlist-repair`).
- [x] Remover screenshots antigas Spotygram/russo do caminho activo; legado em `docs/screenshots/legacy/` e captura actual pendente.

**Aceitação**

- A app instalada em `v0.1.11` detecta, descarrega e instala `v0.1.12` sem perder dados.
- A versão instalada fica `0.1.10` e os dados da biblioteca permanecem.
- Nenhum crash/ANR no fluxo de actualização.
- Relatório de execução anexado à release.

**Risco principal:** autenticação GitHub e credenciais de assinatura.

---

### Wave 1 — Aquisição fiável: destino, fontes e colecções grandes

**Objectivo:** garantir que adquirir duas vezes não cria duplicados e que o destino é explícito.

**Itens:** SRC-01, ACQ-04, parte de JOB-01.

**Tarefas — concluídas**

- [x] Selector de qualquer chat/canal com permissão de publicação.
- [x] Persistir destino por conta Telegram.
- [x] Indexar/refrescar o destino **antes** de comparar duplicados.
- [x] Fontes de dedup configuráveis (destino vs todas as fontes; multi-seleção arbitrária fica para Wave 1.1).
- [x] Estimativa/aviso antes de adquirir (contagem de opções e aviso de seleções grandes).
- [x] Fluxo de aquisição com estado visível e confirmação.
- [x] Confirmação explícita com destino e contagem antes de encaminhar (ACQ-05 parte 1).
- [x] Nunca usar o canal CloudSync como destino musical.

**Validação:** owner confirmou a Wave 1 em 21-11-2026. A aceitação funcional principal está fechada.

### Wave 1.1 — hardening não bloqueante

Estes itens deixam de bloquear a Wave 1 e passam para a próxima fase de robustez:

- [ ] Modo de simulação completa sem encaminhar (ACQ-05 parte 2).
- [ ] Instrumentação de latência e esperas adaptativas (ACQ-06).
- [ ] Multi-seleção arbitrária de fontes de dedup.
- [ ] Testes live >100 mensagens e limite de 2.000.

**Aceitação**

- A mesma faixa adquirida duas vezes para o mesmo destino não duplica.
- Destino não indexado não gera duplicados no primeiro job.
- Colecção >100 mensagens mantém ordem e não perde faixas silenciosamente.
- O utilizador consegue cancelar/retomar sem perder sucessos já encaminhados.

**Métrica:** taxa de duplicados pós-aquisição = 0 nos cenários de teste.

---

### Wave 2 — Fundação visual e navegação “MLib Signal”

**Objectivo:** simplificar a navegação e dar identidade visual consistente, sem mudar o modelo de dados.

**Itens:** UX-01 a UX-05; tokens de design; acessibilidade; performance.

**Tarefas**

- [x] Navegação principal com 4 destinos: Início, Procurar, Biblioteca, Definições.
- [x] Mini-player persistente com progresso, play/pause e next.
- [x] Início com “Continuar a ouvir”, recentes, favoritos, playlists e álbuns, com contagem de faixas em falta quando conhecida.
- [x] Biblioteca com chips `Faixas | Favoritos | Playlists | Álbuns | Artistas`; gestão de fontes em Definições (decisão do owner).
- [x] Definições em ecrã completo com back, alcançável pela barra, rail largo e cabeçalho.
- [x] Player full-screen com capa, gradiente ambiente da artwork, fila e controlos.
- [x] Tokens partilhados (`MlTokens`) e uso nas superfícies revistas.
- [x] Navegação e mini-player sem vidro forte: superfícies sólidas com contorno.
- [ ] Dynamic type, TalkBack, contraste e alvos ≥48 dp: verificação automática parcial; falta teste em dispositivo.
- [ ] Actualizar screenshots oficiais (requer captura em dispositivo).

**Aceitação**

- Todas as funções actuais continuam acessíveis após a mudança de navegação.
- Nenhuma regressão de playback, biblioteca ou aquisição.
- Testes de acessibilidade e performance em dispositivo médio.
- Screenshots e README alinhados com a UI real.

**Nota:** inspiração Spotify na informação e hábitos; sem copiar verde, marca ou layout pixel-perfect.

---

### Wave 3 — Confiança na biblioteca: pesquisa, duplicados e merge

**Objectivo:** o utilizador saber o que tem, o que está duplicado e o que pode fundir.

**Itens:** SRCH-01, LIB-01, DED-02, DUP-01, ALB-02.

**Tarefas**

- [ ] Pesquisa unificada: biblioteca + Telegram + bot, com filtros e histórico.
- [x] Resumo “Biblioteca saudável” em Definições (branch `feat/source-revalidate`); detalhe/duplicados ainda pendentes.
- [ ] Estúdio de duplicados: comparar, escolher keeper, fundir metadata, undo.
- [ ] Preservar favoritos, playlists, álbuns e caminho local válido.
- [ ] Sugestões de merge de álbuns com pré-visualização; nunca automático.
- [ ] Golden tests de merge track/album.
- [ ] Exportar relatório da biblioteca (JSON/CSV/M3U) e auditoria operacional (LIB-02).

**Aceitação**

- Nenhum merge apaga ficheiros ou relações sem confirmação.
- O utilizador consegue reverter a última operação de merge.
- Duplicados ambíguos não são fundidos automaticamente.
- Pesquisa unificada encontra resultados locais e remotos sem bloquear a UI.

---

### Wave 4 — Álbuns completos e capas

**Objectivo:** transformar “completar álbum” e capas em fluxos de produto.

**Itens:** ALB-03, ALB-01, COV-01, PL-03.

**Tarefas**

- [x] Página de álbum com anel de completude (“X de Y faixas · Z em falta”). Arte grande e gradiente em Wave 4.1.
- [x] “Completar álbum” com lista de faixas existentes e em falta. Faixas ambíguas em Wave 4.1.
- [x] Aprovação por faixa antes de escrever na biblioteca (revisão de aquisição com checkboxes).
- [x] Enriquecimento iTunes → Deezer com cache e timeouts.
- [x] Capas: imagem local do dispositivo (JPEG 512 px), URL e pesquisa online. Presets de primeira faixa em Wave 4.1.
- [x] Capas de playlist: imagem local, URL e pesquisa online.
- [x] Placeholder explícito em vez de Unsplash como capa real.
- [x] Persistência e sincronização das capas personalizadas (guardadas em `cover_url` como data URI e sincronizadas com a metadata).

### Wave 4.1 — refinamento visual

- [ ] Capa grande com gradiente no detalhe do álbum.
- [ ] Marcar faixas ambíguas (título igual, duração muito diferente).
- [ ] Presets de capa pela primeira faixa e por género, sem URLs externas fixas.

**Aceitação**

- Completar álbum mostra exactamente o que falta e não cria álbuns fictícios.
- Capas personalizadas sobrevivem a restart e sincronização.
- Enriquecimento não substitui metadata válida por placeholders.
- Edições diferentes não são fundidas.

---

### Wave 5 — Setup, jobs e gestão de fontes

**Objectivo:** primeira execução guiada e trabalhos recuperáveis.

**Itens:** SET-01, ONB-01, JOB-01, JOB-02.

**Tarefas**

- [x] Setup explícito do bot com `/start` apenas se não houver histórico; arquivo pessoal ainda pendente.
- [ ] Escolher/criar canal-arquivo privado, marcá-lo como fonte/destino.
- [ ] Manter CloudSync separado do arquivo musical.
- [ ] Estado persistido por opção/faixa, progresso e resultado.
- [ ] Retry apenas do que falta; não repetir opções concluídas.
- [ ] Cancelamento local e explicação do trabalho que continua no bot.
- [ ] Gestão de fontes: adicionar, desactivar, reindexar, remover.
- [ ] Testes de crash/restart antes/depois de forward.

**Aceitação**

- Um restart não repete faixas já importadas.
- Setup pode ser ignorado e refeito sem apagar dados.
- Fonte/canal pode ser reindexado com progresso visível.
- Nenhum job fica eternamente “em execução”.

---

### Wave 6 — Descoberta e funcionalidades de poder

**Objectivo:** tornar a biblioteca mais útil no dia-a-dia.

**Itens:** ART-01, FD-01 a FD-11.

**Tarefas — entregue no âmbito atual**

- [x] Android Auto: Início, todas as faixas, playlists, álbuns, artistas, favoritos, offline e recentes; pesquisa por voz do Assistente limitada à biblioteca; capas `data:`; testes do browse tree.
- [x] Auto-download de favoritos com limite de storage.
- [x] Exportação JSON da biblioteca.
- [x] Bloqueio com o dispositivo (app lock).
- [x] Sleep timer e velocidade de reprodução.
- [x] Temas alto contraste e AMOLED.
- [x] Pesquisa unificada local + bot.

**Wave 6.1 — restante do âmbito**

- [x] Páginas de artista com álbuns, faixas e fontes, tocar/aleatório/offline e “Sobre” com fonte na língua da app (Wikipédia PT com fallback EN; tipos do MusicBrainz traduzidos; géneros mantêm o texto original da comunidade).
- [ ] Retoma de fila/posição entre dispositivos via CloudSync.
- [ ] Widgets e quick settings.
- [ ] Import/export M3U, backup e restore completo.
- [ ] Fontes ocultas e modo privado.
- [ ] Scrobbling opcional (ListenBrainz/Last.fm).
- [ ] Pesquisa por voz e comandos.
- [ ] Smart playlists por regras.
- [ ] Partilha rica de álbum/playlist.
- [ ] Estatísticas pessoais opt-in.
- [x] Equalizador com presets e reset (0.1.46).
- [x] Crossfade verdadeiro com duração até 60 s (Android; 0.1.47–0.1.59).
- [ ] Gapless.
- [ ] Equalizador gráfico personalizado (barras por banda, curva guardada) — backlog — proposta em [`docs/mlib/AUDIO-QUALITY-PLAN.md`](docs/mlib/AUDIO-QUALITY-PLAN.md) §5 (Fase 1 MVP: 8 bandas + preamp).
- [ ] Perfis de equalizador separados para telemóvel/tablet vs Android Auto — backlog — depende do EQ personalizado e de deteção de superfície (§5.6).

**Aceitação**

- Cada feature é opt-in e não bloqueia o fluxo principal.
- Nenhum SDK de analytics obrigatório.
- Consumo de bateria/rede medido em smart downloads e scrobbling.
- Android Auto validado em head-unit ou emulador oficial.

---

### Wave 7 — Plataformas e consolidação

**Objectivo:** expandir apenas depois de Android estar estável.

**Itens:** TV, tablet/foldable, perfis, desktop (continua congelado).

**Tarefas**

- [ ] Layout two-pane para tablet/foldable.
- [ ] Android TV/Google TV: foco, D-pad, legibilidade.
- [ ] Perfis/família na mesma conta, com isolamento de biblioteca.
- [ ] Reavaliar desktop apenas quando houver chave MLib e updater migrado.
- [ ] Auditoria final de acessibilidade, performance e segurança.
- [ ] Documentação de suporte e limitações.

**Aceitação**

- Nenhuma plataforma é declarada suportada sem validação real.
- Desktop permanece desactivado/fail-closed até decisão explícita.
- Perfis não misturam dados nem sincronização.

### Wave 8 — Conhecimento musical (artista, álbum, faixa)

**Objectivo:** enriquecer a biblioteca com informação contextual **com fonte**, sem alterar tags locais nem inventar factos.

**Fontes propostas**

- **MusicBrainz** — identidade canónica (MBID), datas de formação/nascimento, lançamentos, relações e créditos. Dados CC0, limite ~1 pedido/s, User-Agent identificado.
- **Wikidata / Wikipédia** — biografia, história, origem, membros e contexto; texto com atribuição CC BY-SA e link para a fonte.
- **Deezer / iTunes** — datas, género e capas já usados; sem chaves novas.
- **Discogs / Last.fm** — apenas se forem aceites os termos e a gestão de chaves; não são necessários para o MVP.

**Dados e regras**

- Tabelas locais `artist_metadata` e `album_metadata` com MBID, resumo, língua, datas, origem, membros, géneros, fontes, licença, `fetched_at` e ETag.
- Cache com TTL e revalidação; funcionamento offline com o último resumo válido.
- Matching por MBID/ISRC; fuzzy apenas para sugerir, nunca para substituir automaticamente.
- Nunca sobrescrever título/artista/ano locais sem confirmação.
- Curiosidades/“trivia” apenas quando existir uma secção/fonte verificável; sem texto gerado por IA apresentado como facto.
- Imagens só com licença compatível e atribuição; nunca incorporar imagens sem licença.

**UI**

- Página de artista: imagem licenciada, resumo, origem, datas, géneros, discografia e link “Ler mais na fonte”.
- Álbum: data de lançamento, editora, género, créditos e contexto com fonte.
- Faixa: compositor/letrista quando disponível.
- Badge “Informação de MusicBrainz/Wikipédia” e data da última atualização.
- Fallback claro quando não há enriquecimento.

**Privacidade e limites**

- Pedidos a APIs públicas sem dados de conta; divulgar que o nome do artista/álbum é enviado.
- Respeitar rate limits, backoff e cache; sem chamadas em segundo plano agressivas.
- Não enviar chaves privadas no APK; evitar Last.fm/Discogs se exigirem segredo embutido.

**Fases**

1. **8.1** — MusicBrainz: identidade, datas, lançamentos e créditos. (MVP de data/tipo/géneros entregue)
2. **8.2** — Wikipédia/Wikidata: resumo e contexto com atribuição. (MVP de resumo + link entregue)
3. **8.3** — páginas de artista e discografia.
4. **8.4** — fontes opcionais (Last.fm/Discogs), só com termos/keys definidos.

### Wave 8.1 — restante do âmbito

- [ ] Página de artista: resumo, origem, datas, géneros e discografia.
- [ ] Créditos de faixa (compositor/letrista) quando disponíveis.
- [ ] Cache com ETag/revalidação condicional e badge de “desactualizado”.
- [ ] Cobertura de testes live com limites de pedidos documentados.

**Âmbito MVP entregue:** “Sobre este álbum” com data de lançamento, tipo, géneros, resumo, fonte com licença, link e data de recolha; cache em disco com TTL de 30 dias e 300 entradas; parsers de MusicBrainz e Wikipédia com fixtures; nenhuma tag local é alterada.

**Aceitação**

- Nenhuma tag local é alterada automaticamente.
- Toda a informação tem fonte, licença e data de recolha.
- Cache offline e fallback funcionam.
- Parser e matching têm fixtures; chamadas live têm limites e erros tratados.
- A UI distingue claramente “dados locais” de “dados externos”.

**Prioridade:** P2/P3, depois das Waves 4 e 6. Não bloqueia releases atuais.
## 3. Backlog completo por wave

| ID | Item | Wave | Prioridade | Depende de |
|---|---|---|---|---|
| REL-01 | Publicar 0.1.10 e testar update in-app | 0 | P0 | auth GitHub |
| UI-00 | Corrigir “Estado:” hardcoded e screenshots | 0 | P0 | — |
| LIVE-01 | Aceitação live T01–T20 | 0/6 | P0 | 0.1.10 |
| SRC-01 | Destino, fontes e indexação antes da dedup | 1 | P1 | — |
| ACQ-04 | Paginação >100 e limite 2.000 | 1 | P1 | — |
| ACQ-05 | Confirmação feita; simulação/arm completa pendente | 1 | P1 | SRC-01 |
| ACQ-06 | Latência e cliques adaptativos | 1 | P2 | ACQ-01 |
| LIB-02 | Auditoria e exportação operacional | 3 | P2 | LIB-01 |
| UX-06 | Fluxo de aquisição em passos e estimativa | 1 | P1 | SRC-01 |
| UX-01 | Navegação 4 destinos | 2 | P1 | — |
| UX-02 | Design tokens “MLib Signal” | 2 | P1 | — |
| UX-03 | Início com shelves | 2 | P1 | UX-01 |
| UX-04 | Biblioteca com filtros | 2 | P1 | UX-01 |
| UX-05 | Player e mini-player | 2 | P1 | UX-01 |
| SRCH-01 | Pesquisa unificada | 3 | P1 | UX-01 |
| LIB-01 | Biblioteca saudável | 3 | P1 | UX-04 |
| DED-02 | Merge de metadata de faixas | 3 | P1 | — |
| DUP-01 | Revisão de duplicados | 3 | P1 | DED-02 |
| ALB-02 | Sugestões de merge de álbuns | 3 | P2 | LIB-01 |
| ALB-03 | Completar álbum com pré-visualização | 4 | P1 | SRC-01 |
| ALB-01 | Enriquecimento de álbuns | 4 | P2 | ALB-03 |
| COV-01 | Gestor de capas de álbum | 4 | P2 | — |
| PL-03 | Gestor de capas de playlist | 4 | P2 | — |
| SET-01 | Setup do bot/arquivo | 5 | P2 | — |
| ONB-01 | Onboarding e confirmação `/start` | 5 | P2 | SET-01 |
| JOB-01 | Estado por opção e retry | 5 | P1 | SRC-01 |
| JOB-02 | Retoma robusta a crash/restart | 5 | P1 | JOB-01 |
| ART-01 | Páginas de artista | 6 | P2 | ALB-01 |
| FD-01 | Smart downloads | 6 | P2 | LIB-01 |
| FD-02 | Retoma de fila entre dispositivos | 6 | P2 | CloudSync |
| FD-03 | Widgets/quick settings | 6 | P2 | UX-05 |
| FD-04 | Android Auto melhorado | 6 | P2 | UX-05 |
| FD-05 | Import/export/backup | 6 | P2 | LIB-01 |
| FD-06 | Bloqueio biométrico/privacidade | 6 | P2 | — |
| FD-07 | Scrobbling opcional | 6 | P3 | — |
| FD-08 | Sleep timer/speed/equalizador | 6 | P3 | UX-05 |
| FD-09 | Voz/comandos | 6 | P3 | SRCH-01 |
| FD-10 | Smart playlists | 6 | P3 | LIB-01 |
| FD-11 | Partilha/estatísticas/temas | 6 | P3 | UX-02 |
| FD-12 | Tablet/foldable | 7 | P3 | UX-01 |
| FD-13 | Android TV | 7 | P3 | UX-05 |
| FD-14 | Perfis/família | 7 | P3 | LIB-01 |

## 4. Cross-cutting (todas as waves)

- **Testes:** unit/golden para regras; integração SQLite/CloudSync; UI tests; live Telegram.
- **Segurança:** sem segredos em logs; permissões mínimas; updates verificados; capas/imports com limites.
- **Privacidade:** sem analytics SDK; scrobbling/estatísticas opt-in; fontes ocultas.
- **Acessibilidade:** TalkBack, contraste, dynamic type, foco, alvos.
- **Performance:** startup, jank, memória, bateria, tamanho APK.
- **Documentação:** cada wave e cada nova versão actualiza README, roadmap (versão/tag/build/pacotes/hashes/conteúdo), persistência/schema, UX/decisões e limitações.
- **Release:** versão, tag, APKs, checksums, fingerprint, notas, migração e **commit de documentação obrigatório**.

## 5. Ordem de execução recomendada

1. **Wave 0** — desbloquear auth, publicar 0.1.10, testar update.
2. **Wave 1** — destino/indexação e colecções grandes.
3. **Wave 2** — navegação e base visual.
4. **Wave 3** — pesquisa, saúde e merge.
5. **Wave 4** — completar álbum e capas.
6. **Wave 5** — setup e jobs.
7. **Wave 6** — descoberta e poder.
8. **Wave 7** — plataformas.
9. **Wave 8** — conhecimento musical com fontes abertas.

## 6. Critérios globais de conclusão

Uma wave só está concluída quando:

- tarefas e critérios de aceitação estão marcados com evidência;
- testes automatizados passam no CI;
- teste live aplicável foi executado e registado;
- documentação e screenshots estão actualizados;
- release notes indicam limitações;
- não há regressões conhecidas de dados, playback, sync ou update.

## 7. Riscos

| Risco | Impacto | Mitigação |
|---|---|---|
| Auth GitHub | Bloqueia release | PAT/credential manager; validar antes do push |
| Assinatura | Update rejeitado | Fingerprint pin e teste de update |
| Bot/FloodWait | Aquisição falha | Backoff, retry, estado parcial, live tests |
| Merge/dedup | Perda de dados | Pré-visualização, undo, golden tests |
| Blur/glass | Jank | Limitar a nav/player; medir |
| Scope creep | Atraso | Waves pequenas e critérios |
| Desktop | Distracção | Congelado até decisão explícita |
| MCat Player inacessível | Paridade desactualizada | Reauditar quando houver acesso; baseline `a41cf5c` |

## 7.1 Pedidos futuros

Ideias registadas, por amadurecer; não estão comprometidas em nenhuma versão.

### FR-01 — Mixes automáticos (“Feito para si”, “Mix do artista A”)

**Data:** 22-11-2026. **Estado:** ideia em maturação; não implementar sem revisão.

**Objectivo:** gerar mixes virtuais a partir da biblioteca, no estilo “Made for you”, sem alterar ficheiros nem tags.

**MVP sem histórico (regras):**
- Mix do artista: ≥8 faixas tocáveis e ≥2 álbuns; 25–30 faixas proporcionais aos álbuns (máx. 2–3 por álbum), favoritas primeiro e deep cuts.
- Essenciais do artista: 1–2 faixas por álbum + favoritas.
- Mais como A: artistas relacionados por género/época/partilha, com diversidade.
- Novidades, favoritos escondidos e “Feito para si” em cold start (favoritos + recentes + álbuns variados).

**Fase com sinais locais:** `play_count`, `last_played`, `skip_count` por faixa, guardados só no dispositivo; alimentam redescobertas, anti-repetição (48 h) e “Feito para si” diário com seed determinístico.

**Decisões em aberto:** onde vivem os mixes (virtuais vs playlist materializada); regras de diversidade; limiares por artista; explicabilidade do cartão; opt-out por tipo; se o histórico pode ou não entrar no CloudSync (recomendação: nunca).
### FR-12 — CloudSync completo, sem segredos

**Data:** 23-11-2026. **Estado:** requisito registado; corrige lacunas do sync atual.

**Problema corrigido no diagnóstico:** as favoritas **já sincronizam** através de registos `favorite/{id}`. O que faltava era a **capa de faixa** (`art`), ausente do descritor. Caminhos locais e estado offline não devem viajar.

**Incluir no sync:**
- `art` (capa de faixa) com validação `http`/`https`/`data:image` e limite de tamanho.
- Manter as favoritas via `favorite/{id}` (já existente).
- Manter o que já existe: origens, descritores base, playlists (nome/descrição/capa/ordem/membros), álbuns (metadados/capa/ordem), definições da whitelist.

**Excluir sempre (segredos e estado local):**
- `api_id`/`api_hash`, sessões TDLib, chaves de base de dados, passwords, tokens de convite, TOTP.
- Caminhos locais (`path`), estado de download/offline, `available`, ficheiros importados.

**Requisitos técnicos:**
- **Estado atual:** `LibrarySync.FORMAT` = 6 e o parser aceita pacotes 1–6; o descritor de faixa já inclui `art`. O requisito original registado era `FORMAT` 5 → 6 com leitura retrocompatível de pacotes antigos.
- Validação estrita dos novos campos no protocolo.
- Testes: ida-e-volta de favoritas e capas; payload nunca contém segredos nem caminhos.
- Merge por último escritor por campo, como no resto do sync.

**Aceitação:** dois dispositivos convergem favoritas e capas de faixa; pacotes antigos continuam a ser lidos; inspeção do payload confirma ausência de segredos; servidor restaura favoritas/capas no onboarding.

## 8. Próxima acção

> **Estado (11-12-2026):** a 0.1.66 é a última release pública (run `48799760201`), com o Rádio (Lote 5a) e a retomada automática no Android Auto; a 0.1.67 está preparada localmente (não publicada) com o redesign da rádio, o For You do Android Auto e a fiabilidade global da rádio. A publicação foi manual e o passo bloqueante continua a ser a **validação em dispositivo e Android Auto/DHU** (checklist em [`docs/mlib/DEVICE-VALIDATION.md`](docs/mlib/DEVICE-VALIDATION.md)).

Backlog de áudio por fechar (não atribuído a versão):

1. ganho de álbum;
2. limiter dinâmico;
3. gapless;
4. equalizador gráfico personalizado (ver AUDIO-QUALITY-PLAN.md §5; Fase 1 MVP);
5. perfis de equalizador por superfície (telemóvel/tablet vs Android Auto) (§5.6; fase posterior);
6. ganho medido no desktop.

> As instruções de execução abaixo são **históricas** e mantêm-se apenas para rastreabilidade.
>
> ~~1. commit das docs pendentes; 2. push; 3. acompanhar baseline; 4. confirmar `v0.1.12`; 5. executar Wave 0 e só depois iniciar Wave 1.~~

## 9. Waves 9–11 — acabamento profissional

Registadas por pedido do owner a **22-11-2026**. Não estão atribuídas a nenhuma versão; entram quando acordado.

### Wave 9 — Sincronização transparente

Objectivo: o utilizador sabe sempre o que está sincronizado e resolve conflitos sem medo.

- [ ] Indicador no cabeçalho: “Sincronizado há X” / “N alterações por enviar”.
- [ ] Ecrã “Estado da sincronização”: último envio/receção por dispositivo, o que mudou, tamanho e hora.
- [ ] Conflitos com pré-visualização e três opções: manter esta, manter a outra, manter ambas.
- [ ] “Sincronizar agora” e “Repetir envio” para itens falhados.
- [ ] Explicitar o que nunca sincroniza: histórico de reprodução, diagnósticos e cache.
- [ ] Mensagens de falha accionáveis (sem ligação, sessão expirada, etc.).

**Aceitação:** nenhum conflito é resolvido silenciosamente; qualquer falha tem motivo e próximo passo.

### Wave 10 — Reprodução de nível produto

Objectivo: controlo e continuidade ao nível das apps comerciais.

- [x] Secção “Qualidade de reprodução” — entregue: crossfade com duração até 60 s (Android, 0.1.47–0.1.59), normalização de volume ReplayGain (0.1.46) e loudness medida track-level no Android (0.1.60), equalizador com presets e reset (0.1.46).
- [ ] Em falta na “Qualidade de reprodução”: gapless e equalizador gráfico personalizado (ver AUDIO-GAPS).
- [ ] Sleep timer com fade-out e “terminar faixa atual”.
- [ ] Fila editável: tocar a seguir, reordenar, remover, tudo com Desfazer.
- [ ] Continuidade: “Continuar de onde parou?”, comportamento ao desligar Bluetooth e foco de áudio.
- [ ] Controlos consistentes em notificação, lockscreen e Android Auto.

**Aceitação:** toggles persistem, têm valores por defeito seguros e nenhuma alteração de som acontece sem indicação visível.

### Wave 11 — Primeira impressão e acessibilidade

Objectivo: a app parecer madura desde a instalação e ser usável por todos.

- [ ] Onboarding curto: Telegram, destino, fontes e importação, com “Saltar”.
- [ ] Estados vazios com ações (Adquirir, Importar) e carregamento com skeletons.
- [ ] Erros com motivo, ação recomendada e “Tentar novamente”.
- [ ] Pesquisa nas Definições e microcopy PT-PT consistente.
- [ ] Auditoria TalkBack, dynamic type, contraste nos quatro temas, alvos ≥48 dp.
- [ ] Haptics leves, animações curtas e ícones coerentes.

**Aceitação:** nenhum ecrã fica sem saída; critérios de acessibilidade verificados em dispositivo.
## 10. Future release — candidatas

Registadas a **22-11-2026**, por amadurecer. Não estão atribuídas a versão nem avaliadas em esforço.

| ID | Ideia | Valor | Notas |
|---|---|---|---|
| FR-02 | **Dedup e upgrade por fingerprint de áudio** | Alto | Chromaprint local; agrupar gravações reais, escolher a melhor cópia, substituir com undo. Não depende de títulos. |
| FR-03 | **Detetive de edições** | Alto | Fingerprint + MusicBrainz para identificar a edição exata e listar o que falta; complementa “Completar álbum”. |
| FR-04 | **Sala de escuta LAN / handoff por QR** | Médio-alto | Reprodução sincronizada entre dispositivos na mesma rede, sem servidor; transferir fila e posição por QR. |
| FR-05 | **Letras sincronizadas offline** | Médio | Fonte aberta (ex. LRCLIB), cache local, salto por linha e atribuição. |
| FR-06 | **Wrapped local** | Médio | Retrospectiva anual gerada no dispositivo, imagem partilhável, sem servidor. |
| FR-07 | **Watchlist de lançamentos** | Médio | Seguir artistas via MusicBrainz e avisar de releases; apenas informa. |
| FR-08 | **Curador de biblioteca** | Médio | Relatório acionável: duplicados, capas em falta, offline desaparecido, álbuns incompletos, metadata em falta. |
| FR-09 | **Blind A/B de qualidade** | Baixo | Comparar cópias às cegas para decidir upgrades. |
| FR-10 | **Prateleira por cor/humor** | Baixo | Paleta da capa + tags de humor manuais. |
| FR-11 | **MLib Server + web UI (perfis independentes)** | Alto | Servidor caseiro para iPhones: um perfil por adulto, conta Telegram própria, biblioteca e consumo de bot isolados; streaming por Range e PWA. Proposta em `docs/mlib/SERVER-PROPOSAL.md`. |
| FR-12 | **CloudSync completo (sem segredos)** | Alto | Sincronizar favoritas, capas de faixa e restantes dados de curadoria; excluir sempre segredos (sessões, chaves, passwords, TOTP). |

**Excluído por princípio:** recomendação por collaborative filtering ou upload de hábitos; separação de vocais/stems; integrações com serviços de streaming.

