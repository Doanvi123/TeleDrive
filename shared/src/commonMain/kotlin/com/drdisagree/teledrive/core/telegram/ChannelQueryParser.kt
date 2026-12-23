package com.drdisagree.teledrive.core.telegram

sealed interface ChannelQuery {
    data class ChatId(val chatId: Long) : ChannelQuery
    data class SupergroupId(val supergroupId: Long) : ChannelQuery
    data class Username(val username: String) : ChannelQuery
    data class InviteLink(val url: String) : ChannelQuery
}

object ChannelQueryParser {

    private val usernamePattern = Regex("^[A-Za-z][A-Za-z0-9_]{3,}$")
    private val linkPrefix = Regex("^https?://(?:www\\.)?(?:t\\.me|telegram\\.me|telegram\\.dog)/", RegexOption.IGNORE_CASE)
    private val bareLinkPrefix = Regex("^(?:t\\.me|telegram\\.me|telegram\\.dog)/", RegexOption.IGNORE_CASE)

    fun parse(raw: String): ChannelQuery? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        if (trimmed.startsWith("tg://join?invite=", ignoreCase = true)) {
            val hash = trimmed.substringAfter("=", "").substringBefore('&').trim()
            return hash.takeIf { it.isNotEmpty() }?.let { ChannelQuery.InviteLink("https://t.me/+$it") }
        }

        val pathAfterHost = when {
            linkPrefix.containsMatchIn(trimmed) -> linkPrefix.replaceFirst(trimmed, "")
            bareLinkPrefix.containsMatchIn(trimmed) -> bareLinkPrefix.replaceFirst(trimmed, "")
            else -> null
        }

        if (pathAfterHost != null) {
            return parseLinkPath(pathAfterHost)
        }

        trimmed.toLongOrNull()?.let { number ->
            return if (number < 0) ChannelQuery.ChatId(number) else ChannelQuery.SupergroupId(number)
        }

        val candidate = trimmed.removePrefix("@")
        return if (usernamePattern.matches(candidate)) ChannelQuery.Username(candidate) else null
    }

    private fun parseLinkPath(path: String): ChannelQuery? {
        val clean = path.substringBefore('?').substringBefore('#').trim('/')
        if (clean.isEmpty()) return null

        if (clean.startsWith("+") && clean.length > 1) {
            return ChannelQuery.InviteLink("https://t.me/$clean")
        }

        val segments = clean.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return null

        if (segments[0].equals("joinchat", ignoreCase = true)) {
            val hash = segments.getOrNull(1) ?: return null
            return ChannelQuery.InviteLink("https://t.me/joinchat/$hash")
        }

        if (segments[0].equals("c", ignoreCase = true)) {
            val id = segments.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0 } ?: return null
            return ChannelQuery.SupergroupId(id)
        }

        val username = segments[0].removePrefix("@")
        return if (usernamePattern.matches(username)) ChannelQuery.Username(username) else null
    }

    fun supergroupIdFromChatId(chatId: Long): Long? =
        if (chatId <= SUPERGROUP_CHAT_OFFSET) {
            (SUPERGROUP_CHAT_OFFSET - chatId).takeIf { it > 0 }
        } else {
            null
        }

    fun chatIdFromSupergroupId(supergroupId: Long): Long = SUPERGROUP_CHAT_OFFSET - supergroupId

    private const val SUPERGROUP_CHAT_OFFSET = -1_000_000_000_000L
}
