# Auditoria de Inset Inferior da UI (MLib)

Data: 2026-12-06
Versão corrente: 0.1.60. Auditoria original feita na 0.1.50; mantém as correções de inset introduzidas na 0.1.45 e não foi reexecutada desde então.

## Método

Auditoria estática do código Compose em `shared/src/main/kotlin/app/spotygram`.
Foi comparada a utilização de `LocalDockInset` nos *panes* renderizados dentro do
`Scaffold` com a utilização de `navigationBarsPadding()` nas *sheets* sobrepostas.

Regra de referência:

- `LocalDockInset` (definido em `Design.kt:174`) representa o espaço ocupado pelo
  mini-player + dock + barras de navegação, calculado em `SpotygramUI.kt:499`.
- Os *panes* dentro do `Scaffold` têm de reservar esse inset inferior; caso
  contrário os últimos itens ficam escondidos atrás do mini-player/dock.
- As *sheets* sobrepõem a barra e por isso NÃO devem somar `LocalDockInset`;
  usam apenas `navigationBarsPadding()` (e IME quando aplicável).

## Tabela de auditoria

| Ecrã / componente | Estado | Observações |
| --- | --- | --- |
| Home (tab) | OK | `HomeScreen.kt:76` usa `LocalDockInset.current + 24.dp` |
| Home (secção interna) | OK | `HomeScreen.kt:398` usa `LocalDockInset.current + 24.dp` |
| Músicas (tab) | OK | `MusicScreen.kt:182,559` usa `dockInset + 12.dp` |
| Playlists (tab) | OK | `PlaylistScreens.kt:169` usa `LocalDockInset.current + 12.dp` |
| Álbuns (tab) | OK | `AlbumScreens.kt:226` usa `LocalDockInset.current + 24.dp` |
| Detalhe de álbum | OK | `AlbumScreens.kt:670` usa `LocalDockInset.current + 24.dp` |
| Artistas (tab) | OK | `ArtistsScreen.kt:88` usa `LocalDockInset.current + 24.dp` |
| Fontes (tab) | OK | `SourcesScreen.kt:149` usa `LocalDockInset.current + 12.dp` |
| Definições (tab) | **P0** | `SettingsSheet.kt` só aplicava `navigationBarsPadding()` + padding horizontal; os últimos itens ficavam atrás do dock |
| Detalhe de artista | **P1** | `ArtistsScreen.kt:195` usava `bottom = 120.dp` fixo, insuficiente em dispositivos com inset maior |
| Fila de reprodução (sheet) | **P2** | `PlayerScreen.kt:472` sem padding inferior; linhas encostadas à área de gestos |
| Editor de playlist | Cosmético (não alterado) | `PlaylistScreens.kt` editor; fora do inset do dock por ser sheet |
| PlaybackSpeedSheet | Cosmético (não alterado) | Sheet sobreposta; apenas `navigationBars`/IME relevante |

## Correções aplicadas

1. **P0 — Definições no tab**

   - `shared/src/main/kotlin/app/spotygram/SettingsSheet.kt:76` — novo parâmetro
     `embeddedInDock: Boolean = false`.
   - `shared/src/main/kotlin/app/spotygram/SettingsSheet.kt:109-124` — quando
     `embeddedInDock` é `true` não aplica `navigationBarsPadding()` e usa
     `contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = LocalDockInset.current + 16.dp)`.
     Quando é `false` mantém `navigationBarsPadding()` e usa horizontal 20.dp com
     `bottom = 16.dp` (sem `LocalDockInset`).
   - `shared/src/main/kotlin/app/spotygram/SpotygramUI.kt:405-410` — a lambda
     `settingsPane` passa a receber `embeddedInDock` e a encaminhá-lo.
   - `shared/src/main/kotlin/app/spotygram/SpotygramUI.kt:454` — chamada da *sheet*
     `settingsPane(::closeSheet, null, false)`.
   - `shared/src/main/kotlin/app/spotygram/SpotygramUI.kt:849-853` — chamada do
     tab (tab == -3) `settingsPane(..., true)`.

2. **P1 — Detalhe de artista**

   - `shared/src/main/kotlin/app/spotygram/ArtistsScreen.kt:195` — substituído
     `PaddingValues(bottom = 120.dp)` por
     `PaddingValues(bottom = LocalDockInset.current + 24.dp)`.

3. **P2 — Fila de reprodução (sheet)**

   - `shared/src/main/kotlin/app/spotygram/PlayerScreen.kt:472-475` — adicionado
     `contentPadding = PaddingValues(bottom = 16.dp)` à `LazyColumn`.

## Verificação

- `./gradlew :desktop:test` (modo *strict*, `JAVA_HOME=/opt/jdk`) — compila o
  módulo `shared` através do desktop; resultado registado no relatório da tarefa.
- `git diff --check` — sem erros de whitespace.
- `grep` confirma que a chamada do tab passa `true` e a da *sheet* passa `false`.
- Android não é compilável neste ambiente (sem Android SDK), pelo que a
  verificação em dispositivo/dispositivo virtual fica pendente.
- Verificação de *baseline* em dispositivo real fica pendente.

## Guia para novos ecrãs

- **Pane dentro do `Scaffold`**: reservar o inset com
  `LocalDockInset.current + N.dp` no `contentPadding` (tipicamente `N = 12..24`).
- **Sheet / popup sobreposto**: usar apenas `navigationBarsPadding()` e, quando
  houver campos de texto, o tratamento de IME; NÃO somar `LocalDockInset`.
- Não usar valores fixos como `120.dp`; o inset depende de mini-player, dock,
  barras de navegação e visibilidade do teclado.
