package com.example.notifwatch.telegram

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Parses Bot API answers (`{"ok": true, "result": ...}` or `{"ok": false, "error_code": ...}`).
 * Pure functions, unit-tested on the computer. Answers are untrusted input: every field is optional
 * here and a malformed answer becomes an error, never a crash.
 */
internal object TelegramJson {

    /** Splits an answer into its result or its error. */
    fun <T> parse(body: String, readResult: (Any?) -> T): TelegramResult<T> = try {
        val root = JSONObject(body)
        if (root.optBoolean("ok", false)) {
            TelegramResult.Success(readResult(root.opt("result")))
        } else {
            val retryAfter = root.optJSONObject("parameters")?.optInt("retry_after", 0)?.takeIf { it > 0 }
            TelegramResult.ApiError(
                code = root.optInt("error_code", 0),
                description = root.optString("description", "").take(MAX_DESCRIPTION_LENGTH),
                retryAfterSeconds = retryAfter,
            )
        }
    } catch (e: JSONException) {
        TelegramResult.NetworkError(UNEXPECTED_ANSWER)
    } catch (e: ClassCastException) {
        TelegramResult.NetworkError(UNEXPECTED_ANSWER)
    }

    /** getMe: the bot's @username (or its first name when it has none). */
    fun readBotName(result: Any?): String {
        val bot = result as? JSONObject ?: throw JSONException("no bot object")
        val username = bot.optString("username", "")
        return if (username.isNotEmpty()) "@$username" else bot.optString("first_name", "")
    }

    /**
     * getUpdates: text messages of "message" and "channel_post" updates. [currentOffset] advances past
     * every update, also those without text, so each one is confirmed exactly once.
     */
    fun readUpdates(result: Any?, currentOffset: Long): TelegramUpdateBatch {
        val updates = result as? JSONArray ?: throw JSONException("no update list")
        var nextOffset = currentOffset
        val messages = ArrayList<TelegramMessage>(updates.length())
        for (i in 0 until updates.length()) {
            val update = updates.optJSONObject(i) ?: continue
            val updateId = update.optLong("update_id", -1)
            if (updateId >= nextOffset) nextOffset = updateId + 1
            val message = update.optJSONObject("message") ?: update.optJSONObject("channel_post") ?: continue
            val chat = message.optJSONObject("chat") ?: continue
            if (!chat.has("id")) continue
            val text = message.optString("text", "").ifEmpty { message.optString("caption", "") }
            if (text.isEmpty()) continue
            messages.add(
                TelegramMessage(
                    chat = TelegramChat(id = chat.getLong("id"), title = chatTitle(chat)),
                    text = text,
                    dateSeconds = message.optLong("date", 0),
                )
            )
        }
        return TelegramUpdateBatch(messages, nextOffset)
    }

    private fun chatTitle(chat: JSONObject): String {
        val title = chat.optString("title", "")
        if (title.isNotEmpty()) return title
        val name = listOf(chat.optString("first_name", ""), chat.optString("last_name", ""))
            .filter { it.isNotEmpty() }
            .joinToString(" ")
        if (name.isNotEmpty()) return name
        val username = chat.optString("username", "")
        return if (username.isNotEmpty()) "@$username" else chat.optLong("id").toString()
    }

    private const val MAX_DESCRIPTION_LENGTH = 300
    private const val UNEXPECTED_ANSWER = "Unexpected answer from Telegram"
}
