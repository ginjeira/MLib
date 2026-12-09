# MLib --- Segunda avaliação independente

> **HISTÓRICO (05-12-2026).** Esta avaliação reflete o estado observado nessa data (última release então v0.1.42, schema 13). Não descreve o estado atual: a release mais recente é v0.1.60, com schema 16 e normalização de loudness medida track-level no Android. O corpo mantém-se como evidência histórica e não foi reescrito.

**Data da avaliação:** 5 de dezembro de 2026, aproximadamente 22:34 UTC\
**Repositório analisado:**
[ginjeira/MLib](https://github.com/ginjeira/MLib)

> **Síntese:** o MLib é um produto funcional em desenvolvimento avançado, mas ainda não é um produto consolidado. Tem arquitectura adequada, identidade própria, funcionalidades relevantes e uma cadência de evolução significativa. As maiores fragilidades já não estão na implementação básica; estão na integridade dos dados, sincronização, recuperação de operações e validação real.

Esta avaliação distingue três níveis de maturidade: funcionalidade implementada, funcionalidade coberta por testes e funcionalidade efectivamente validada em utilização real.

A avaliação é documental e técnica, baseada no código, documentação e resultados de CI consultados. Não equivale à execução dos 20 testes de aceitação em dispositivos e contas Telegram reais.

---

## 1. Estado real do produto

### Última release pública

| Indicador | Estado |
|---|---|
| Última release identificada | **v0.1.42** |
| Data | 5 de dezembro de 2026 |
| Arquitecturas Android | ARM64 e x86_64 |
| Schema SQLite indicado | 13 |
| Testes JVM indicados no roadmap | 111 |
| Estado do produto | Aplicação funcional em evolução, com releases públicas de avaliação |

O MLib ainda não deve ser considerado uma versão estável para distribuição geral.

### Evolução desde a primeira avaliação

A evolução das versões 0.1.27 a 0.1.42 é significativa:

| Versão | Evolução |
|---|---|
| 0.1.27 | Revisão de aquisição, reparação da biblioteca e melhorias nos álbuns |
| 0.1.28 | Integração Android Auto |
| 0.1.29 | Nova navegação e identidade visual |
| 0.1.30 | Melhorias de aquisição, cancelamento e downloads |
| 0.1.31 | Sincronização de capas de faixas |
| 0.1.32–0.1.39 | Correcções e consolidação Android Auto, CloudSync e capas |
| 0.1.40 | Ordenação da biblioteca |
| 0.1.41 | Aquisição em segundo plano |
| 0.1.42 | Ordenação de playlists, ordenação de faixas por álbum e ordem personalizada por arrastar |

Isto demonstra uma evolução efectiva do produto. O MLib já não é uma simples adaptação de uma aplicação existente: tem um conjunto considerável de funcionalidades próprias.

---

## 2. Avaliação por áreas

**Pontuação independente, numa escala de 0 a 10.** As pontuações são qualitativas e não representam métricas de utilização nem certificação independente de todas as funcionalidades.

| Área | Pontuação |
|---|---:|
| Arquitectura e independência | 8,8 |
| Biblioteca e gestão musical | 8,2 |
| Player e reprodução | 8,3 |
| Aquisição Telegram | 7,8 |
| Interface e experiência de utilização | 8,2 |
| Álbuns e playlists | 8,0 |
| Android Auto | 7,5 |
| CloudSync e persistência | 6,0 |
| Deduplicação e integridade de dados | 5,8 |
| Testes e aceitação real | 5,5 |
| Documentação e gestão de projecto | 5,0 |

### 2.1 Arquitectura --- 8,8/10

Esta é uma das áreas mais bem resolvidas.

As decisões fundamentais continuam correctas: Kotlin e Compose Multiplatform; TDLib como cliente Telegram; SQLite como catálogo local; Media3 para reprodução; CloudSync independente; identidade Android e armazenamento separados do Spotygram; sem dependência operacional do servidor MCat.

Também é positiva a decisão de não reproduzir a arquitectura Web do MCat Player.

**Recomendação:** não fazer qualquer reestruturação arquitectural de fundo.

### 2.2 Biblioteca musical --- 8,2/10

A biblioteca está bastante mais desenvolvida do que na auditoria inicial.

Actualmente encontramos artistas, álbuns, playlists e faixas; favoritos e histórico; ordenação por vários critérios; gestão de capas personalizadas; reparação de faixas indisponíveis; exportação; enriquecimento de informação musical; gestão de disponibilidade offline.

A evolução das ferramentas de reparação foi particularmente importante. Uma biblioteca musical não pode limitar-se a apresentar registos: tem de conseguir recuperar situações em que os ficheiros ou referências deixam de estar disponíveis.

### 2.3 Aquisição Telegram --- 7,8/10

A evolução é muito positiva.

As duas antigas lacunas P0 — **ACQ-01: conclusão da recepção** e **ACQ-02: classificação multi-faixa de artista** — estão agora corrigidas ao nível de implementação e testes automatizados.

O código contempla contagem esperada, sinais de conclusão, faixa única, silêncio e deadlines.

Também existe confirmação antes do encaminhamento, escolha de destino, pré-indexação e revalidação.

Continua a existir trabalho em simulação completa sem encaminhamento; instrumentação e adaptação de latências; colecções superiores a 100 mensagens e limite de 2.000; testes de falhas de rede e recuperação.

A aquisição já não é o principal problema arquitectural do MLib. É sobretudo uma questão de robustez e validação.

### 2.4 Álbuns e playlists --- 8,0/10

O roadmap actual identifica como entregues: completar álbum com identificação das faixas existentes e em falta; aprovação individual das faixas antes da integração; enriquecimento através de iTunes e Deezer; capas personalizadas a partir do dispositivo; capas personalizadas de playlists; persistência e sincronização das capas; anel de completude dos álbuns.

A abordagem conservadora à fusão de álbuns também é acertada. Não vale a pena copiar uma regra fuzzy do MCat Player que possa juntar edições diferentes e prejudicar a organização da biblioteca.

Falta ainda algum refinamento, nomeadamente na identificação de faixas ambíguas.

### 2.5 Android Auto --- 7,5/10

A integração já é bastante abrangente.

O projecto contempla início, faixas, playlists, álbuns, artistas, favoritos, offline, recentes, capas personalizadas, pesquisa por voz na biblioteca e controlos de reprodução.

Também foram corrigidos problemas importantes de fila partilhada e navegação nas colecções.

A reserva principal é a validação em equipamento real. Os testes de browse tree e a compilação não substituem a utilização numa unidade Android Auto.

---

## 3. As três áreas que continuam a preocupar

### 3.1 Integridade da biblioteca e deduplicação

**Principal dívida funcional.**

O roadmap tem uma contradição importante nesta área.

O resumo de progresso declara a Wave 3 — confiança na biblioteca — concluída a 100%. Porém, na descrição detalhada da mesma wave continuam por concluir: estúdio de duplicados; escolha do registo principal; fusão de metadata; preservação de favoritos e relações; undo das operações de merge; golden tests de merge de faixas e álbuns; auditoria operacional completa.

Isto não é um detalhe documental.

O MLib já consegue identificar e apresentar situações de duplicação, mas a gestão completa da identidade dos registos e da fusão dos seus dados ainda não está suficientemente demonstrada.

É especialmente importante porque uma operação incorrecta pode afectar ficheiros locais, favoritos, playlists, álbuns, referências Telegram e relações entre dispositivos.

**Conclusão:** a Wave 3 não deve ser considerada concluída. Deve ser reaberta formalmente, pelo menos no que respeita a DED-02 e DUP-01.

### 3.2 CloudSync — maturidade insuficientemente demonstrada

**Risco elevado.**

O trabalho técnico é bom. Existe encriptação AES-256-GCM, chave de recuperação, identidade de dispositivo, journal transaccional, resolução determinística de conflitos, tombstones, migração de versões anteriores, limites de tamanho e exclusão de sessões e segredos.

Mas existe uma ressalva fundamental na documentação de persistência: a aceitação real entre dois dispositivos continua pendente.

Isto significa que temos uma arquitectura de sincronização implementada e testada em parte, mas não temos prova suficiente de convergência real em utilização.

Há ainda uma questão documental que precisa de ser esclarecida: o documento de persistência diz que a ordenação personalizada de playlists é local, mas inclui a ordenação entre os dados sincronizados. É necessário definir exactamente que ordenação é partilhada e qual permanece por dispositivo.

Também é importante deixar explícito que `library.db` está protegido pelo sandbox da aplicação, mas não tem encriptação própria. A encriptação do CloudSync não equivale a encriptação da base de dados local.

**Conclusão:** a situação não impede a continuação do desenvolvimento, mas impede atribuir uma classificação superior à sincronização.

### 3.3 Jobs, retoma e recuperação

A Wave 5 é outro exemplo de progresso superior ao que existia inicialmente, mas ainda incompleto.

Já existem setup explícito do bot, arquivo pessoal em evolução, jobs persistidos e mecanismos de re-pesquisa.

Contudo, a descrição detalhada continua a apresentar tarefas pendentes: canal-arquivo e configuração de fontes; persistência de estado por opção/faixa; retry apenas do trabalho em falta; cancelamento local; gestão de fontes; testes de crash/restart antes e depois do encaminhamento.

O ponto mais importante é a idempotência.

Se a aplicação for terminada durante uma aquisição, tem de conseguir determinar o que já foi encaminhado, o que foi importado e o que ainda falta.

Não basta reconstruir a pesquisa e voltar a executá-la.

---

## 4. Auditoria documental

A documentação deixou de contar exactamente a mesma história em todos os documentos.

| Documento | Situação |
|---|---|
| README | Mantém algumas descrições de plataformas e publicação desactualizadas |
| roadmap.md | Actualizado a 5/12, mas tem contradições entre resumo e tarefas |
| MCAT-PLAYER-PORT-STATUS | Última fotografia de 20/11 |
| SOURCE-FEATURE-MATRIX | Data de 15/11 |
| Relatório de lacunas anexado | Baseline inicial de portabilidade, schema 11 |
| PERSISTENCE-AND-SYNC | Schema 13, mas necessita de reconciliação com o estado actual do CloudSync |

Dois exemplos concretos:

**Exemplo A — Waves**

O resumo declara Wave 3 e Wave 5 concluídas, mas as respectivas listas de aceitação mantêm tarefas importantes por fazer.

**Exemplo B — plataformas e publicação**

O README apresenta Android Auto como plataforma de avaliação futura, apesar de já existir uma implementação Android Auto bastante abrangente.

Também existem referências à publicação automática de versões que não estão totalmente alinhadas com a decisão actual de exigir concordância para novas releases.

**Conclusão:** a documentação deve ser actualizada a partir da realidade do código e não o contrário. O MLib já tem dimensão suficiente para precisar de documentação de engenharia rigorosa.

---

## 5. GitHub, CI e publicação

Existem boas notícias nesta área.

### Release v0.1.42 — PASS

- Construção dos APKs assinados.
- Verificação de package ID.
- Verificação de versão.
- Verificação das arquitecturas.
- Verificação da assinatura.
- Publicação da release e dos respectivos ficheiros.

[Execução do workflow de release](https://github.com/ginjeira/MLib/actions/runs/47559324488)

### Baseline CI — PASS

- Compilação Android.
- Testes `:desktop:test`.
- Construção e verificação da imagem Desktop Linux.

[Execução da baseline](https://github.com/ginjeira/MLib/actions/runs/47559320980)

A automatização da publicação é uma evolução muito positiva.

### Higiene do repositório

Na consulta efectuada continuam a aparecer quatro PRs abertos:

| PR | Assunto |
|---|---|
| #1 | Fundação documental |
| #2 | Transição Spotygram → MLib |
| #3 | Identidade independente |
| #4 | Estado visual offline |

Entretanto, o PR #5, relativo aos indicadores offline, aparece fechado.

É necessário perceber se os PRs antigos já foram substituídos por alterações integradas em `main` ou se ainda contêm trabalho não incorporado. Não devem ficar indefinidamente como se fossem trabalho pendente.

Isto não é uma falha da aplicação, mas é um sinal de que a gestão do ciclo de desenvolvimento precisa de ser mais disciplinada.

---

## 6. Portabilidade MCat Player

O MLib pode ser uma boa aplicação sem ter concluído integralmente a portabilidade do MCat Player.

O relatório inicial estabelece 20 testes de aceitação, T01–T20. São eles que devem determinar o fecho da portabilidade.

| Área | Estado |
|---|---|
| Pesquisa e callbacks | Implementado, falta validação live integral |
| Recepção de áudio | Código e testes implementados |
| Destinos Telegram | Funcionalidade principal aceite |
| Deduplicação inicial | Implementada |
| Merge de metadata de faixas | Por concluir |
| Playlists | Implementação principal concluída |
| Capas de playlists | Evolução substancial |
| Detecção e enriquecimento de álbuns | Implementação principal concluída |
| Completar álbuns | Implementado com revisão |
| Merge de álbuns | Divergência deliberada e conservadora |
| Gestão de capas de álbuns | Implementação principal concluída |
| Recuperação de jobs | Parcial |
| Testes T01–T20 | Não demonstrados integralmente |

Existe uma limitação adicional: o repositório MCat Player deixou de estar acessível na auditoria de 20/11. O último baseline comparável continua a ser `a41cf5c`.

Consequentemente, mesmo que o MLib implemente todas as funcionalidades identificadas, não podemos afirmar que existe paridade absoluta com uma versão mais recente do MCat Player que não conseguimos auditar.

**Classificação da portabilidade: 7/10.**

Já existe uma implementação bastante abrangente, mas não existe ainda prova suficiente para declarar a portabilidade concluída.

---

## 7. Plano de trabalho prioritário

Não começaria uma nova wave de funcionalidades nem faria um refactoring geral.

O projecto precisa de uma fase de consolidação, com prioridades concretas.

### P0 — Corrigir a documentação e estabelecer uma baseline única

- Actualizar matriz MCat/MLib.
- Actualizar relatório de portabilidade.
- Corrigir estados contraditórios das Waves.
- Confirmar schema 13 e estado do CloudSync.
- Registar HEAD, release e CI de referência.

**Resultado esperado:** qualquer pessoa consegue saber exactamente o que está concluído.

### P1 — Integridade da biblioteca

- Concluir DED-02.
- Concluir DUP-01.
- Implementar merge controlado.
- Preservar todas as relações.
- Introduzir undo.
- Testar migrações e recuperação.

**Resultado esperado:** segurança dos dados musicais.

### P2 — Robustez operacional

- Jobs persistidos por faixa/opção.
- Retry selectivo.
- Crash/restart.
- FloodWait e reconexão.
- Testes de colecções grandes.
- Testes de aquisição parcial.

**Resultado esperado:** aquisição previsível e recuperável.

### P3 — CloudSync e dispositivos

- Teste real com dois dispositivos.
- Conflitos e alterações concorrentes.
- Reparação e recuperação.
- Validação de capas e playlists.
- Confirmar ausência de perdas de dados.

**Resultado esperado:** sincronização comprovadamente fiável.

### P4 — Aceitação final

- Executar T01–T20.
- Testar actualização de versões anteriores.
- Validar Android Auto numa unidade física.
- Verificar acessibilidade.
- Fechar os PRs obsoletos.
- Publicar relatório de aceitação.

**Resultado esperado:** MLib pronto para ser considerado um produto consolidado.

---

## 8. O que deve ficar congelado

Durante esta fase, deixar fora do desenvolvimento: Google TV; Desktop como produto distribuível; novas funcionalidades de inteligência musical; widgets e integrações secundárias; smart playlists; scrobbling; novas funcionalidades de descoberta.

Não porque não tenham valor, mas porque o retorno actual de as implementar é inferior ao de resolver os problemas de integridade e robustez.

---

## 9. Veredicto final

### Classificação global: 7,2/10

**O MLib é um produto funcional em desenvolvimento avançado, mas ainda não é um produto consolidado.**

Tem arquitectura adequada, identidade própria, funcionalidades interessantes e uma cadência de evolução significativa.

As maiores fragilidades já não estão na implementação básica. Estão na integridade dos dados, sincronização, recuperação de operações e validação real.

### Conclusão mais importante

Há uma mudança de fase necessária.

Até agora, o esforço esteve muito concentrado em transformar Spotygram em MLib e acrescentar as funcionalidades do MCat Player.

Essa fase está bastante avançada.

Agora, o objectivo deve ser outro:

**Garantir que o MLib consegue gerir uma biblioteca musical real, com milhares de faixas, álbuns e playlists, sem perder informação, criar inconsistências ou obrigar o utilizador a reparar manualmente os dados.**

É isso que distingue uma aplicação funcional de um produto fiável.

### Decisão recomendada

Se fosse responsável pelo projecto: não autorizaria neste momento uma Wave 9, 10 ou 11; primeiro fecharia a Wave 3; consolidaria a Wave 5; faria a aceitação real do CloudSync e da portabilidade; só depois consideraria a fase de acabamento profissional.

Deveria existir um único documento autoritativo de estado do MLib, actualizado em cada integração em `main`, contendo funcionalidades, estado de implementação, testes, evidências, limitações e decisões deliberadas.

O histórico pode continuar a existir, mas não pode haver várias fontes a declarar estados diferentes.

---

## 10. Referências

- [MLib — repositório](https://github.com/ginjeira/MLib)
- [Roadmap actualizado](https://github.com/ginjeira/MLib/blob/main/roadmap.md)
- [Auditoria de portabilidade](https://github.com/ginjeira/MLib/blob/main/docs/mlib/MCAT-PLAYER-PORT-STATUS.md)
- [Persistência e CloudSync](https://github.com/ginjeira/MLib/blob/main/docs/mlib/PERSISTENCE-AND-SYNC.md)
- [Correcções da auditoria independente](https://github.com/ginjeira/MLib/blob/main/docs/mlib/INDEPENDENT-AUDIT-REMEDIATION.md)
- [Workflow de release v0.1.42](https://github.com/ginjeira/MLib/actions/runs/47559324488)
- [Baseline CI](https://github.com/ginjeira/MLib/actions/runs/47559320980)

---

**Nota metodológica:** esta avaliação reflecte o estado documental e técnico consultado em 5 de dezembro de 2026. Não equivale a executar os 20 testes de aceitação em dispositivos e contas Telegram reais.
