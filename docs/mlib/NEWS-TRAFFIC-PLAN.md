# Interrupção automática de notícias/trânsito (tipo RDS-TA) — plano

**Data:** 12-12-2026
**Estado:** **Proposto / backlog; não implementado**
**Âmbito:** documento de desenho e decisão. Não existe código, versão, tag ou release associados.

---

## 1. Objetivo

Reproduzir para rádio por IP um comportamento semelhante ao **RDS-TA** dos recetores FM:

- O utilizador escolhe, nas **Definições**, **uma estação de notícias verificada** e **uma estação de trânsito verificada**.
- Quando uma dessas estações entra num **bloco de notícias ou trânsito** e existe conteúdo a tocar no MLib, a app **pré-empta** a reprodução atual, **muda para a estação do bloco** e, no fim, **restaura** o que estava a tocar.
- O restauro recupera o **tipo de conteúdo anterior** (faixa, playlist, álbum, rádio externa ou episódio de podcast) e a **posição** onde estava.

Nota: o comportamento RDS-TA clássico interrompe mesmo quando o rádio está noutra fonte; aqui a interrupção só faz sentido quando o MLib é a fonte de áudio ativa e há reprodução em curso.

## 2. Experiência do utilizador (UX)

### 2.1 Definições

- Novo grupo de opções com dois interruptores:
  - **“Ativar notícias”** — usa a estação de notícias escolhida.
  - **“Ativar trânsito”** — usa a estação de trânsito escolhida.
- Cada interruptor abre uma lista que **só mostra estações verificadas** para esse sinal (capacidade confirmada pela fonte de deteção; ver §3).
- Se **não houver nenhuma estação verificada**, mostra uma explicação ao utilizador (nenhuma estação da lista tem sinal verificado; sem estações não há interrupção) em vez de uma lista vazia silenciosa.
- Uma estação pode ser a mesma para notícias e trânsito, mas cada seleção é independente.

### 2.2 Disparo

- **Só dispara quando há algo a tocar.** Sem reprodução ativa (idle) não há pré-empção nem mudança de estação.
- Só uma interrupção de cada vez; a interrupção de notícias e a de trânsito não empilham.
- **Cancelamento manual:** o utilizador pode cancelar a interrupção e voltar ao conteúdo anterior.
- **Sem restauro se o utilizador mudar de conteúdo** durante a interrupção: se o utilizador escolher outra faixa/estação/episódio, a interrupção deixa de “possuir” a reprodução e o snapshot é descartado (não há restauro posterior sobre a escolha do utilizador).
- Indicador claro no player/sessão de que está a decorrer uma interrupção (estação e motivo), para o utilizador perceber a mudança.

## 3. Realidade da deteção

### 3.1 O que o RDS dá e o IP não dá

- **TP (Traffic Programme), TA (Traffic Announcement) e PTY (Programme Type)** são o **sinal canónico**. Em FM, o recetor lê o flag TA em tempo real e comuta.
- Em **streams IP**, o RDS **não existe**: o áudio chega por HTTP(S)/HLS sem o grupo RDS. O equivalente só existe se o radiodifusor o publicar noutro canal.
- Em **apps Android Auto de terceiros**, não há acesso ao sinal RDS nem ao recetor do carro; a app vê apenas o áudio/metadados que ela própria recebe.

Consequência: **não há um flag TA confiável para IP**. A interrupção tem de ser inferida ou recebida por metadados/híbrido/áudio.

### 3.2 Fontes de deteção e fiabilidade

| Fonte | O que fornece | Disponibilidade | Fiabilidade | Custo |
|---|---|---|---|---|
| RDS TP/TA/PTY | Flag de bloco em tempo real | **Não** em IP; **não** para apps AA de terceiros | Canónica em FM, indisponível aqui | — |
| RadioDNS / RadioEPG / SPI | EPG, esquema, serviço, descrição do programa atual | Depende do radiodifusor publicar; cobertura parcial | Média-alta quando existe | Rede leve |
| Metadados do radiodifusor (Rayo, ID3, HLS, Dalet) | Título/artista/programa/“now playing” | Variável por estação | Média (formato e semântica variam) | Rede leve |
| Agenda/formato da estação | Blocos agendados (ex.: notícias às horas) | Só onde há grelha publicada | Aproximada (pode atrasar/adiar) | Rede leve |
| Palavras-chave em metadados | “notícias”, “trânsito”, “hora certa” | Onde há metadados de texto | Baixa (falsos positivos) | Rede leve |
| Análise de áudio no dispositivo (VAD/jingle/ASR) | Deteção no próprio stream | Universal se se descodificar áudio | Experimental (falsos positivos, CPU/bateria) | Alto (descodificação contínua) |

### 3.3 Três coisas distintas a não confundir

1. **Capacidade da estação** — a estação *sabe* publicar notícias/trânsito (tem TP/TA ou EPG/agenda). Isto é uma propriedade relativamente estável da estação, usada para **verificar** a lista das Definições.
2. **Evento ao vivo** — há *agora* um bloco a decorrer. É o gatilho real da interrupção.
3. **Dados de trânsito (TPEG)** — informação sobre o estado do trânsito (acidentes, cortes). É **conteúdo**, não o flag de interrupção; pode complementar a UX mas não substitui TA/agenda.

A lista “verificada” das Definições assenta em (1); o disparo assenta em (2); (3) é opcional e não é o sinal de pré-empção.

## 4. Arquitetura proposta

### 4.1 Um único player

- **Um só player principal**, com um controlador de **snapshot / pré-empção / restauro**. **Não** há dois players de reprodução em paralelo.
- Na pré-empção, o player guarda um **snapshot** do estado, cede o motor à estação do bloco e, no fim, restaura.
- O caminho de rádio já existente (stream externo no player composto) é reutilizado para a estação de notícias/trânsito; não se cria um segundo pipeline de áudio.

### 4.2 Monitor por estação selecionada

- Um **monitor leve por estação selecionada** (metadados/EPG/agenda), sem descodificar áudio quando tal não é necessário.
- Um **descodificador silencioso** só se for necessária análise de áudio (Fase C); nesse caso, mantê-lo o mais limitado possível e libertá-lo quando não está a monitorizar.
- **Limite rígido: 1 estação de notícias + 1 de trânsito.** Nada de varrer a diretoria inteira.

### 4.3 Snapshot a guardar

- **Tipo de origem:** faixa / playlist / álbum / rádio / episódio de podcast.
- **Fila:** itens, IDs, índice, posição, `repeat`, `shuffle`, `speed`.
- **Rádio:** UUID da estação.
- **Podcast:** episódio e posição.
- **Metadados de sessão** necessários para reatar a apresentação no telefone e no Android Auto.

### 4.4 Comportamento de transição

- **Deteção de início/fim** do bloco, com **debounce** (evitar disparos por flicker de metadados) e **timeout de segurança** (não ficar preso na interrupção se o fim não chegar).
- **Foco de áudio / ducking:** pedir/gerir foco de áudio; opção de *ducking* em vez de corte total quando fizer sentido.
- **Android Auto / sessão:** a interrupção deve refletir-se na sessão de media, notificação e superfície AA sem quebrar a navegação; o restauro tem de repor o estado anterior de forma consistente.

## 5. Fases

- **Fase A — agenda/metadados (aproximado).**
  - Deteção por agenda/formato e/ou metadados/EPG.
  - Interrupção aproximada (pode começar/terminar alguns minutos fora do bloco real).
  - Cobertura limitada às estações que publicam grelha/metadados.
  - Sem análise de áudio.
- **Fase B — marcador ao vivo / rádio híbrida (exato).**
  - Deteção por marcador em tempo real (RadioDNS/RadioEPG/SPI ou metadados de bloco confiáveis).
  - Interrupção próxima do tempo real onde o radiodifusor o suportar.
  - Requer cobertura do radiodifusor.
- **Fase C — deteção de áudio no dispositivo (experimental).**
  - VAD/jingle/ASR no dispositivo.
  - Universal em teoria, mas com falsos positivos e custo de bateria/CPU; marcada como experimental.

## 6. Restrições e riscos

- **IP sem RDS:** não existe flag TA canónico em streams; a deteção é inferida.
- **Limites de terceiros no Android Auto:** sem acesso ao RDS ou ao recetor do carro.
- **Cobertura do radiodifusor:** muitas estações não publicam EPG/marcador; a lista verificada pode ser curta ou vazia.
- **Falsos positivos/negativos:** palavras-chave e agenda erram; análise de áudio é ruidosa; o debounce/timeout mitiga mas não elimina.
- **Bateria/dados/privacidade:** monitorização contínua e, sobretudo, análise de áudio têm custo; ASR pode processar áudio sensível (preferir no dispositivo; sem envio para a nuvem por omissão).
- **Sem gravação:** a funcionalidade nunca grava áudio.
- **Sem dependência paga/cloud por omissão:** nenhum serviço pago ou chave incluída; nenhuma dependência de cloud obrigatória.

## 7. Critérios de aceitação (implementação futura)

1. Definições com “Ativar notícias” e “Ativar trânsito”; as listas mostram **apenas** estações verificadas para o sinal e, sem nenhuma, mostram explicação.
2. Nenhuma interrupção quando o MLib está idle; interrupção quando há reprodução e um bloco é detetado na estação selecionada.
3. A interrupção usa **um só player** e restaura corretamente faixa/playlist/álbum/rádio/episódio e posição.
4. Cancelamento manual devolve o conteúdo anterior; mudar de conteúdo durante a interrupção **não** provoca restauro posterior.
5. Debounce e timeout de segurança comprovados (sem disparos repetidos nem interrupção presa).
6. Foco de áudio, notificação, sessão e Android Auto consistentes durante e após a interrupção.
7. Limite de 1 + 1 monitores respeitado; sem gravação; sem dependência paga/cloud por omissão.
8. Documentação e evidência de validação (telefone/AA/DHU) antes de qualquer claim de concluído.

## 8. Questões em aberto

- Qual a **fonte de verificação** canónica da capacidade e do evento (RadioDNS/SPI? metadados do radiodifusor? agenda?), e como lidar com fontes divergentes.
- **Uma estação** por sinal ou **múltiplas** estações por sinal? (o MVP propõe 1 + 1.)
- Comportamento durante **interação manual** (iniciar/parar, mudar de conteúdo, abrir outra secção) para além do “sem restauro”.
- **Apresentação no Android Auto** (como anunciar/cancelar a interrupção dentro dos limites de UI/sessão de terceiros).
- Política de **ducking vs corte**, e limites de duração do bloco antes de desistir.

---

**Sem código.** Este documento registra a proposta e o backlog; não há implementação, versão, changelog ou commit associados.
