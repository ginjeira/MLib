package app.spotygram

data class ChangelogEntry(
    val version: String,
    val english: String,
    val portuguese: String,
)

object Changelog {
    val entries =
        listOf(
            ChangelogEntry(
                version = "0.1.64",
                english = "Per-surface equalizer and streaming normalization. The equalizer now has separate DEVICE and Android Auto profiles, selected automatically when a car-host media controller connects (and shown in the EQ dialog with a Phone/tablet vs Android Auto selector); the car profile inherits the device profile until customized and is stored locally. Loudness normalization now works for streamed tracks: gain is resolved by Telegram fileKey even without a completed local path, a non-positive fallback keeps playback defined and lets crossfade proceed, and the complete cached file is analyzed on demand (not bulk) in MEASURED mode, with re-resolution on download completion. First/manual playback starts at the fallback, AUTO transitions no longer stay neutral, and a deferred gain refresh is applied after a crossfade handoff/cancel. Tests: 533 desktop. Residuals: gain changes are stepped (no ramp), album gain and wider ReplayGain tags are not implemented, there is no true-peak limiter, AAOS/OEM car detection is package-limited, and device/Android Auto validation remains pending.",
                portuguese = "Equalizador por superfície e normalização de streaming. O equalizador passa a ter perfis separados DEVICE e Android Auto, selecionados automaticamente quando um controlador de media de carro (car-host) se liga (e mostrados no diálogo do EQ com um seletor Telemóvel/tablet vs Android Auto); o perfil de carro herda o perfil do dispositivo até ser personalizado e fica guardado localmente. A normalização de loudness passa a funcionar para faixas em streaming: o ganho é resolvido pelo fileKey do Telegram mesmo sem um caminho local concluído, um fallback não positivo mantém a reprodução definida e permite que o crossfade prossiga, e o ficheiro completo em cache é analisado a pedido (não em massa) no modo MEASURED, com nova resolução na conclusão do download. A primeira reprodução/manual começa no fallback, as transições AUTO deixam de ficar neutras, e um refresh de ganho diferido é aplicado após um handoff/cancelamento de crossfade. Testes: 533 desktop. Residuais: as mudanças de ganho são em degraus (sem rampa), o ganho de álbum e tags ReplayGain mais amplas não estão implementados, não há limiter de true peak, a deteção de carro AAOS/OEM está limitada a packages, e a validação em dispositivo/Android Auto continua pendente.",
            ),
            ChangelogEntry(
                version = "0.1.63",
                english = "Duplicates and custom equalizer. Duplicate handling is now coherent: acquisition dedup runs against a refreshed destination (and complete sources when cross-source is enabled) using a shared strong/possible model; merged chat tracks are protected by tombstones; and Review duplicates offers a bulk merge with strong groups selected by default, advisory possible groups, per-track details, keeper choice, a confirmation, and an optional JSON snapshot. The merge is atomic and preserves year/genre/art metadata from the best-ranked donor, favourites, playlists, albums, downloads and progress; profile-derived tracks are excluded. The Library now shows a labeled On-device filter in All songs, and the minimum-audio-duration help is visible inline. The equalizer gains a Custom mode with eight bands (60 Hz–8 kHz, ±12 dB) and a 0–−12 dB preamp, applied live on Android and mpv, stored locally (not synced). Tests: 496 desktop. Physical Android Auto/device validation remains pending. Not included: true undo/restorable backup (permanent tombstones), audio fingerprint for possible duplicates, and per-surface EQ profiles.",
                portuguese = "Duplicados e equalizador personalizado. O tratamento de duplicados passou a ser coerente: a dedup da aquisição corre contra um destino refrescado (e fontes completas quando a dedup cross-source está ativa) com um modelo forte/possível partilhado; faixas fundidas ficam protegidas por tombstones; e ‘Rever duplicados’ oferece uma fusão em massa com grupos fortes selecionados por omissão, grupos possíveis advisórios, detalhes por faixa, escolha do keeper, confirmação e snapshot JSON opcional. A fusão é atómica e preserva ano/género/art do melhor doador, favoritos, playlists, álbuns, downloads e progresso; faixas de perfil ficam de fora. A Biblioteca passa a mostrar um filtro ‘No dispositivo’ com label em Todas as músicas, e a ajuda da duração mínima do áudio fica visível inline. O equalizador ganha o modo Personalizado com oito bandas (60 Hz–8 kHz, ±12 dB) e preamp 0–−12 dB, aplicado em live no Android e mpv, guardado localmente (não sincronizado). Testes: 496 desktop. A validação física em Android Auto/dispositivo continua pendente. Fora do âmbito: undo real/backup restaurável (tombstones permanentes), fingerprint de áudio para duplicados possíveis e perfis de EQ por superfície.",
            ),
            ChangelogEntry(
                version = "0.1.62",
                english = "Crossfade scheduling fix. A crossfade could stop starting for all following tracks until a force-stop: the scheduler latched the start key and kept returning without scheduling anything once the computed delay was at or below zero. Scheduling now uses a start delay that keeps a shortened fade inside the fade window instead of skipping, claims the start key only after validation, and clears it on every abort so a later onEvents can retry. An unresolved next-track gain is retried when no lookup is in flight, while the CF-01 rule still never fades without a resolved target. The composite recovers a stale/overdue fade, makes its ticker exception-safe so a failure resets instead of wedging, preloads the next item after handoff, and self-repairs a missed normal advance in the logical timeline. The service retries the composite build once and logs clearly; if both attempts fail it still falls back to a single engine for that service instance, so a new service/process is needed to retry. Every schedule early return now logs schedule skip reason=... on MLibCrossfade. New CrossfadeSchedulingTest (16 tests). Device/Android Auto/DHU audio validation remains pending.",
                portuguese = "Correção do agendamento do crossfade. O crossfade podia deixar de começar em todas as faixas seguintes até um force-stop: o agendador prendia a chave de início e continuava a regressar sem agendar nada quando o atraso calculado era igual ou inferior a zero. O agendamento passa a usar um atraso de início que mantém um fade encurtado dentro da janela de fade em vez de saltar, reivindica a chave de início só depois da validação e limpa-a em todos os abortos, para que um onEvents posterior possa tentar de novo. Um ganho da faixa seguinte por resolver é retentado quando não há lookup em curso, mantendo-se a regra CF-01 (nunca fazer fade sem alvo resolvido). O composto recupera um fade obsoleto/atrasado, torna o ticker seguro a exceções para que uma falha reinicie em vez de ficar preso, pré-carrega o item seguinte após o handoff e auto-repara um avanço normal perdido na linha lógica. O serviço tenta construir o composto duas vezes e regista as falhas com clareza; se ambas as tentativas falharem continua a recuar para um motor único nessa instância de serviço, pelo que é necessário um novo serviço/processo para tentar de novo. Todos os regressos antecipados do agendamento passam a registar schedule skip reason=... em MLibCrossfade. Novo CrossfadeSchedulingTest (16 testes). A validação de áudio em dispositivo/Android Auto/DHU continua pendente.",
            ),
            ChangelogEntry(
                version = "0.1.61",
                english = "Android Auto fix. MLib's exported media library service rejected the synthetic legacy controller that Media3 uses while binding the legacy android.media.browse.MediaBrowserService action, so Android Auto could bind, spin indefinitely and never open. The legacy bind is now accepted and authorization stays in onConnect, where Media3 supplies the real package and UID: Android Auto (com.google.android.projection.gearhead) and the existing projection/system allowlist get full library access, other trusted controllers stay transport-only and untrusted apps are rejected. The controller policy is extracted into a shared helper with regression tests (ServiceAccessTest). Physical head-unit/DHU validation remains pending, and hosts that are only trusted but outside the allowlist (some Automotive OS/OEM units) remain transport-only.",
                portuguese = "Correção do Android Auto. O serviço exportado de biblioteca de MLib rejeitava o controlador legacy sintético que o Media3 usa ao ligar a ação android.media.browse.MediaBrowserService, pelo que o Android Auto conseguia ligar-se, ficava a girar indefinidamente e nunca abria. O bind legacy passa a ser aceite e a autorização mantém-se em onConnect, onde o Media3 fornece o package e o UID reais: o Android Auto (com.google.android.projection.gearhead) e a allowlist de projeção/sistema existente recebem acesso total à biblioteca, os restantes controladores trusted ficam limitados a transporte e as apps não confiáveis são rejeitadas. A política de controladores foi extraída para um helper partilhado com testes de regressão (ServiceAccessTest). A validação em head-unit/DHU físico continua pendente, e os hosts apenas trusted fora da allowlist (algumas unidades Automotive OS/OEM) continuam limitados a transporte.",
            ),
            ChangelogEntry(
                version = "0.1.60",
                english = "Measured loudness normalization on Android. Settings now offers Off / ReplayGain tags / Measured loudness. Measured loudness analyzes local offline files with EBU R128 / ITU-R BS.1770 integrated LUFS and a 4x true-peak meter, with a default target of -16 LUFS (-14/-16/-18/-23 options), a true-peak ceiling default of -1 dBTP (-1/-2/-3/-4/-6 options) and a preamp. Positive gain is applied with LoudnessEnhancer and negative gain through the engine volume; a missing measurement falls back to ReplayGain tags. Analysis runs in a background foreground-service job over local/offline files with progress and cancel, never modifies the media file, and stores results in cache schema 16. Supported local formats are MP3, FLAC, M4A, MP4, OGG Vorbis, Opus and raw WAV at 44.1/48 kHz with mono, stereo or 5.1. Crossfade durations up to 60 s remain. This is track-level only: there is no album gain, no dynamic limiter beyond the static true-peak ceiling, the measured path is Android-only and covers local files only, and device/Android Auto validation is still pending.",
                portuguese = "Normalização de loudness medida no Android. As Definições passam a oferecer Desligado / Tags ReplayGain / Loudness medida. A loudness medida analisa ficheiros locais/offline com LUFS integrado EBU R128 / ITU-R BS.1770 e um medidor de true peak a 4x, com alvo por omissão de -16 LUFS (opções -14/-16/-18/-23), teto de true peak por omissão de -1 dBTP (opções -1/-2/-3/-4/-6) e pré-amplificação. O ganho positivo é aplicado com LoudnessEnhancer e o ganho negativo pelo volume do motor; uma medição em falta recua para as tags ReplayGain. A análise corre numa tarefa em segundo plano (serviço em foreground) sobre ficheiros locais/offline, com progresso e cancelamento, nunca modifica o ficheiro de media e guarda os resultados em cache com o schema 16. Os formatos locais suportados são MP3, FLAC, M4A, MP4, OGG Vorbis, Opus e WAV não comprimido, a 44,1/48 kHz com mono, estéreo ou 5.1. As durações do crossfade até 60 s mantêm-se. Isto é apenas ao nível da faixa: não há ganho de álbum, não há limiter dinâmico além do teto estático de true peak, o percurso medido é apenas Android e cobre apenas ficheiros locais, e a validação em dispositivo/Android Auto continua pendente.",
            ),
            ChangelogEntry(
                version = "0.1.59",
                english = "Crossfade now offers Off/2/4/6/8/12/15/20/30/45/60 s on Android. The Settings duration dialog scrolls so every option stays reachable on small screens. Long overlaps are shortened to the remaining track time and skipped when there is no room. The nearest-value normalization policy is unchanged, and loudness normalization (P1) is still not included: what exists is optional local ReplayGain tags for MP3/FLAC, not measured loudness normalization. Device audio validation, including Android Auto, remains pending.",
                portuguese = "O crossfade passa a oferecer Desligado/2/4/6/8/12/15/20/30/45/60 s no Android. O diálogo de duração das Definições passa a ter scroll para que todas as opções continuem acessíveis em ecrãs pequenos. As sobreposições longas são encurtadas para o tempo restante da faixa e saltadas quando não há espaço. A política de normalização para o valor mais próximo mantém-se, e a normalização de loudness (P1) continua a não estar incluída: o que existe é a leitura opcional de tags ReplayGain locais em MP3/FLAC, não normalização medida de loudness. A validação de áudio em dispositivo, incluindo Android Auto, continua pendente.",
            ),
            ChangelogEntry(
                version = "0.1.58",
                english = "Crossfade gain contract fix. The true crossfade now starts an overlap only when the next track's ReplayGain target is already resolved, so the incoming track never begins at the previous track's level and changes later. If the target does not resolve in time, the timeout skips the overlap and uses the normal advance instead of fading without gain. The inactive engine's stale target is cleared as soon as the next track changes, a late gain lookup is cancelled at handoff so it cannot be applied to the wrong engine afterward, and the handoff no longer re-applies ReplayGain to the already audible track. A cached target — including a resolved \"no ReplayGain tags\" result — is applied synchronously, and an automatic transition without a resolved target applies neutral gain. Headphone-unplug (becoming-noisy) handling is transferred to the incoming engine, and the crossfade/audio-effects logs now record engine A/B, audio session, target and applied gain. Loudness normalization (P1) is not included: what exists is still optional local ReplayGain tags for MP3/FLAC, not measured loudness normalization. Device audio validation, including Android Auto, remains pending.",
                portuguese = "Correção P0 do contrato de ganho do crossfade. O crossfade verdadeiro só inicia a sobreposição quando o alvo ReplayGain da faixa seguinte já está resolvido, pelo que a faixa de entrada nunca começa ao nível da anterior para mudar depois. Se o alvo não ficar pronto a tempo, o timeout salta a sobreposição e usa o avanço normal, em vez de fazer fade sem ganho. O alvo antigo do motor inativo é limpo assim que a faixa seguinte muda, o job de ganho atrasado é cancelado no handoff para não ser aplicado ao motor errado, e o handoff deixa de reaplicar ReplayGain à faixa já audível. Um alvo em cache — incluindo um resultado resolvido de \"sem tags ReplayGain\" — é aplicado sincronamente, e uma transição automática sem alvo resolvido aplica ganho neutro. O tratamento de desligar os auscultadores (becoming-noisy) passa a ser transferido para o motor de entrada, e os logs do crossfade/efeitos de áudio passam a registar motor A/B, sessão de áudio, alvo e ganho aplicado. A normalização de loudness (P1) não está incluída: o que existe continua a ser leitura opcional de tags ReplayGain locais em MP3/FLAC, não normalização medida de loudness. A validação de áudio em dispositivo, incluindo Android Auto, continua pendente.",
            ),
            ChangelogEntry(
                version = "0.1.57",
                english = "The Metadata Center now lives in Settings. The Metadados chip is removed from the Library filter row, and Settings gains a Metadados row in the library health/data area, available in both the Settings tab and the settings sheet. Opening it closes the sheet and shows the existing Metadata Center; Back returns to the underlying tab, and from the Settings tab it returns to Settings. The metadata engine, background job and one-button fill are unchanged. Some tracks still remain unmatched by the online M2 lookup, and M3 fingerprint/AcoustID is still not included.",
                portuguese = "O Centro de Metadados passa para as Definições. O chip Metadados é removido da linha de filtros da Biblioteca, e as Definições ganham uma linha Metadados na área de saúde/dados da biblioteca, disponível tanto no separador Definições como na folha de definições. Ao abri-la, a folha fecha e mostra o Centro de Metadados existente; Voltar regressa ao separador subjacente e, a partir do separador Definições, regressa às Definições. O motor de metadados, a tarefa em segundo plano e o preenchimento num só botão mantêm-se inalterados. Algumas faixas continuam sem correspondência na pesquisa online do M2, e o M3 fingerprint/AcoustID continua a não estar incluído.",
            ),
            ChangelogEntry(
                version = "0.1.56",
                english = "Background metadata fill. On Android, \"Fill missing metadata\" now runs in a foreground service (dataSync) with a progress/cancel notification and a completion notification, so you can leave the screen or minimise the app and keep using it; returning shows the job Running or Ready. The finished preview is persisted in filesDir/metadata-pending.json and is applied only through an explicit Apply or Discard action — there is no auto-apply. On desktop the job runs in-process in the app scope and shows a completion notice. POST_NOTIFICATIONS is requested on Android 13+; denying it does not block the job. Safety is unchanged: only empty, unlocked fields are written, USER and LEGACY values stay protected, and there are no silent writes. M3 fingerprint/AcoustID is still not included.",
                portuguese = "Preenchimento de metadados em segundo plano. No Android, \"Preencher metadados em falta\" passa a correr num serviço em foreground (dataSync) com notificação de progresso/cancelar e notificação de conclusão, pelo que podes sair do ecrã ou minimizar a app e continuar a usá-la; ao voltar, a tarefa aparece como Running ou Ready. A pré-visualização pronta fica persistida em filesDir/metadata-pending.json e só é aplicada com uma ação explícita Aplicar ou Descartar — não há aplicação automática. No desktop a tarefa corre em processo no âmbito da app e mostra um aviso de conclusão. POST_NOTIFICATIONS é pedido no Android 13+; recusar não bloqueia a tarefa. A segurança mantém-se: só são escritos campos vazios e desbloqueados, os valores USER e LEGACY ficam protegidos e não há escritas silenciosas. O M3 fingerprint/AcoustID continua a não estar incluído.",
            ),
            ChangelogEntry(
                version = "0.1.55",
                english = "One consolidated metadata fill. \"Fill missing metadata\" now runs the local M1 stage first — platform metadata (including MP4/M4A), file tags and the linked album — and then the online M2 stage only for the fields that are still missing. The wizard lets you choose iTunes, Deezer and MusicBrainz and shows a privacy notice; with no provider selected the run is local-only and makes no network request. Progress shows the local and online stages with elapsed time, ETA and cancel, and there is a single preview, apply and undo for the whole run. The Metadata Center also gains a small bulk edit for the current filtered list: set or clear year and genre, and protect or unprotect fields, previewing the affected tracks first. Safety is unchanged: only empty, unlocked fields are written, USER and LEGACY values stay protected, and no match below the confidence threshold is written. M3 fingerprint/AcoustID is not included in this release: it still requires native Chromaprint and an AcoustID key.",
                portuguese = "Preenchimento de metadados consolidado num só botão. \"Preencher metadados em falta\" passa a executar primeiro a etapa local do M1 — metadados da plataforma (incluindo MP4/M4A), tags do ficheiro e álbum ligado — e só depois a etapa online do M2 para os campos que continuam em falta. O wizard permite escolher iTunes, Deezer e MusicBrainz e mostra um aviso de privacidade; sem fornecedores selecionados a execução é apenas local e não faz pedidos de rede. O progresso mostra as etapas local e online com tempo decorrido, ETA e cancelamento, e há uma única pré-visualização, aplicação e desfazer para toda a execução. O Centro de Metadados ganha também uma pequena edição em lote da lista filtrada atual: definir ou limpar ano e género, e proteger ou desbloquear campos, com pré-visualização das faixas afetadas. A segurança mantém-se: só são escritos campos vazios e desbloqueados, os valores USER e LEGACY ficam protegidos e nenhuma correspondência abaixo do limiar de confiança é escrita. O M3 fingerprint/AcoustID não está incluído nesta versão: continua a exigir Chromaprint nativo e uma chave AcoustID.",
            ),
            ChangelogEntry(
                version = "0.1.54",
                english = "Faster metadata lookup. The Metadata Center now resolves local data first: it reads platform metadata (including MP4/M4A) before the legacy tag parser and the linked album, fills local TAG fields without network, and groups tracks by linked album or local album/artist tags so each album is looked up once. Album groups and remaining per-track lookups run with bounded concurrency (default 4), while a per-provider limiter allows Deezer 3, iTunes 2 and MusicBrainz 1 in-flight request and spaces starts by 250/250/1100 ms; cache hits bypass throttling. The UI reports local TAG fills separately, notes MusicBrainz's ~1 request/s limit, and shows elapsed time, ETA and rate. Safety is unchanged: only empty, unlocked fields are written, manual and LEGACY values stay protected, ambiguous or weak matches are never written, and every online run needs an explicit start with preview, apply and undo; there is no background job. Limits: MusicBrainz remains about 1 request/s, iTunes and Deezer have quotas, files without tags or albums still need per-track lookup, and no fixed completion time is promised.",
                portuguese = "Pesquisa de metadados mais rápida. O Centro de Metadados passa a resolver primeiro os dados locais: lê os metadados da plataforma (incluindo MP4/M4A) antes do parser de tags legado e do álbum ligado, preenche campos TAG sem rede e agrupa as faixas pelo álbum ligado ou pelas tags locais de álbum/artista, para consultar cada álbum uma só vez. Os grupos de álbuns e as restantes consultas por faixa correm com concorrência limitada (4 por omissão), enquanto um limitador por fornecedor permite 3 pedidos em curso no Deezer, 2 no iTunes e 1 no MusicBrainz e espaça os inícios em 250/250/1100 ms; os acertos de cache não passam pelo limitador. A UI mostra os preenchimentos TAG locais em separado, indica o limite de ~1 pedido/s do MusicBrainz e apresenta tempo decorrido, ETA e ritmo. A segurança mantém-se: só são escritos campos vazios e desbloqueados, edições manuais e valores LEGACY ficam protegidos, correspondências ambíguas ou fracas nunca são escritas, e cada pesquisa online exige início explícito com pré-visualização, aplicação e desfazer; não há tarefa em segundo plano. Limites: o MusicBrainz continua a ~1 pedido/s, o iTunes e o Deezer têm quotas, ficheiros sem tags ou álbum continuam a exigir consulta por faixa, e não é prometido um tempo fixo.",
            ),
            ChangelogEntry(
                version = "0.1.53",
                english = "Online metadata. The Metadata Center gains \"Search online metadata\" with explicit iTunes, Deezer and MusicBrainz selection, a privacy notice, progress and cancel. It matches albums first and falls back to individual tracks, using confidence scoring to reject ambiguous or weak matches; results are cached and each provider is rate-limited. A preview reports per-provider fills, ambiguous and no-match tracks, and errors before apply or undo. Only empty, unlocked fields are written, so manual edits and LEGACY values stay protected, and no match below the confidence threshold is written. The local M1 fill remains; M3 (fingerprint/AcoustID, richer batch editing and history) is still pending.",
                portuguese = "Metadados online. O Centro de Metadados ganha \"Procurar metadados online\" com seleção explícita de iTunes, Deezer e MusicBrainz, aviso de privacidade, progresso e cancelamento. A pesquisa começa pelo álbum e recorre depois às faixas individuais, usando confiança para rejeitar correspondências ambíguas ou fracas; os resultados ficam em cache e cada fornecedor tem limite de pedidos. A pré-visualização mostra preenchimentos por fornecedor, faixas ambíguas e sem correspondência, e erros antes de aplicar ou desfazer. Só são escritos campos vazios e desbloqueados, pelo que edições manuais e valores LEGACY ficam protegidos, e nenhuma correspondência abaixo do limite de confiança é escrita. O preenchimento local do M1 mantém-se; o M3 (fingerprint/AcoustID, edição em lote e histórico mais ricos) continua pendente.",
            ),
            ChangelogEntry(
                version = "0.1.52",
                english = "Metadata Center. The Library gains a Metadata chip with counts and filters (total, missing year, missing genre, locked, legacy), plus preview, apply and undo for \"Fill missing metadata\". It fills only empty, unlocked year and genre fields using local file tags (ID3/Vorbis) and then the linked album as a fallback; existing values, manual edits and locked fields are never overwritten. \"Edit metadata\" is now available from Music track actions and Explorar, showing each field's source and protection; manual edits are marked USER and locked by default and can be unlocked explicitly. Schema 15 adds per-field provenance and locks, metadata job/change history, and a LEGACY backfill, synchronized additively with monotonic locks. This M1 is local-only: MusicBrainz, iTunes and Deezer lookup is M2 and is not included.",
                portuguese = "Centro de Metadados. A Biblioteca ganha um chip Metadados com contagens e filtros (total, sem ano, sem género, bloqueadas, legado), além de pré-visualização, aplicação e desfazer de \"Preencher metadados em falta\". São preenchidos apenas ano e género vazios e desbloqueados, a partir das tags locais (ID3/Vorbis) e, depois, do álbum ligado; valores existentes, edições manuais e campos bloqueados nunca são substituídos. \"Editar metadados\" passa a estar disponível nas ações de faixa em Música e em Explorar, mostrando a origem e a proteção de cada campo; edições manuais ficam USER e bloqueadas por omissão, podendo ser desbloqueadas explicitamente. O schema 15 acrescenta proveniência e locks por campo, histórico de jobs/alterações e backfill LEGACY, sincronizado de forma aditiva com locks monotónicos. Este M1 é local: a consulta a MusicBrainz, iTunes e Deezer é M2 e não está incluída.",
            ),
            ChangelogEntry(
                version = "0.1.51",
                english = "Smart Library. Tracks now carry their own year and genre, with album metadata used as a fallback and the values synchronized across devices. A new Explorar entry in the Library opens a browse tree (Décadas, Géneros, Artistas, Álbuns, Sem metadados) with drill-down from decade to genre to artist to album to tracks, Play all and Shuffle at every level, breadcrumbs, and explicit unknown buckets. Year and genre can be edited per track, or through the album metadata. Tracks that still have neither a year nor a genre after the album fallback appear under \"Sem metadados\". Smart collections (Phase C) and Android Auto browsing (Phase D) remain to be implemented.",
                portuguese = "Smart Library. As faixas passam a ter ano e género próprios, com os metadados do álbum como alternativa e os valores sincronizados entre dispositivos. Uma nova entrada Explorar na Biblioteca abre uma árvore de navegação (Décadas, Géneros, Artistas, Álbuns, Sem metadados) com drill-down de década para género, artista, álbum e faixas, Tocar tudo e Aleatório em cada nível, breadcrumbs e grupos explícitos de desconhecidos. O ano e o género podem ser editados por faixa, ou através dos metadados do álbum. As faixas sem ano nem género após o recurso ao álbum aparecem em \"Sem metadados\". As coleções inteligentes (Fase C) e a navegação no Android Auto (Fase D) continuam por implementar.",
            ),
            ChangelogEntry(
                version = "0.1.50",
                english = "Automatic update checks now run every time the app comes to the foreground and every 15 minutes while it is open, with no background scheduling. When a newer release is found, the app shows a snackbar once per version in addition to the existing banner, and Settings keeps showing when it last checked. The previous 15-minute success window no longer suppresses a check, while manual checks and GitHub's Retry-After are unchanged. From 0.1.49 the next release should now be detected; if the installed version is already the latest, no update is expected. Crossfade now applies the incoming track's ReplayGain to the second engine before the overlap starts, and the LoudnessEnhancer is no longer re-applied or re-enabled at handoff, fixing the level dip at the end of the transition. Android Auto/DHU validation remains pending.",
                portuguese = "As verificações automáticas de atualizações passam a correr sempre que a app entra em foreground e a cada 15 minutos enquanto está aberta, sem agendamento em segundo plano. Quando é encontrada uma versão mais recente, a app mostra um snackbar uma vez por versão, além do banner existente, e as Definições continuam a mostrar a última verificação. A antiga janela de sucesso de 15 minutos deixa de suprimir uma verificação; as verificações manuais e o Retry-After do GitHub mantêm-se. A partir da 0.1.49, a versão seguinte passa a ser detetada; se a versão instalada já for a mais recente, não é esperada nenhuma atualização. O crossfade passa a aplicar o ReplayGain da faixa de entrada ao segundo motor antes de a sobreposição começar, e o LoudnessEnhancer deixa de ser reaplicado ou reativado no handoff, corrigindo o dip de nível no fim da transição. A validação Android Auto/DHU continua pendente.",
            ),
            ChangelogEntry(
                version = "0.1.49",
                english = "Crossfade is consolidated. The duration (Off/2/4/6/8/12 s) is now the only setting: the \"True crossfade\" switch and the simple fade-out/fade-in were removed. Android always uses the two-engine overlapping player; a duration of Off disables the overlap, and if the second engine is not ready the normal transition is used instead of a fade. If the composite cannot start, playback continues on a single engine with no fade. The full player now shows a compact XF badge with \"Crossfade · N s\" (and the outgoing/incoming titles) instead of A/B bars and a timeline; Settings shows the duration only, annotated \"Android only\" on desktop. Notification and Android Auto keep the \"Crossfade: A → B\" subtitle and XF artwork. Android Auto/DHU validation remains pending.",
                portuguese = "O crossfade fica consolidado. A duração (Desligado/2/4/6/8/12 s) passa a ser a única definição: o interruptor \"Crossfade verdadeiro\" e o fade-out/fade-in simples foram removidos. O Android usa sempre o player de dois motores com sobreposição; Desligado desativa a sobreposição, e se o segundo motor não estiver pronto é usada a transição normal em vez de um fade. Se o composto não arrancar, a reprodução continua num motor único sem fade. O leitor completo mostra agora um badge XF compacto com \"Crossfade · N s\" (e os títulos de saída/entrada) em vez de barras A/B e timeline; as Definições mostram apenas a duração, anotada \"Apenas Android\" no desktop. A notificação e o Android Auto mantêm o subtítulo \"Crossfade: A → B\" e a arte XF. A validação Android Auto/DHU continua pendente.",
            ),
            ChangelogEntry(
                version = "0.1.48",
                english = "Automatic update checks now run at most every 15 minutes instead of every 24 hours, Settings shows when the app last checked for updates, and turning automatic checks on forces an immediate check. Manual checks still bypass the local window; GitHub's Retry-After is respected. Crossfade is now visible: the full player shows A/B levels, timeline and labels, the mini-player shows a badge, queue rows mark incoming/outgoing tracks, and Settings shows the effective mode plus an envelope preview; the notification and Android Auto show a \"Crossfade: A → B\" / \"Fade: ...\" subtitle and generated XF/FADE artwork. True crossfade remains an off-by-default beta and falls back to the simple fade; Android Auto still needs DHU/device validation.",
                portuguese = "As verificações automáticas de atualizações passam a correr no máximo a cada 15 minutos em vez de a cada 24 horas, as Definições mostram quando foi a última verificação e ativar as verificações automáticas força uma verificação imediata. As verificações manuais continuam a ignorar a janela local; o Retry-After do GitHub é respeitado. O crossfade passa a ser visível: o leitor completo mostra níveis A/B, linha temporal e etiquetas, o mini-player mostra um badge, a fila marca as faixas de entrada/saída e as Definições mostram o modo efetivo e uma pré-visualização do envelope; a notificação e o Android Auto mostram um subtítulo \"Crossfade: A → B\" / \"Fade: ...\" e arte gerada com badge XF/FADE. O crossfade verdadeiro continua em beta, desligado por omissão, com recuo para o fade simples; o Android Auto ainda precisa de validação com DHU/dispositivo.",
            ),
            ChangelogEntry(
                version = "0.1.47",
                english = "True (overlapping) crossfade is now available in beta. It reuses the existing crossfade duration setting (Off/2/4/6/8/12 s): overlap only happens when both that duration is non-zero and the new \"True crossfade\" switch is enabled under Settings → Playback quality. Two playback engines then preload the next track, overlap it with the current one and hand off at the end, instead of the simple fade-out/fade-in. The switch is off by default and must be enabled per device; the service reads it at startup, so a service restart may be required after turning it on. If the second engine is unavailable, playback falls back to the simple fade. This feature still needs device audio validation.",
                portuguese = "O crossfade verdadeiro (com sobreposição) fica disponível em beta. Reutiliza a definição de duração do crossfade existente (Desligado/2/4/6/8/12 s): a sobreposição só acontece quando essa duração é diferente de zero e o novo interruptor \"Crossfade verdadeiro\" está ativado em Definições → Qualidade de reprodução. Dois motores de reprodução pré-carregam então a faixa seguinte, sobrepõem-na à atual e fazem o handoff no fim, em vez do simples fade-out/fade-in. O interruptor está desligado por omissão e tem de ser ativado por dispositivo; o serviço lê-o no arranque, pelo que pode ser necessário reiniciar o serviço depois de o ligar. Se o segundo motor não estiver disponível, a reprodução recua para o fade simples. Esta funcionalidade ainda precisa de validação de áudio em dispositivo.",
            ),
            ChangelogEntry(
                version = "0.1.46",
                english = "Settings, artist details and the playback queue no longer hide their last rows behind the now-playing bar. A playback-quality section adds an equalizer with Off/Flat/Rock/Pop/Jazz/Bass/Vocal presets and reset, volume normalization from ReplayGain tags (MP3/FLAC, with peak limiting and preamp), and a fade transition for automatic tracks (Off/2/4/6/8/12 s). The fade is a fade-out/fade-in, not an overlapping crossfade yet.",
                portuguese = "Definições, detalhe de artista e fila de reprodução deixam de esconder as últimas linhas atrás da barra do now-playing. Uma secção de qualidade de reprodução acrescenta um equalizador com presets Desligado/Plano/Rock/Pop/Jazz/Graves/Voz e reposição, normalização de volume a partir de etiquetas ReplayGain (MP3/FLAC, com limitação por pico e pré-amplificação) e uma transição com fade para faixas automáticas (Desligado/2/4/6/8/12 s). O fade é fade-out/fade-in, ainda não um crossfade sobreposto.",
            ),
            ChangelogEntry(
                version = "0.1.45",
                english = "The Settings tab is no longer hidden behind the now-playing bar, and the artist detail page reserves the dock inset instead of a fixed margin. The playback queue sheet also gains bottom padding so its last rows clear the gesture area.",
                portuguese = "O separador Definições deixa de ficar escondido atrás da barra do now-playing, e a página de detalhe do artista reserva o inset do dock em vez de uma margem fixa. A folha da fila de reprodução ganha também padding inferior para que as últimas linhas não fiquem na área de gestos.",
            ),
            ChangelogEntry(
                version = "0.1.44",
                english = "Home no longer shows duplicate recordings in \"Recently added\" when hide-duplicates is enabled. Playlist tiles no longer repeat the playlist name and now show the cover or the first track's artwork. This release also fixes Android build and lint errors and a desktop dependency checksum check.",
                portuguese = "O Início deixa de mostrar gravações duplicadas em \"Adicionadas recentemente\" quando a opção de ocultar duplicados está ativa. Os mosaicos de playlists deixam de repetir o nome da playlist e passam a mostrar a capa ou a arte da primeira faixa. Esta versão corrige ainda erros de compilação e lint do Android e uma verificação de checksum das dependências do desktop.",
            ),
            ChangelogEntry(
                version = "0.1.42",
                english = "Playlists can now be sorted by creation date and last update, and the playlist list can be put in a custom order with drag-and-drop reordering. Track lists can also be sorted by album. Playlist dates are stored with a new database migration.",
                portuguese = "As playlists podem agora ser ordenadas por data de criação e última alteração, e a lista de playlists pode ser colocada numa ordem personalizada com reordenação por arrastar. As listas de faixas também podem ser ordenadas por álbum. As datas das playlists ficam guardadas numa nova migração de base de dados.",
            ),
            ChangelogEntry(
                version = "0.1.41",
                english = "Music acquisition now keeps running when the acquisition sheet is closed or loses focus, instead of getting stuck mid-process. A prominent progress card replaces the selection area while acquiring, and closing the sheet shows a notice that the work continues in the background.",
                portuguese = "A obtenção de música continua a correr quando o painel é fechado ou perde o foco, em vez de ficar presa a meio do processo. Um cartão de progresso destacado substitui a zona de escolha durante a obtenção, e ao fechar o painel aparece um aviso de que o trabalho continua em segundo plano.",
            ),
            ChangelogEntry(
                version = "0.1.40",
                english = "Every library tab can now be sorted. Tap the sort button to order songs, favourites, playlists, albums, artists and sources by field and direction; the choice is remembered per tab. Custom playlist and artist order is preserved, and sorting never changes the saved order.",
                portuguese = "Todos os separadores da biblioteca podem agora ser ordenados. Toca no botão de ordenação para ordenar músicas, favoritas, playlists, álbuns, artistas e origens por campo e direção; a escolha fica memorizada por separador. A ordem personalizada das playlists e dos artistas é preservada e a ordenação nunca altera a ordem guardada.",
            ),
            ChangelogEntry(
                version = "0.1.39",
                english =
                    "Android Auto: tapping a playlist, album, artist or other collection now opens its contents instead of starting playback. Collections remain playable through their media id, so play-all and shuffle actions keep working.",
                portuguese =
                    "Android Auto: tocar numa playlist, álbum, artista ou outra coleção passa a abrir o conteúdo em vez de iniciar a reprodução. As coleções continuam tocáveis pelo respetivo ID, pelo que as ações de tocar tudo/shuffle continuam a funcionar.",
            ),
            ChangelogEntry(
                version = "0.1.38",
                english =
                    "Covers loaded from http/https now work again: the Coil OkHttp network fetcher is included. Local cover files now also appear in album listings, and a failed playlist cover falls back to the track mosaic instead of staying blank.",
                portuguese =
                    "As capas carregadas por http/https voltam a funcionar: o fetcher de rede OkHttp do Coil passa a estar incluído. As capas em ficheiros locais também passam a aparecer nas listagens de álbuns, e uma capa de playlist que falhe mostra o mosaico das faixas em vez de ficar vazia.",
            ),
            ChangelogEntry(
                version = "0.1.37",
                english =
                    "CloudSync no longer clears album or playlist members when only their metadata changes, and a startup repair restores memberships already lost from the sync history. Playlist covers now load local artwork correctly and fall back to a genre image instead of an empty placeholder.",
                portuguese =
                    "O CloudSync deixa de apagar os membros de álbuns e playlists quando só os metadados mudam, e uma reparação no arranque restaura associações já perdidas a partir do histórico de sync. As capas de playlists passam a carregar arte local corretamente e usam uma imagem de género como alternativa em vez de um espaço vazio.",
            ),
            ChangelogEntry(
                version = "0.1.36",
                english =
                    "Music acquisition no longer mistakes a year in the title (such as 2024) for a track count, recognises more bot completion messages, and shows sending progress while forwarding the received tracks. Cancelling now also stops the forwarding loop.",
                portuguese =
                    "A aquisição de música deixa de confundir um ano no título (como 2024) com a contagem de faixas, reconhece mais mensagens de conclusão do bot e mostra o progresso de envio enquanto encaminha as faixas recebidas. Cancelar também interrompe o encaminhamento.",
            ),
            ChangelogEntry(
                version = "0.1.35",
                english =
                    "The Home, album and artist lists no longer hide their last row behind the now-playing bar. Android Auto shows artwork for albums, playlists and artists even when the cover is a local file, falling back to a track image.",
                portuguese =
                    "As listas de Início, álbuns e artistas deixam de esconder a última linha atrás do mini-player. O Android Auto passa a mostrar capas de álbuns, playlists e artistas mesmo quando a imagem é um ficheiro local, recorrendo à arte de uma faixa como alternativa.",
            ),
            ChangelogEntry(
                version = "0.1.34",
                english =
                    "Repairing CloudSync now really starts a new private channel and ignores the old one, so a re-created recovery key no longer gets stuck verifying packets encrypted with the previous key. A key mismatch is reported explicitly. The local library is never changed.",
                portuguese =
                    "Reparar o CloudSync passa a criar realmente um canal privado novo e a ignorar o antigo, pelo que uma chave de recuperação recriada deixa de ficar presa a verificar pacotes cifrados com a chave anterior. Uma chave errada passa a ser indicada explicitamente. A biblioteca local nunca é alterada.",
            ),
            ChangelogEntry(
                version = "0.1.33",
                english =
                    "Android Auto now shows play and previous/next controls for playlists, albums, artists, favourites, offline, recent and all tracks. Selecting a track also keeps the browsed list as the queue, so previous/next and continuous playback work in the car.",
                portuguese =
                    "O Android Auto passa a mostrar play e anterior/seguinte em playlists, álbuns, artistas, favoritas, offline, recentes e todas as faixas. Ao escolher uma faixa, a lista que está a ser vista passa a ser a fila, pelo que anterior/seguinte e a reprodução contínua funcionam no carro.",
            ),
            ChangelogEntry(
                version = "0.1.32",
                english =
                    "Android Auto now starts playback when a track is selected instead of clearing the queue. The car and the phone keep using the same queue and player, so playback state and history stay in sync.",
                portuguese =
                    "O Android Auto passa a iniciar a reprodução quando uma faixa é escolhida, em vez de limpar a fila. O carro e o telemóvel continuam a usar a mesma fila e o mesmo player, mantendo o estado e o histórico sincronizados.",
            ),
            ChangelogEntry(
                version = "0.1.31",
                english =
                    "CloudSync now carries track covers between devices; favourites already travelled. Secrets such as sessions, API hashes, passwords and TOTP are never included, and the new sync format still reads older packets.",
                portuguese =
                    "O CloudSync passa a transportar as capas de faixa entre dispositivos; as favoritas já viajavam. Segredos como sessões, hashes de API, passwords e TOTP nunca são incluídos, e o novo formato continua a ler pacotes antigos.",
            ),
            ChangelogEntry(
                version = "0.1.30",
                english =
                    "Fixed playlist acquisition stopping after a short pause, which could open the review with one track of a 27-track playlist. Cancelling a search no longer shows an error, and an acquisition can now be cancelled from the progress block, sending /cancel to the bot to stop its download. The artist page fits all actions, its information follows the app language, search opens the acquisition dialog prefilled instead of searching immediately, and offline downloads ask for confirmation.",
                portuguese =
                    "Corrigida a obtenção de playlists que parava após uma pausa curta e podia abrir a revisão com uma faixa de 27. Cancelar uma pesquisa já não mostra erro, e uma obtenção pode agora ser cancelada no bloco de progresso, enviando /cancel ao bot para parar o download. A página de artista comporta todas as ações, a informação segue a língua da app, a pesquisa abre o diálogo de aquisição pré-preenchido em vez de pesquisar logo, e os downloads offline pedem confirmação.",
            ),
            ChangelogEntry(
                version = "0.1.29",
                english =
                    "New navigation with Home, Library, Search and Settings. Home gathers what you were listening to, recent tracks, favourites, playlists and albums, marking the albums whose missing tracks are already known. Artist pages group the library and show albums, tracks, sources and information from MusicBrainz and Wikipedia. Source management moved to Settings, and the player now has an artwork gradient with solid surfaces on the bar and mini-player.",
                portuguese =
                    "Nova navegação com Início, Biblioteca, Procurar e Definições. O Início reúne o que estavas a ouvir, faixas recentes, favoritos, playlists e álbuns, marcando os álbuns cujas faixas em falta já são conhecidas. As páginas de artista agrupam a biblioteca e mostram álbuns, faixas, fontes e informação do MusicBrainz e da Wikipédia. A gestão de fontes passou para Definições, e o player tem agora um gradiente da arte com superfícies sólidas na barra e no mini-player.",
            ),
            ChangelogEntry(
                version = "0.1.28",
                english =
                    "Android Auto now has a Home screen with recent, favourites, offline and playlists, and the assistant can play anything already in the library by voice. Covers picked on the phone also appear in the car. Acquisition stays on the phone because Android Auto only allows browsing and playback.",
                portuguese =
                    "O Android Auto tem agora um Início com recentes, favoritos, offline e playlists, e o Assistente consegue tocar por voz o que já está na biblioteca. As capas escolhidas no telemóvel também aparecem no carro. A aquisição fica no telemóvel porque o Android Auto só permite navegação e reprodução.",
            ),
            ChangelogEntry(
                version = "0.1.27",
                english =
                    "Completing an album now opens the dialog and lists the tracks you already have and the ones missing, with a completion bar. Acquired tracks can be reviewed before they are written to the library. MLib can be locked with the device screen lock. Album details show sourced information from MusicBrainz and Wikipedia. Album and playlist covers can be picked from the device, and AMOLED and high-contrast themes were added.",
                portuguese =
                    "Completar um álbum abre agora o diálogo e lista as faixas que já tens e as que faltam, com uma barra de completude. As faixas adquiridas podem ser revistas antes de entrarem na biblioteca. O MLib pode ser bloqueado com o bloqueio do dispositivo. O detalhe do álbum mostra informação com fonte do MusicBrainz e da Wikipédia. As capas de álbum e playlist podem ser escolhidas do dispositivo, e foram adicionados temas AMOLED e de alto contraste.",
            ),
            ChangelogEntry(
                version = "0.1.26",
                english =
                    "Completing an album now closes the album detail, opens the acquisition screen immediately and keeps the correct album context. The version label now opens a natural-language changelog. Automatic releases were disabled after this point.",
                portuguese =
                    "Completar um álbum fecha agora o detalhe, abre imediatamente o ecrã de aquisição e mantém o contexto correto do álbum. A etiqueta da versão abre um changelog em linguagem natural. As releases automáticas foram desativadas a partir daqui.",
            ),
            ChangelogEntry(
                version = "0.1.25",
                english =
                    "Telegram connection failures now offer Reconnect and stop waiting after ten seconds. The album completion action still needs a separate fix.",
                portuguese =
                    "As falhas de ligação ao Telegram passam a oferecer Reconectar e deixam de esperar após dez segundos. A ação de completar álbum ainda necessita de uma correção separada.",
            ),
            ChangelogEntry(
                version = "0.1.24",
                english =
                    "Added the Reconnect action and a bounded wait for Telegram. Automatic releases were used through this version.",
                portuguese =
                    "Adicionada a ação Reconectar e uma espera limitada pela ligação ao Telegram. As releases automáticas foram usadas até esta versão.",
            ),
            ChangelogEntry(
                version = "0.1.23",
                english =
                    "Album completion starts its search inside the acquisition screen. Searches first try a credible result from the bot chat history before asking the bot again. The library JSON can be exported as a shareable file.",
                portuguese =
                    "Completar álbum inicia a pesquisa dentro do ecrã de aquisição. As pesquisas tentam primeiro um resultado credível do histórico do bot antes de voltar a pedir. O JSON da biblioteca pode ser exportado como ficheiro partilhável.",
            ),
            ChangelogEntry(
                version = "0.1.22",
                english =
                    "Past acquisition jobs can be searched again, and album completion previews the tracks already in the album. Duplicate review and acquisition history are persisted.",
                portuguese =
                    "Os pedidos antigos podem ser pesquisados novamente, e completar álbum pré-visualiza as faixas já existentes. A revisão de duplicados e o histórico de aquisição ficam guardados.",
            ),
            ChangelogEntry(
                version = "0.1.21",
                english =
                    "Owned groups and channels are detected correctly when adding a source, GinjMusic is available again, updates are checked when the app opens, and the library search can search Telegram directly.",
                portuguese =
                    "Os grupos e canais próprios são detetados corretamente ao adicionar uma origem, o GinjMusic volta a estar disponível, as atualizações são verificadas ao abrir a app e a pesquisa da biblioteca pode pesquisar diretamente no Telegram.",
            ),
            ChangelogEntry(
                version = "0.1.20",
                english =
                    "The app checks updates only when it is opened, the connecting banner no longer flashes, and channels remain visible in the source picker.",
                portuguese =
                    "A app verifica atualizações apenas ao abrir, o aviso de ligação deixou de oscilar e os canais continuam visíveis no seletor de origens.",
            ),
        )

    fun forLanguage(language: String): List<Pair<String, String>> =
        entries.map { entry ->
            entry.version to
                if (language.lowercase().startsWith("pt")) entry.portuguese
                else entry.english
        }
}
