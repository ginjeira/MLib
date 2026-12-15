package app.spotygram

import java.io.File

enum class LibraryRemovalKind {
    IMPORTED,
    GHOST_IMPORTED,
    LOCAL_COPY,
    STREAM_ONLY,
    PROFILE,
    INVALID,
}

data class LibraryRemovalClassification(
    val track: Track,
    val kind: LibraryRemovalKind,
    val reason: String = "",
)

data class TelegramRemovalTarget(val chatId: Long, val messageId: Long)

data class LibraryRemovalItem(
    val track: Track,
    val kind: LibraryRemovalKind,
    val targets: List<TelegramRemovalTarget> = emptyList(),
)

data class LibraryRemovalFailure(
    val trackIds: List<String>,
    val titles: List<String>,
    val reason: String,
    val message: String = "",
) {
    val trackId: String get() = trackIds.firstOrNull().orEmpty()
    val title: String get() = titles.firstOrNull().orEmpty()
    val ids: List<String> get() = trackIds
    val code: String get() = reason
    val detail: String get() = message
}

data class LibraryRemovalSkip(
    val trackIds: List<String>,
    val titles: List<String>,
    val reason: String,
    val message: String = "",
) {
    val trackId: String get() = trackIds.firstOrNull().orEmpty()
    val title: String get() = titles.firstOrNull().orEmpty()
    val ids: List<String> get() = trackIds
    val code: String get() = reason
    val detail: String get() = message
}

/**
 * Result of a full library removal. Counts only completed work:
 * - [libraryRemoved] is the total number of rows hard-deleted with a permanent tombstone.
 * - [importedDeleted], [copiesRemoved] and [streamOnlyRemoved] split rows by classification;
 *   profile rows are included in [libraryRemoved] (not in the local-copy/stream buckets).
 * - [telegramMessagesDeleted] counts actual DELETED outcomes only (ALREADY_GONE is success
 *   but is not counted as deleted).
 * - [profileAudioRemoved] counts actual DELETED own-profile audio outcomes only.
 */
data class LibraryRemovalSummary(
    val libraryRemoved: Int = 0,
    val importedDeleted: Int = 0,
    val copiesRemoved: Int = 0,
    val streamOnlyRemoved: Int = 0,
    val telegramMessagesDeleted: Int = 0,
    val profileAudioRemoved: Int = 0,
    val failed: List<LibraryRemovalFailure> = emptyList(),
    val skipped: List<LibraryRemovalSkip> = emptyList(),
    val removedTrackIds: List<String> = emptyList(),
) {
    val hasFailures: Boolean get() = failed.isNotEmpty()
    val successIds: List<String> get() = removedTrackIds
    val removedIds: List<String> get() = removedTrackIds
    val failedIds: List<String> get() = failed.flatMap { it.trackIds }.distinct()
    val skippedIds: List<String> get() = skipped.flatMap { it.trackIds }.distinct()

    companion object {
        val EMPTY = LibraryRemovalSummary()
    }
}

data class LibraryRemovalPlan(
    val items: List<LibraryRemovalItem>,
    val skipped: List<LibraryRemovalSkip>,
    val targets: Map<Long, List<Long>>,
) {
    val imported: List<LibraryRemovalItem>
        get() =
            items.filter {
                it.kind == LibraryRemovalKind.IMPORTED ||
                    it.kind == LibraryRemovalKind.GHOST_IMPORTED
            }
    val copies: List<LibraryRemovalItem>
        get() = items.filter { it.kind == LibraryRemovalKind.LOCAL_COPY }
    val streamOnly: List<LibraryRemovalItem>
        get() = items.filter { it.kind == LibraryRemovalKind.STREAM_ONLY }
    val profiles: List<LibraryRemovalItem>
        get() = items.filter { it.kind == LibraryRemovalKind.PROFILE }
    val isEmpty: Boolean get() = items.isEmpty()
}

/**
 * Pure classification and target planning for full library removal plus optional Telegram
 * source-chat deletion. Filesystem existence is injected so planning stays testable and never
 * touches the network.
 */
object LibraryRemoval {
    fun classify(
        track: Track,
        exists: (String) -> Boolean = { it.isNotBlank() && File(it).exists() },
    ): LibraryRemovalClassification =
        when {
            track.id.isBlank() ->
                LibraryRemovalClassification(
                    track,
                    LibraryRemovalKind.INVALID,
                    LocalRemovalReason.INVALID_TRACK,
                )
            track.path.contains('\u0000') ->
                LibraryRemovalClassification(
                    track,
                    LibraryRemovalKind.INVALID,
                    LocalRemovalReason.INVALID_PATH,
                )
            track.profileUserId != 0L ->
                LibraryRemovalClassification(track, LibraryRemovalKind.PROFILE)
            track.imported -> {
                val path = track.path
                if (path.isBlank() || !exists(path))
                    LibraryRemovalClassification(
                        track,
                        LibraryRemovalKind.GHOST_IMPORTED,
                        LocalRemovalReason.GHOST_IMPORTED,
                    )
                else LibraryRemovalClassification(track, LibraryRemovalKind.IMPORTED)
            }
            track.path.isNotBlank() ->
                LibraryRemovalClassification(track, LibraryRemovalKind.LOCAL_COPY)
            else ->
                LibraryRemovalClassification(
                    track,
                    LibraryRemovalKind.STREAM_ONLY,
                    LocalRemovalReason.STREAM_ONLY,
                )
        }

    /**
     * Builds deduplicated Telegram message targets for a track. Provenance/source comes before
     * the stored destination so deterministic deletion starts at the origin. The bot chat and
     * CloudSync storage chats are never targeted. Profile and imported tracks have no chat
     * targets (profile audio uses the dedicated profile API).
     */
    fun telegramTargets(
        track: Track,
        botChatId: Long = 0L,
        storageChatIds: Set<Long> = emptySet(),
    ): List<TelegramRemovalTarget> {
        if (track.profileUserId != 0L || track.imported) return emptyList()
        val result = LinkedHashSet<TelegramRemovalTarget>()
        fun add(chatId: Long, messageId: Long) {
            if (messageId <= 0L) return
            if (TelegramDeletionRules.isProtectedChat(chatId, storageChatIds, botChatId)) return
            result += TelegramRemovalTarget(chatId, messageId)
        }
        add(track.originChatId, track.originMessageId)
        add(track.chatId, track.messageId)
        return result.toList()
    }

    fun plan(
        tracks: List<Track>,
        exists: (String) -> Boolean = { it.isNotBlank() && File(it).exists() },
        botChatId: Long = 0L,
        storageChatIds: Set<Long> = emptySet(),
    ): LibraryRemovalPlan {
        val items = mutableListOf<LibraryRemovalItem>()
        val skipped = mutableListOf<LibraryRemovalSkip>()
        val seen = HashSet<String>()
        for (track in tracks) {
            if (track.id.isNotBlank() && !seen.add(track.id)) {
                skipped += skip(track, LocalRemovalReason.DUPLICATE, "Duplicate track id")
                continue
            }
            val classified = classify(track, exists)
            if (classified.kind == LibraryRemovalKind.INVALID) {
                skipped +=
                    skip(
                        track,
                        classified.reason.ifBlank { LocalRemovalReason.INVALID_TRACK },
                        invalidDetail(classified.reason),
                    )
                continue
            }
            items +=
                LibraryRemovalItem(
                    track = track,
                    kind = classified.kind,
                    targets = telegramTargets(track, botChatId, storageChatIds),
                )
        }
        val grouped = LinkedHashMap<Long, MutableList<Long>>()
        val seenTargets = HashSet<TelegramRemovalTarget>()
        for (item in items) {
            for (target in item.targets) {
                if (!seenTargets.add(target)) continue
                grouped.getOrPut(target.chatId) { mutableListOf() } += target.messageId
            }
        }
        return LibraryRemovalPlan(
            items = items,
            skipped = skipped,
            targets = grouped.mapValues { it.value.toList() },
        )
    }

    fun outcomeReason(outcome: TelegramDeleteOutcome): String =
        when (outcome) {
            TelegramDeleteOutcome.DELETED,
            TelegramDeleteOutcome.ALREADY_GONE -> ""
            TelegramDeleteOutcome.FAILED_PERMISSION -> LocalRemovalReason.TELEGRAM_PERMISSION
            TelegramDeleteOutcome.FAILED_FLOOD -> LocalRemovalReason.TELEGRAM_FLOOD
            TelegramDeleteOutcome.FAILED_OFFLINE -> LocalRemovalReason.TELEGRAM_OFFLINE
            TelegramDeleteOutcome.FAILED_OTHER -> LocalRemovalReason.TELEGRAM_OTHER
        }

    fun detail(reason: String, message: String = ""): String {
        if (message.isNotEmpty() && message.all { it.code in 32..126 || it == '\t' }) return message
        return when (reason) {
            LocalRemovalReason.STREAM_ONLY -> "Stream-only track"
            LocalRemovalReason.INVALID_TRACK -> "Invalid track"
            LocalRemovalReason.INVALID_PATH -> "Invalid track path"
            LocalRemovalReason.DUPLICATE -> "Duplicate track id"
            LocalRemovalReason.GHOST_IMPORTED -> "Imported track has no local audio"
            LocalRemovalReason.PATH_OUTSIDE_IMPORTS ->
                "Imported audio path is outside the app imports directory"
            LocalRemovalReason.AUDIO_DELETE_FAILED -> "Imported audio could not be deleted"
            LocalRemovalReason.FILE_DELETE_FAILED -> "Local copy could not be deleted"
            LocalRemovalReason.FILE_IN_USE -> "Local copy is in use"
            LocalRemovalReason.LIBRARY_DELETE_FAILED -> "Library row could not be deleted"
            LocalRemovalReason.TELEGRAM_PERMISSION -> "Telegram denied message deletion"
            LocalRemovalReason.TELEGRAM_FLOOD -> "Telegram rate limit prevented deletion"
            LocalRemovalReason.TELEGRAM_OFFLINE -> "Telegram is offline"
            LocalRemovalReason.TELEGRAM_OTHER -> "Telegram message deletion failed"
            LocalRemovalReason.PROFILE_NOT_OWNER -> "Profile audio belongs to another user"
            else -> "Library removal failed"
        }
    }

    fun failure(track: Track, reason: String, message: String = ""): LibraryRemovalFailure =
        LibraryRemovalFailure(
            trackIds = listOf(track.id),
            titles = listOf(track.title),
            reason = reason,
            message = detail(reason, message),
        )

    fun skip(track: Track, reason: String, message: String = ""): LibraryRemovalSkip =
        LibraryRemovalSkip(
            trackIds = listOf(track.id),
            titles = listOf(track.title),
            reason = reason,
            message = detail(reason, message),
        )

    private fun invalidDetail(reason: String): String =
        when (reason) {
            LocalRemovalReason.INVALID_PATH -> "Invalid track path"
            else -> "Invalid track"
        }
}
