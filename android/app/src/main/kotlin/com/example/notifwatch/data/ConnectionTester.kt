package com.example.notifwatch.data

import android.content.Context
import com.example.notifwatch.R
import com.example.notifwatch.mqtt.MqttDiagnosis
import com.example.notifwatch.mqtt.MqttNetwork
import com.example.notifwatch.telegram.TelegramApi
import com.example.notifwatch.telegram.TelegramChat
import com.example.notifwatch.telegram.TelegramResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Result of "Test bot": a readable report and the chats that wrote to the bot recently. */
data class TelegramTestResult(val report: String, val chats: List<TelegramChat>)

/** The "Test connection" and "Test bot" buttons: blocking network checks, run on the IO dispatcher. */
class ConnectionTester(context: Context) {

    private val context = context.applicationContext

    suspend fun diagnoseMqtt(
        host: String,
        port: Int,
        scheme: String,
        topic: String,
        user: String,
        password: String,
    ): MqttDiagnosis = withContext(Dispatchers.IO) {
        try {
            MqttNetwork.diagnose(context, host, port, scheme, topic, user, password)
        } catch (e: RuntimeException) {
            MqttDiagnosis(context.getString(R.string.mqtt_diag_crashed, MqttNetwork.describe(e)), null, false)
        }
    }

    /**
     * Checks [token] with getMe; with [readChats], lists chats from the bot's pending messages (no
     * offset is sent, so nothing is confirmed and MONITOR still receives them); sends a test message
     * to each chat in [sendTo].
     */
    suspend fun testTelegram(token: String, readChats: Boolean, sendTo: List<String>): TelegramTestResult =
        withContext(Dispatchers.IO) {
            val api = TelegramApi(token)
            val lines = ArrayList<String>()
            when (val me = api.getMe()) {
                is TelegramResult.Success -> lines += context.getString(R.string.telegram_test_bot_ok, me.value)
                is TelegramResult.ApiError ->
                    return@withContext TelegramTestResult(context.getString(R.string.telegram_test_failed, "${me.code} ${me.description}"), emptyList())
                is TelegramResult.NetworkError ->
                    return@withContext TelegramTestResult(context.getString(R.string.telegram_test_network, me.message), emptyList())
            }

            var chats = emptyList<TelegramChat>()
            if (readChats) {
                when (val updates = api.getUpdates(offset = 0, timeoutSeconds = 0)) {
                    is TelegramResult.Success -> {
                        chats = updates.value.messages.map { it.chat }.distinctBy { it.id }
                        lines += context.getString(if (chats.isEmpty()) R.string.telegram_test_no_chats else R.string.telegram_test_chats_found)
                    }
                    is TelegramResult.ApiError -> lines += context.getString(R.string.telegram_test_failed, "${updates.code} ${updates.description}")
                    is TelegramResult.NetworkError -> lines += context.getString(R.string.telegram_test_network, updates.message)
                }
            } else {
                lines += context.getString(R.string.telegram_test_polling)
            }

            for (chat in sendTo) {
                lines += when (val sent = api.sendMessage(chat, context.getString(R.string.telegram_test_message))) {
                    is TelegramResult.Success -> context.getString(R.string.telegram_test_sent, chat)
                    is TelegramResult.ApiError -> context.getString(R.string.telegram_test_send_failed, chat, "${sent.code} ${sent.description}")
                    is TelegramResult.NetworkError -> context.getString(R.string.telegram_test_send_failed, chat, sent.message)
                }
            }
            TelegramTestResult(lines.joinToString("\n"), chats)
        }
}
