# Crossfade — visibilidade e configuração consolidadas

**Data:** 07-12-2026
**Estado:** consolidado em 0.1.49 e com ganho de entrada corrigido em 0.1.50; durações alargadas até 60 s em 0.1.59; ganho medido (track-level, Android) disponível a partir de 0.1.60; validação de Android Auto/DHU pendente.
**Contexto:** o crossfade verdadeiro (dois motores, sobreposição) é o comportamento normal no
Android. A duração é a única definição e o fade simples foi removido.

---

## 0. Estado de implementação (0.1.49–0.1.50)

| Fase | Âmbito | Estado |
|---|---|---|
| **1** | `CrossfadeUiState` partilhado, chip compacto no player completo, badge no mini-player e marcadores de entrada/saída na fila | **IMPLEMENTADO** |
| **2** | Subtítulo `Crossfade: A → B` e arte gerada com badge `XF` na notificação e Android Auto; atualização no início e limpeza no handoff/cancelamento; logs `MLibCrossfade` | **IMPLEMENTADO**; validação Auto/DHU pendente |
| **Configuração** | Duração `Off/2/4/6/8/12/15/20/30/45/60 s` como único controlo; sem `true_crossfade` e sem fade | **IMPLEMENTADO** |
| **Ganho (0.1.50)** | ReplayGain da faixa de entrada aplicado ao motor B antes da sobreposição; reaplicação idempotente do `LoudnessEnhancer` no handoff | **IMPLEMENTADO**; validação em dispositivo/Auto pendente |
| **Ganho medido (0.1.60)** | O mesmo contrato de ganho passa a usar a loudness medida (track-level, Android/local) quando o modo é Medido, com fallback ReplayGain; positivo via `LoudnessEnhancer`, negativo via volume do motor | **IMPLEMENTADO**; validação em dispositivo/Auto pendente |

**Limite conhecido:** o resumo de metadata é publicado **no início da sobreposição** e limpo
no handoff. Superfícies que ignoram atualizações de metadata a meio da reprodução podem
mostrar o subtítulo/artwork apenas a partir do início da transição. A barra de progresso
mantém a posição real da faixa ativa.

**Validação pendente:** áudio em dispositivo, Android Auto e DHU/head-unit.

---

## 1. Objetivo

Dar visibilidade clara de que faixas se sobrepõem e durante quanto tempo, em todos os
ambientes, sem introduzir estados falsos de “fade” e sem violar as limitações de cada
plataforma.

Princípio: **uma única fonte de estado** no motor, renderizadores diferentes por superfície.

---

## 2. Fonte única de estado

`CrossfadePlayer` publica `CrossfadeUiState` em `SpotygramApp.crossfadeState`:

```kotlin
data class CrossfadeUiState(
    val active: Boolean,
    val phase: CrossfadePhase,      // IDLE, PREROLL, CROSSFADING, HANDOFF, CANCELLED
    val progress: Float,            // 0..1 durante CROSSFADING
    val fadeMs: Int,
    val outgoingTitle: String,
    val incomingTitle: String,
    val outgoingGain: Float,
    val incomingGain: Float,
    val startedAtMs: Long,
)
```

- Só existe uma transição quando há sobreposição real; não há fase de fade nem variante
  experimental.
- A UI anima a partir de `startedAtMs`/`fadeMs`, sem ticks de alta frequência no serviço.
- Para Auto/notificação, o resumo é publicado **só no início e no handoff**.

---

## 3. Superfícies

### 3.1 Player completo

Chip compacto:

- Badge **XF** + “Crossfade · N s”.
- Durante a sobreposição, uma linha opcional `A → B`.
- **Sem** barras A/B, timeline ou gráfico de ganhos.
- Toque abre Definições → Qualidade de reprodução.

### 3.2 Mini-player

- Badge XF discreto apenas durante a sobreposição.
- Texto acessível: “Crossfade: A → B”.

### 3.3 Fila

- Faixa **incoming**: anel de progresso (“a entrar”) ou “a preparar”.
- Faixa **outgoing**: ícone XF/saída.
- Sem variantes “fade”.

### 3.4 Definições → Qualidade de reprodução

- Linha “Crossfade” com `Off` ou `N s` e diálogo com `Desligado / 2 / 4 / 6 / 8 / 12 / 15 / 20 / 30 / 45 / 60 s`.
- Ajuda: sobrepõe o fim de uma faixa com o início da seguinte; Off desliga.
- Sem toggle adicional, sem modo efetivo e sem envelope.
- No desktop a linha aparece como **“Android only”**.

### 3.5 Notificação / lock screen / Android Auto

- Subtítulo/artista: **“Crossfade: A → B”** (localizado).
- Artwork com badge **XF**, gerado uma vez no início e revertido no handoff.
- **Não** falsear a barra de progresso; manter a posição real da faixa ativa.
- Sem animação: atualizar só no início/fim.

---

## 4. Política de transição

1. Apenas transições automáticas, com duração > 0, sem repeat-one.
2. `CrossfadePlayer` pré-carrega a faixa seguinte no segundo motor.
3. Antes da janela, o ReplayGain da faixa de entrada é aplicado ao motor B (aguardado até
   750 ms); no fim, `beginCrossfade` sobrepõe os dois motores com envelope equal-power e faz
   handoff. A reaplicação do `LoudnessEnhancer` no handoff é idempotente, pelo que o efeito
   não é desativado/reativado e não há dip de nível.
4. Se o segundo motor não estiver pronto, a sobreposição é ignorada e a transição é normal —
   **sem fade**.
5. Se o composto não inicializar no arranque do serviço, é usado um motor único com
   transição normal, também sem fade.
6. Seek, seleção manual, pausa, stop e repeat-one cancelam qualquer sobreposição.

---

## 5. Critérios de aceitação

- O utilizador vê **Off** ou **Crossfade · N s**, nunca “Fade”.
- Durante a sobreposição, o player completo, o mini-player, a fila e a metadata identificam
  as faixas A → B com **XF**.
- Nenhuma barra de progresso é falseada.
- O nível mantém-se contínuo no handoff do crossfade; `adb logcat -s MLibCrossfade` mostra
  próximo/início/handoff.
- Nenhuma atualização de metadata em excesso; sem regressão de bateria.
- Acessibilidade: texto, não só cor.
- Testes: estado puro (`CrossfadeUiStateTest`), máquina (`TrueCrossfadeTest`) e configuração
  de duração (`CrossfadeTest`). Validação manual em telemóvel, Auto (DHU/head-unit) e
  desktop continua **pendente** para Auto/DHU.

---

## 6. Riscos

- **Auto:** templates podem ignorar atualizações de metadata durante a reprodução.
- **Churn de artwork/notificação:** limitar a início/fim e cachear imagens.
- **Bateria/CPU:** não animar no serviço.
- **Reinício:** já não é necessário para ativar a duração, porque o composto é o motor por
  omissão e a duração é lida em execução.
- **Acessibilidade e distração:** texto curto, sem animação no carro.
