package app.spotygram

import java.util.Locale

enum class MoodContinuationMode(val key: String) {
    OFF("off"),
    PROMPT("prompt"),
    ALWAYS("always");

    companion object {
        const val PREF_KEY = "mood_continuation_mode"
        val DEFAULT = ALWAYS

        /**
         * Resolves a stored mode key. All enum keys ("off", "prompt", "always") are accepted
         * case-insensitively after trimming; missing, blank, corrupt or unknown values fall
         * back to [DEFAULT] ([ALWAYS]).
         */
        fun fromKey(value: String?): MoodContinuationMode {
            val normalized = value?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.key == normalized } ?: DEFAULT
        }
    }
}

data class MoodQueueAppend(
    val ids: List<String>,
    val path: List<Int>,
    val appendedStartIndex: Int,
    val appendedIndices: List<Int>,
)

/**
 * Pure queue extension helper. [path] must be a complete permutation of [ids] (an empty path
 * is valid only for an empty queue). [extensionIds] must be non-empty, non-blank, unique and
 * absent from [ids]. Existing IDs and path positions are preserved; the new path appends the
 * new indices in extension order, keeping a valid permutation for ORDERED, SHUFFLE and
 * REVERSED paths. Returns null for invalid input. Inputs are never mutated.
 */
fun appendMoodContinuation(
    ids: List<String>,
    path: List<Int>,
    extensionIds: List<String>,
): MoodQueueAppend? {
    if (extensionIds.isEmpty()) return null
    if (extensionIds.any { it.isBlank() }) return null
    val existingIds = ids.toSet()
    val seenExtension = HashSet<String>()
    for (id in extensionIds) {
        if (id in existingIds || !seenExtension.add(id)) return null
    }
    if (path.size != ids.size) return null
    val seenPath = HashSet<Int>()
    for (index in path) {
        if (index !in ids.indices) return null
        if (!seenPath.add(index)) return null
    }
    val start = ids.size
    val appendedIndices = (start until start + extensionIds.size).toList()
    return MoodQueueAppend(
        ids = ids.toList() + extensionIds,
        path = path.toList() + appendedIndices,
        appendedStartIndex = start,
        appendedIndices = appendedIndices,
    )
}
