package app.spotygram

data class RadioPlaylistEntry(
    val url: String,
    val name: String = "",
)

/**
 * Result of parsing a pasted M3U/PLS playlist. [skipped] counts non-HTTPS stream entries and
 * [errors] counts malformed/unsupported lines. Parsing is pure and never throws.
 */
data class RadioPlaylistParseResult(
    val entries: List<RadioPlaylistEntry> = emptyList(),
    val skipped: Int = 0,
    val errors: Int = 0,
) {
    val isEmpty: Boolean
        get() = entries.isEmpty()
}

/** Parses M3U/M3U8 and PLS text, keeping only HTTPS stream URLs and capping at [cap]. */
fun parseRadioPlaylist(text: String, cap: Int = RADIO_PLAYLIST_CAP): RadioPlaylistParseResult {
    val limit = cap.coerceAtLeast(0)
    val lines = text.removePrefix("\uFEFF").lineSequence().toList()
    val isPls =
        lines.any { it.trim().equals("[playlist]", ignoreCase = true) } ||
            lines.any { FILE_ENTRY.matches(it.trim()) }
    return if (isPls) parsePls(lines, limit) else parseM3u(lines, limit)
}

const val RADIO_PLAYLIST_CAP = 200

private val FILE_ENTRY = Regex("^File(\\d+)\\s*=\\s*(.*)$", RegexOption.IGNORE_CASE)
private val TITLE_ENTRY = Regex("^Title(\\d+)\\s*=\\s*(.*)$", RegexOption.IGNORE_CASE)

private fun parseM3u(lines: List<String>, limit: Int): RadioPlaylistParseResult {
    val entries = ArrayList<RadioPlaylistEntry>()
    var skipped = 0
    var errors = 0
    var pendingName = ""
    for (raw in lines) {
        val line = raw.trim()
        if (line.isEmpty()) continue
        if (line.startsWith("#EXTINF", ignoreCase = true)) {
            pendingName = line.substringAfter(',', "").trim()
            continue
        }
        if (line.startsWith("#")) continue
        if (entries.size >= limit) break
        if (!line.contains("://")) {
            errors += 1
            continue
        }
        if (!line.startsWith("https://", ignoreCase = true)) {
            skipped += 1
            pendingName = ""
            continue
        }
        entries += RadioPlaylistEntry(url = line, name = pendingName)
        pendingName = ""
    }
    return RadioPlaylistParseResult(entries, skipped, errors)
}

private fun parsePls(lines: List<String>, limit: Int): RadioPlaylistParseResult {
    val files = LinkedHashMap<Int, String>()
    val titles = HashMap<Int, String>()
    var errors = 0
    for (raw in lines) {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("[") || line.startsWith(";")) continue
        val file = FILE_ENTRY.find(line)
        if (file != null) {
            val index = file.groupValues[1].toIntOrNull() ?: continue
            files[index] = file.groupValues[2].trim()
            continue
        }
        val title = TITLE_ENTRY.find(line)
        if (title != null) {
            val index = title.groupValues[1].toIntOrNull() ?: continue
            titles[index] = title.groupValues[2].trim()
            continue
        }
        if (!line.contains("=")) errors += 1
    }
    val entries = ArrayList<RadioPlaylistEntry>()
    var skipped = 0
    for ((index, url) in files.entries.sortedBy { it.key }) {
        if (entries.size >= limit) break
        if (!url.startsWith("https://", ignoreCase = true)) {
            skipped += 1
            continue
        }
        entries += RadioPlaylistEntry(url = url, name = titles[index].orEmpty())
    }
    return RadioPlaylistParseResult(entries, skipped, errors)
}
