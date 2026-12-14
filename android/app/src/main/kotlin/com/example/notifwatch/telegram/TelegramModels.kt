package com.example.notifwatch.telegram

/** A chat the bot received a message from: a private chat, a group or a channel. */
data class TelegramChat(val id: Long, val title: String)

/** One incoming text message (or media caption) seen by the bot. */
data class TelegramMessage(
    val chat: TelegramChat,
    val text: String,
    /** When Telegram received the message, Unix time in seconds. */
    val dateSeconds: Long,
)

/** One answer of getUpdates: the text messages it held and the offset that confirms all of them. */
data class TelegramUpdateBatch(val messages: List<TelegramMessage>, val nextOffset: Long)

sealed interface TelegramResult<out T> {
    data class Success<T>(val value: T) : TelegramResult<T>

    /** Telegram answered and refused (`ok: false`), for example 401 for a wrong token. */
    data class ApiError(val code: Int, val description: String, val retryAfterSeconds: Int?) : TelegramResult<Nothing>

    /** No usable answer: no network, timeout, TLS failure or an unexpected reply. */
    data class NetworkError(val message: String) : TelegramResult<Nothing>
}

/**
 * Formats the Bot API accepts, checked before anything is stored or sent. The token becomes part of
 * the request URL, so only the documented characters are allowed in it.
 */
object TelegramFormat {

    /** Bot API limit for one message: 1 to 4096 characters. */
    const val MAX_MESSAGE_LENGTH = 4096

    // "<bot id>:<secret>" as issued by @BotFather.
    private val TOKEN = Regex("^[0-9]{5,16}:[A-Za-z0-9_-]{30,64}$")
    private val NUMERIC_CHAT_ID = Regex("^-?[0-9]{1,20}$")
    private val CHANNEL_NAME = Regex("^@[A-Za-z][A-Za-z0-9_]{3,31}$")

    fun isValidToken(token: String): Boolean = TOKEN.matches(token)

    /** The bot's own id, the public number before ':' in its token; null for an invalid token. */
    fun botId(token: String): Long? = if (isValidToken(token)) token.substringBefore(':').toLongOrNull() else null

    /** A chat a message can be sent to: a numeric chat id or a public @channel name. */
    fun isValidChatTarget(chat: String): Boolean =
        NUMERIC_CHAT_ID.matches(chat) || CHANNEL_NAME.matches(chat)

    /** Parses "123, -100456" into ids; entries that are not numeric chat ids are dropped. */
    fun parseChatIds(text: String): List<Long> =
        chatIdEntries(text)
            .filter { NUMERIC_CHAT_ID.matches(it) }
            .mapNotNull { it.toLongOrNull() }
            .distinct()

    /** True when [text] holds an entry that is not a numeric chat id (such as a @name). */
    fun hasInvalidChatIds(text: String): Boolean =
        chatIdEntries(text).any { !NUMERIC_CHAT_ID.matches(it) || it.toLongOrNull() == null }

    private fun chatIdEntries(text: String): List<String> =
        text.split(',', ' ', '\n', ';').map { it.trim() }.filter { it.isNotEmpty() }

    /** Cuts [text] to the Bot API limit. */
    fun fitMessage(text: String): String =
        if (text.length <= MAX_MESSAGE_LENGTH) text else text.take(MAX_MESSAGE_LENGTH - 1) + "…"
}
