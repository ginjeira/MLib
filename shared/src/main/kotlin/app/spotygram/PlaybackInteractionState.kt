package app.spotygram

/** User-initiated mix/quick-next interaction kind. */
enum class PlaybackInteractionKind {
    MANUAL_MIX,
    QUICK_MIX_NEXT,
}

/**
 * Observable state of the user's pending/running Mix or quick-Next interaction. Published as a
 * StateFlow by [SpotygramApp] and [PlaybackQueue] so the UI never polls ad-hoc flags.
 */
sealed interface PlaybackInteractionState {
    val isPending: Boolean get() = false
    val isRunning: Boolean get() = false
    val isFailed: Boolean get() = false

    data object Idle : PlaybackInteractionState

    data class Pending(
        val kind: PlaybackInteractionKind,
        val outgoingId: String,
        val incomingId: String,
        /** Wall-clock deadline in milliseconds for the bounded incoming-ready wait. */
        val deadlineMs: Long,
    ) : PlaybackInteractionState {
        override val isPending: Boolean get() = true
    }

    data class Running(
        val kind: PlaybackInteractionKind,
        val outgoingId: String,
        val incomingId: String,
    ) : PlaybackInteractionState {
        override val isRunning: Boolean get() = true
    }

    data class Failed(
        val kind: PlaybackInteractionKind,
        val outgoingId: String,
        val incomingId: String,
        val reason: String,
    ) : PlaybackInteractionState {
        override val isFailed: Boolean get() = true
    }
}

enum class MixButtonVisual {
    HIDDEN,
    MIX,
    FINISH,
    PREPARING,
    FAILED,
}

data class MixButtonUiState(
    val visual: MixButtonVisual,
    val labelRes: Int,
    val descriptionRes: Int,
    val showSpinner: Boolean,
    val enabled: Boolean,
)

/** Shared enabled predicate for the cue card and transport Mix button. */
fun mixActionEnabled(
    canMixNext: Boolean,
    mixActive: Boolean,
    interaction: PlaybackInteractionState,
): Boolean = canMixNext || mixActive || interaction.isPending || interaction.isFailed

/**
 * Presentation policy for the transport Mix button shared by the player screen and tests.
 * Pending and failed interactions stay visible and actionable so a second tap can resolve them.
 */
fun mixButtonUiState(
    canMixNext: Boolean,
    mixActive: Boolean,
    interaction: PlaybackInteractionState,
): MixButtonUiState =
    when {
        mixActive ->
            MixButtonUiState(
                visual = MixButtonVisual.FINISH,
                labelRes = R.string.mix_finish,
                descriptionRes = R.string.mix_finish_description,
                showSpinner = false,
                enabled = true,
            )
        interaction.isPending ->
            MixButtonUiState(
                visual = MixButtonVisual.PREPARING,
                labelRes = R.string.mix_preparing,
                descriptionRes = R.string.mix_preparing_description,
                showSpinner = true,
                enabled = true,
            )
        interaction.isFailed ->
            MixButtonUiState(
                visual = MixButtonVisual.FAILED,
                labelRes = R.string.mix_failed,
                descriptionRes = R.string.mix_failed_description,
                showSpinner = false,
                enabled = true,
            )
        canMixNext ->
            MixButtonUiState(
                visual = MixButtonVisual.MIX,
                labelRes = R.string.mix_next_now,
                descriptionRes = R.string.mix_next_now_description,
                showSpinner = false,
                enabled = true,
            )
        else ->
            MixButtonUiState(
                visual = MixButtonVisual.HIDDEN,
                labelRes = R.string.mix_next_now,
                descriptionRes = R.string.mix_next_now_description,
                showSpinner = false,
                enabled = false,
            )
    }
