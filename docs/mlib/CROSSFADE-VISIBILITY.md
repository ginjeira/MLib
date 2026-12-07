# Crossfade — Visibilidade gráfica em todos os ambientes

**Data:** 07-12-2026
**Estado:** proposta (não implementado)
**Contexto:** o crossfade verdadeiro (dois motores, sobreposição) funciona no Android; Android Auto ainda não foi validado.

---

## 1. Objetivo

Dar visibilidade clara do crossfade — quando começa, que faixas estão a sobrepor-se, progresso, duração e fallback — em todos os ambientes, sem violar as limitações de cada plataforma.

Princípio: **uma única fonte de estado** no motor, e renderizadores diferentes por superfície. Não duplicar lógica de crossfade na UI.

---

## 2. Limitações por ambiente

| Ambiente | O que permite | O que não permite |
|---|---|---|
| **App Android (telemóvel)** | Compose livre: gráficos, animações, texto, acessibilidade | — |
| **Mini-player / notificação / lock screen** | Título/subtítulo, artwork, progresso, ações | Layouts muito customizados; animação contínua |
| **Android Auto** | Templates de media: título, subtítulo, artista, artwork, barra de progresso, ações | Canvas, animações, gráficos arbitrários, progresso “falso” |
| **Desktop (Compose + mpv)** | UI completa, canvas, misturador, overlays | — (packaging ainda desativado) |
| **Servidor/PWA (Wave 2)** | UI web, SSE/WebSocket | Ainda não implementado |
| **Widgets/quick settings** | Indicadores compactos | Ainda não implementado |

**Consequência:** o “gráfico” rico vive no telemóvel/desktop; no Auto e na notificação a visibilidade é **texto + artwork com badge**. Não vale a pena tentar desenhar um envelope no carro.

---

## 3. Fonte única de estado (motor)

Adicionar ao `CrossfadePlayer`/`PlaybackQueue`:

```kotlin
enum class CrossfadePhase { OFF, PREROLL, CROSSFADING, HANDOFF, FALLBACK }

data class CrossfadeUiState(
    val phase: CrossfadePhase,
    val progress: Float,            // 0..1 durante CROSSFADING
    val fadeMs: Int,
    val outgoingTitle: String,
    val incomingTitle: String,
    val outgoingGain: Float,        // 1..0
    val incomingGain: Float,        // 0..1
    val fallback: Boolean,
    val startedAtMs: Long,
)
```

- Expor como `SpotygramApp.crossfadeState: StateFlow<CrossfadeUiState>`.
- O serviço e a UI estão no **mesmo processo** por omissão, por isso a UI pode coletar diretamente; não é preciso IPC de alta frequência.
- Atualizar a ~10–20 Hz **apenas durante a sobreposição** (2–12 s), ou publicar `startedAtMs`/`fadeMs` e deixar a UI animar localmente (melhor para bateria).
- Para Auto/notificação, publicar um resumo **só no início e no handoff** (evitar re-postar a notificação).
- Incluir `fallback` para distinguir “crossfade verdadeiro” de “fade simples”.

---

## 4. Soluções por ambiente

### 4.1 App Android — player completo

Cartão “Crossfade” no player:

- Duas barras horizontais **A (saída)** e **B (entrada)**, com ganhos animados.
- Linha temporal com playhead e contagem decrescente.
- Títulos das duas faixas (“A → B”).
- Badge **XF 4 s**; se fallback, badge **FADE**.
- Toque abre Definições → Qualidade de reprodução.

### 4.2 Mini-player

- Ícone/badge discreto de duas ondas ou “XF”.
- Animação curta apenas durante a sobreposição; sem distrair.
- Texto acessível: “Crossfade: A → B”; respeitar “reduzir movimento”.

### 4.3 Fila

- Faixa **incoming** destacada com anel de progresso e label “a entrar”.
- Faixa **outgoing** com ícone de fade.
- Durante o preload, indicador “a preparar”.
- Se fallback, mostrar “fade” em vez de “crossfade”.

### 4.4 Definições → Qualidade de reprodução

- Pré-visualização estática do envelope (duração + toggle).
- Estado efetivo: **Off / Fade / Crossfade verdadeiro / Fallback**.
- Botão “Testar crossfade” (toca 2 tons/2 faixas curtas) para validar no dispositivo.
- Nota de que o toggle verdadeiro exige reinício do serviço.

### 4.5 Notificação / lock screen

- Subtítulo durante a sobreposição: **“Crossfade: A → B”** (localizado).
- Artwork com badge “XF” (gerado uma vez no início; revertido no handoff).
- **Não** falsear a barra de progresso; manter a posição real da faixa ativa.
- Ação opcional “Crossfade” que abre a qualidade de reprodução.

### 4.6 Android Auto

O template de media não permite gráficos. Soluções realistas:

1. **Subtitle/metadata:** durante a sobreposição, `MediaMetadata.subtitle = "Crossfade: A → B"`; reverter no handoff.
2. **Artwork com badge:** compor uma imagem (capas A/B + badge “XF”) e defini-la como artwork no início; reverter no handoff. É o único “gráfico” visível no carro.
3. **Progresso honesto:** manter a posição da faixa atual; não usar a barra para o progresso do crossfade.
4. **Ação customizada (opcional):** “Crossfade” como ação de sessão; não é gráfica, mas dá acesso à info.
5. **Sem animação:** atualizar só no início/fim, por segurança e para evitar churn.

**Validação:** Android Auto Desktop Head Unit (DHU) + `adb logcat` + inspeção de `MediaMetadata`/`PlaybackState`. Confirmar se o Auto aceita atualizações de metadata durante a reprodução; se não, o artwork/badge só aparece no início da transição.

### 4.7 Desktop

- Visualizador completo no player: duas barras A/B, timeline, ganhos, fallback.
- Painel “mixer” opcional.
- Overlay de diagnóstico (fase, ganhos, motores, latência).
- Como o packaging está desativado, é útil sobretudo para desenvolvimento/validação.

### 4.8 Servidor/PWA (futuro)

- Estado via SSE/WebSocket; visualizador web com as mesmas duas barras.
- Só quando a Wave 2/PWA existir.

### 4.9 Widgets/quick settings (futuro)

- Indicador compacto: A/B + progresso + badge XF/FADE.
- Ações: ligar/desligar crossfade verdadeiro (com aviso de reinício).

### 4.10 Diagnóstico (transversal)

- Ecrã/log local “Crossfade trace”: fase, `A/B` gains, duração, fallback, motivo, timestamps.
- Essencial para validar Auto e reportar problemas sem telemetria.

---

## 5. Opções e recomendação

### Opção A — Mínima, universal
Estado partilhado + subtítulo/badge na notificação e Auto + badge no mini-player.
**Esforço:** S (1–2 dias). **Vantagem:** chega a todos os ambientes. **Limite:** pouca riqueza gráfica.

### Opção B — Rica no telemóvel/desktop
A + player completo com duas barras, fila, Definições com preview/teste, desktop e diagnóstico.
**Esforço:** M (3–5 dias). **Vantagem:** visibilidade real onde há UI. **Limite:** Auto continua texto/artwork.

### Opção C — Avançada
B + artwork composto/animado no Auto, widget/quick settings, PWA.
**Esforço:** L (5–8 dias + validação). **Limite:** plataformas restringem animação; risco de churn/bateria.

**Recomendação:** **A + B**. No Auto, aceitar a limitação e usar **subtitle + artwork com badge**; não tentar um envelope no carro. C fica para depois da validação em dispositivo.

---

## 6. Plano faseado

1. **Fase 1 (estado + telemóvel):** `CrossfadeUiState`, player completo, mini-player, Definições (estado/preview), badge de fallback. Testes de UI/estado.
2. **Fase 2 (notificação + Auto):** subtitle/badge, artwork composto, atualização só no início/fim; validação com DHU e logcat.
3. **Fase 3 (fila + desktop + diagnóstico):** indicadores na fila, visualizador desktop, trace local.
4. **Fase 4 (opcional):** widgets/quick settings, PWA.

**Critérios de aceitação:**
- Em todos os ambientes, o utilizador consegue distinguir **Off / Fade / Crossfade verdadeiro / Fallback**.
- Auto mostra pelo menos “Crossfade: A → B” ou badge no artwork durante a sobreposição.
- Nenhuma barra de progresso é falseada.
- Sem atualizações de metadata em excesso; sem regressão de bateria.
- Acessibilidade: texto, não só cor; respeitar reduzir movimento.
- Testes: estado puro no shared; UI tests; validação manual em telemóvel, Auto (DHU/head-unit) e desktop.

---

## 7. Riscos

- **Auto:** templates podem ignorar atualizações de metadata durante a reprodução; o artwork pode ser a única via. Validar cedo.
- **Churn de artwork/notificação:** limitar a início/fim; cachear imagens.
- **Bateria/CPU:** não animar no serviço; animar na UI a partir de timestamps.
- **Sobreposição de estados:** fallback deve ser explícito para não parecer “verdadeiro”.
- **Acessibilidade e distração:** Auto sem animação; texto curto.
- **Localização:** strings EN/PT e placeholders.
- **Reinício do serviço:** o toggle verdadeiro continua a exigi-lo; a UI deve indicar.
