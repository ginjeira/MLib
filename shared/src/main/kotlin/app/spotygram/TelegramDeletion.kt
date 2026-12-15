package app.spotygram

import java.util.Locale
import kotlinx.coroutines.TimeoutCancellationException

enum class TelegramDeleteOutcome {
    DELETED,
    ALREADY_GONE,
    FAILED_PERMISSION,
    FAILED_FLOOD,
    FAILED_OFFLINE,
    FAILED_OTHER,
}

internal object TelegramDeletionRules {
    const val MAX_MESSAGE_CHUNK = 100
    const val MAX_PREFLIGHT_MESSAGES = 12L

    fun isSuccess(outcome: TelegramDeleteOutcome): Boolean =
        outcome == TelegramDeleteOutcome.DELETED || outcome == TelegramDeleteOutcome.ALREADY_GONE

    fun chunkMessageIds(ids: Collection<Long>, chunkSize: Int = MAX_MESSAGE_CHUNK): List<List<Long>> {
        val limit = chunkSize.coerceIn(1, MAX_MESSAGE_CHUNK)
        val unique = ids.filter { it > 0L }.distinct()
        return if (unique.isEmpty()) emptyList() else unique.chunked(limit)
    }

    /** Deduplicates message ids and splits each chat into bounded TDLib delete batches. */
    fun groupTargets(
        targets: Map<Long, List<Long>>,
        chunkSize: Int = MAX_MESSAGE_CHUNK,
    ): List<Pair<Long, List<Long>>> =
        targets.entries.flatMap { (chatId, messageIds) ->
            if (chatId == 0L) emptyList()
            else chunkMessageIds(messageIds, chunkSize).map { chatId to it }
        }

    fun classifyError(code: Int, message: String): TelegramDeleteOutcome {
        val text = message.lowercase(Locale.ROOT)
        if (
            code == 429 ||
                code == 420 ||
                text.contains("flood_wait") ||
                text.contains("flood wait") ||
                text.contains("retry after") ||
                text.contains("too many requests")
        )
            return TelegramDeleteOutcome.FAILED_FLOOD
        if (
            code == 408 ||
                text.contains("timeout") ||
                text.contains("timed out") ||
                text.contains("connection") ||
                text.contains("network") ||
                text.contains("offline") ||
                text.contains("not connected") ||
                text.contains("disconnected")
        )
            return TelegramDeleteOutcome.FAILED_OFFLINE
        if (
            code == 403 ||
                text.contains("forbidden") ||
                text.contains("not enough rights") ||
                text.contains("rights") ||
                text.contains("admin") ||
                text.contains("permission") ||
                text.contains("can't be deleted") ||
                text.contains("cannot be deleted") ||
                text.contains("cant be deleted") ||
                text.contains("not allowed") ||
                text.contains("delete_forbidden") ||
                text.contains("protected")
        )
            return TelegramDeleteOutcome.FAILED_PERMISSION
        if (
            text.contains("message not found") ||
                text.contains("message_not_found") ||
                text.contains("message_id_not_found") ||
                text.contains("message_id_invalid") ||
                text.contains("message id invalid") ||
                text.contains("message can't be found") ||
                text.contains("message cannot be found") ||
                text.contains("message doesn't exist") ||
                text.contains("message does not exist") ||
                text.contains("message is not found")
        )
            return TelegramDeleteOutcome.ALREADY_GONE
        return TelegramDeleteOutcome.FAILED_OTHER
    }

    fun classifyError(error: Throwable): TelegramDeleteOutcome =
        when (error) {
            is TelegramException -> classifyError(error.code, error.message.orEmpty())
            is TimeoutCancellationException -> TelegramDeleteOutcome.FAILED_OFFLINE
            else -> classifyError(0, error.message.orEmpty())
        }

    fun isUnsupportedMethod(error: Throwable): Boolean {
        val failure = error as? TelegramException ?: return false
        if (failure.code != 400) return false
        val text = failure.message.orEmpty().lowercase(Locale.ROOT)
        return text.contains("method not found") ||
            text.contains("unsupported") ||
            text.contains("can't parse") ||
            text.contains("cannot parse")
    }

    fun isProtectedChat(
        chatId: Long,
        storageChats: Set<Long>,
        botChatId: Long,
    ): Boolean =
        chatId == 0L || chatId in storageChats || (botChatId != 0L && chatId == botChatId)
}
