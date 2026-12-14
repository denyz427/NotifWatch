package com.example.notifwatch.telegram

import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Minimal Telegram Bot API client over HTTPS (https://core.telegram.org/bots/api). All calls block:
 * use a background thread. Parameters go in a POST body, never in the URL, so message texts do not
 * end up in proxy logs. The token is part of the URL path (the API requires it): it is validated by
 * [TelegramFormat] before use and removed from every error text, so it never appears on screen.
 *
 * @throws IllegalArgumentException when [token] is not a valid bot token.
 */
class TelegramApi(private val token: String) {

    init {
        require(TelegramFormat.isValidToken(token)) { "invalid bot token" }
    }

    @Volatile private var activeConnection: HttpURLConnection? = null

    fun getMe(): TelegramResult<String> =
        call("getMe", emptyMap(), DEFAULT_READ_TIMEOUT_MS) { TelegramJson.readBotName(it) }

    /**
     * Long polling: waits up to [timeoutSeconds] for new messages. Passing [offset] confirms every
     * update before it, so Telegram does not deliver it again.
     */
    fun getUpdates(offset: Long, timeoutSeconds: Int): TelegramResult<TelegramUpdateBatch> =
        call(
            method = "getUpdates",
            params = buildMap {
                if (offset > 0) put("offset", offset.toString())
                put("timeout", timeoutSeconds.toString())
                put("allowed_updates", ALLOWED_UPDATES)
            },
            readTimeoutMs = timeoutSeconds * 1000 + DEFAULT_READ_TIMEOUT_MS,
        ) { TelegramJson.readUpdates(it, offset) }

    /** Sends plain text (no Markdown or HTML parsing, so the text arrives exactly as written). */
    fun sendMessage(chatId: String, text: String): TelegramResult<Unit> =
        call(
            method = "sendMessage",
            params = mapOf("chat_id" to chatId, "text" to TelegramFormat.fitMessage(text)),
            readTimeoutMs = DEFAULT_READ_TIMEOUT_MS,
        ) { }

    /** Aborts the request in progress (used to stop long polling at once). Safe from any thread. */
    fun abort() {
        activeConnection?.disconnect()
    }

    private fun <T> call(
        method: String,
        params: Map<String, String>,
        readTimeoutMs: Int,
        readResult: (Any?) -> T,
    ): TelegramResult<T> {
        val connection = try {
            URL("$BASE_URL/bot$token/$method").openConnection() as HttpURLConnection
        } catch (e: IOException) {
            return TelegramResult.NetworkError(redact(e.message))
        }
        activeConnection = connection
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = readTimeoutMs
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            connection.outputStream.use { it.write(formBody(params).toByteArray(Charsets.UTF_8)) }

            val code = connection.responseCode
            // Error answers (4xx) carry their JSON in the error stream; reading inputStream would throw
            // an IOException whose message contains the URL, and so the token.
            val stream = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?: return TelegramResult.ApiError(code, "HTTP $code", null)
            TelegramJson.parse(stream.use(::readLimited), readResult)
        } catch (e: IOException) {
            TelegramResult.NetworkError(redact(e.message ?: e.javaClass.simpleName))
        } finally {
            connection.disconnect()
            if (activeConnection === connection) activeConnection = null
        }
    }

    private fun formBody(params: Map<String, String>): String =
        params.entries.joinToString("&") { (key, value) ->
            URLEncoder.encode(key, "UTF-8") + "=" + URLEncoder.encode(value, "UTF-8")
        }

    private fun readLimited(stream: InputStream): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            if (out.size() + count > MAX_ANSWER_BYTES) throw IOException("answer too large")
            out.write(buffer, 0, count)
        }
        return out.toString("UTF-8")
    }

    private fun redact(text: String?): String = (text ?: "").replace(token, "<token>")

    private companion object {
        const val BASE_URL = "https://api.telegram.org"
        const val CONNECT_TIMEOUT_MS = 15_000
        const val DEFAULT_READ_TIMEOUT_MS = 20_000
        /** Generous for 100 text updates; protects memory from a broken or hostile answer. */
        const val MAX_ANSWER_BYTES = 2 * 1024 * 1024
        val ALLOWED_UPDATES: String = JSONArray(listOf("message", "channel_post")).toString()
    }
}
