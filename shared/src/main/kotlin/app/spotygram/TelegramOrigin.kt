package app.spotygram

import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/** Preference key storing the MCat bot chat id so deletion can exclude it. */
const val MUSIC_BOT_CHAT_ID_KEY = "music_bot_chat_id"

/**
 * Where the music originally lives, separate from the destination chat:message that
 * stores this library row. A username-only candidate still needs [resolveOriginLink]
 * before it can be persisted as [TelegramOriginLink.chatId].
 */
data class TelegramOriginLink(
    val chatId: Long = 0L,
    val username: String = "",
    val messageId: Long = 0L,
) {
    val hasMessageId: Boolean
        get() = messageId > 0L

    val hasChat: Boolean
        get() = chatId != 0L

    val hasUsername: Boolean
        get() = username.isNotEmpty()
}

private const val SUPERGROUP_CHAT_BASE = -1_000_000_000_000L
private const val MAX_JSON_INTEGER = 9_007_199_254_740_991L
private val internalTelegramLink =
    Regex("""(?i)(?:https?://)?(?:www\.)?(?:t\.me|telegram\.me)/c/(\d+)/(\d+)\b""")
private val publicTelegramLink =
    Regex("""(?i)(?:https?://)?(?:www\.)?(?:t\.me|telegram\.me)/([A-Za-z][A-Za-z0-9_]{2,31})/(\d+)\b""")
private val reservedPaths =
    setOf("c", "s", "joinchat", "addstickers", "addemoji", "addlist", "proxy", "socks", "share")

/**
 * Pure Telegram origin parser for TDLib and legacy message JSON. Forward origins are
 * authoritative; caption/text/link entities are a fallback. Users, hidden senders,
 * entries without a positive message id and [botChatId] itself are ignored.
 */
fun extractTelegramOrigin(message: JSONObject, botChatId: Long = 0L): TelegramOriginLink? {
    val originObjects = mutableListOf<JSONObject>()
    message.optJSONObject("forward_origin")?.let { originObjects += it }
    message.optJSONObject("forward_info")?.let { info ->
        info.optJSONObject("origin")?.let { originObjects += it }
        if (info.has("chat_id") || info.has("sender_chat_id")) originObjects += info
    }
    for (origin in originObjects) {
        val parsed = originFromObject(origin, botChatId)
        if (parsed != null) return parsed
    }
    legacyOrigin(message, botChatId)?.let { return it }

    val links = textOriginLinks(message)
    for (link in links) {
        if (link.chatId != 0L && link.chatId != botChatId && link.messageId > 0L) return link
    }
    return links.firstOrNull { link ->
        link.username.isNotEmpty() && link.messageId > 0L
    }
}

private fun originFromObject(origin: JSONObject, botChatId: Long): TelegramOriginLink? {
    val kind = origin.kind()
    if (
        kind == "messageOriginUser" ||
            kind == "messageOriginHiddenUser" ||
            kind == "messageOriginChat" && !origin.has("message_id")
    )
        return null
    val messageId = positiveLong(origin, "message_id", "forward_from_message_id") ?: return null
    val chatId =
        longValue(origin, "chat_id")
            ?.takeIf { it != 0L }
            ?: longValue(origin, "sender_chat_id")?.takeIf { it != 0L }
            ?: return null
    if (chatId == botChatId) return null
    return TelegramOriginLink(chatId = chatId, messageId = messageId)
}

private fun legacyOrigin(message: JSONObject, botChatId: Long): TelegramOriginLink? {
    val messageId =
        positiveLong(message, "forward_from_message_id", "forward_message_id")
            ?: message.optJSONObject("forward_from_chat")?.let {
                positiveLong(it, "message_id")
            }
            ?: return null
    val rawChat = message.opt("forward_from_chat") ?: return null
    val chatId =
        when (rawChat) {
            is JSONObject -> {
                val kind = rawChat.kind()
                if (kind == "messageOriginUser" || kind == "messageOriginHiddenUser") return null
                longValue(rawChat, "id")
                    ?: longValue(rawChat, "chat_id")
                    ?: longValue(rawChat, "sender_chat_id")
            }
            is Number -> rawChat.toLong()
            is String -> rawChat.toLongOrNull()
            else -> null
        }?.takeIf { it != 0L } ?: return null
    if (chatId == botChatId) return null
    return TelegramOriginLink(chatId = chatId, messageId = messageId)
}

private fun textOriginLinks(message: JSONObject): List<TelegramOriginLink> {
    val strings = ArrayList<String>()
    fun visitFormatted(value: JSONObject, depth: Int) {
        if (depth > 4) return
        when (val text = value.opt("text")) {
            is String -> if (text.isNotEmpty()) strings += text
            is JSONObject -> visitFormatted(text, depth + 1)
        }
        value.optJSONArray("entities")?.let { entities ->
            for (i in 0 until entities.length()) {
                val entity = entities.optJSONObject(i) ?: continue
                collectEntityUrls(entity, strings, 0)
            }
        }
    }
    fun visitContainer(container: JSONObject?) {
        if (container == null) return
        for (field in listOf("caption", "text", "messageText")) {
            when (val value = container.opt(field)) {
                is String -> if (value.isNotEmpty()) strings += value
                is JSONObject -> visitFormatted(value, 0)
            }
        }
        container.optJSONArray("entities")?.let { entities ->
            for (i in 0 until entities.length()) {
                val entity = entities.optJSONObject(i) ?: continue
                collectEntityUrls(entity, strings, 0)
            }
        }
    }
    visitContainer(message)
    visitContainer(message.optJSONObject("content"))

    val direct = mutableListOf<TelegramOriginLink>()
    val public = mutableListOf<TelegramOriginLink>()
    for (text in strings) {
        for (match in internalTelegramLink.findAll(text)) {
            val internal = match.groupValues[1].toLongOrNull() ?: continue
            val messageId = match.groupValues[2].toLongOrNull() ?: continue
            if (internal !in 1L..999_999_999_999L || messageId <= 0L || messageId > MAX_JSON_INTEGER)
                continue
            val chatId = SUPERGROUP_CHAT_BASE - internal
            direct += TelegramOriginLink(chatId = chatId, messageId = messageId)
        }
        for (match in publicTelegramLink.findAll(text)) {
            val username = match.groupValues[1]
            if (username.lowercase() in reservedPaths) continue
            val messageId = match.groupValues[2].toLongOrNull() ?: continue
            if (messageId <= 0L) continue
            public += TelegramOriginLink(username = username, messageId = messageId)
        }
    }
    return direct.distinct() + public.distinct()
}

private fun collectEntityUrls(value: JSONObject, output: MutableList<String>, depth: Int) {
    if (depth > 3) return
    for (key in value.keys()) {
        when (val child = value.opt(key)) {
            is String -> {
                if (key == "url" || key == "text" && child.contains("t.me", ignoreCase = true))
                    output += child
            }
            is JSONObject -> collectEntityUrls(child, output, depth + 1)
            is JSONArray -> {
                for (i in 0 until child.length()) {
                    child.optJSONObject(i)?.let { collectEntityUrls(it, output, depth + 1) }
                }
            }
        }
    }
}

private fun longValue(value: JSONObject, key: String): Long? {
    if (!value.has(key) || value.isNull(key)) return null
    return when (val raw = value.opt(key)) {
        is Number -> raw.toLong()
        is String -> raw.toLongOrNull()
        else -> null
    }
}

private fun positiveLong(value: JSONObject, vararg keys: String): Long? {
    for (key in keys) {
        val parsed = longValue(value, key) ?: continue
        if (parsed > 0L) return parsed
    }
    return null
}

/**
 * Best-effort resolution of a username link with a bounded TDLib request; failures and
 * timeouts yield null instead of failing the acquisition. The MCat bot chat is never
 * returned as a source origin.
 */
suspend fun Telegram.resolveOriginLink(
    link: TelegramOriginLink?,
    botChatId: Long = 0L,
    timeoutMs: Long = 4_000L,
): TelegramOriginLink? {
    if (link == null || link.messageId <= 0L) return null
    if (link.chatId != 0L) {
        if (link.chatId == botChatId) return null
        return link.copy(username = "")
    }
    if (link.username.isEmpty()) return null
    val chat =
        try {
            request(json("searchPublicChat", "username" to link.username), timeout = timeoutMs)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            return null
        }
    val chatId = longValue(chat, "id")?.takeIf { it != 0L } ?: return null
    if (chatId == botChatId) return null
    return link.copy(chatId = chatId, username = "")
}

suspend fun resolveTelegramOrigin(
    telegram: Telegram,
    message: JSONObject,
    botChatId: Long = 0L,
    timeoutMs: Long = 4_000L,
): TelegramOriginLink? =
    telegram.resolveOriginLink(
        extractTelegramOrigin(message, botChatId),
        botChatId = botChatId,
        timeoutMs = timeoutMs,
    )
