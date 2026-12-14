package com.example.notifwatch.data

import com.example.notifwatch.telegram.TelegramChat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** How a status line is shown: grey information, green OK, red problem that needs the user. */
enum class StatusLevel { INFO, OK, PROBLEM }

/** One MQTT connection or Telegram bot that MONITOR runs, as shown on the main screen. */
data class LinkStatus(
    /** Internal id, unique while the connection runs. */
    val id: String,
    /** It belongs to the main settings (used by the rules that keep the defaults). */
    val isMain: Boolean,
    /** The rules that use it. */
    val ruleNames: List<String>,
    val level: StatusLevel = StatusLevel.INFO,
    val text: String = "",
)

/** A snapshot of what the background parts are doing right now. */
data class LiveStatus(
    val mqtt: List<LinkStatus> = emptyList(),
    val telegram: List<LinkStatus> = emptyList(),
    /** Bots MONITOR is reading now (public bot ids): a test must not read them at the same time. */
    val pollingBotIds: Set<Long> = emptySet(),
    /** Latest message from an allowed chat (memory only). */
    val telegramLastMessage: String = "",
    /** Latest chat that wrote to the main bot but is not allowed yet; the screen offers to allow it. */
    val telegramUnknownChat: TelegramChat? = null,
    /** Result of the latest rule action (sent, failed, skipped). */
    val lastAction: String = "",
    val serviceRunning: Boolean = false,
    /** An alarm is sounding or vibrating now; the alarm screen closes itself when this turns false. */
    val alarmRinging: Boolean = false,
    val listenerConnected: Boolean = false,
)

/**
 * Live status for the main screen. Memory only (lost when the process ends) and free of secrets.
 * Thread-safe: written from the listener, MQTT, Telegram and main threads.
 */
class RuntimeStatus {

    private val _live = MutableStateFlow(LiveStatus())
    val live: StateFlow<LiveStatus> = _live.asStateFlow()

    val isServiceRunning: Boolean get() = _live.value.serviceRunning

    /** Replaces the list of MQTT connections; a connection that stays keeps its status line. */
    fun setMqttLinks(links: List<LinkStatus>) = _live.update { it.copy(mqtt = merge(it.mqtt, links)) }

    /** Replaces the list of bots; a bot that stays keeps its status line. */
    fun setTelegramLinks(links: List<LinkStatus>, pollingBotIds: Set<Long>) =
        _live.update { it.copy(telegram = merge(it.telegram, links), pollingBotIds = pollingBotIds) }

    /** Updates the status line of MQTT connection [id]; ignored once that connection has stopped. */
    fun setMqtt(id: String, level: StatusLevel, text: String) =
        _live.update { it.copy(mqtt = it.mqtt.map { link -> if (link.id == id) link.copy(level = level, text = text) else link }) }

    /** Updates the status line of bot [id]; ignored once that bot has stopped. */
    fun setTelegram(id: String, level: StatusLevel, text: String) =
        _live.update { it.copy(telegram = it.telegram.map { link -> if (link.id == id) link.copy(level = level, text = text) else link }) }

    fun setTelegramLastMessage(text: String) = _live.update { it.copy(telegramLastMessage = text) }
    fun setTelegramUnknownChat(chat: TelegramChat?) = _live.update { it.copy(telegramUnknownChat = chat) }
    fun setLastAction(text: String) = _live.update { it.copy(lastAction = text) }
    fun setServiceRunning(running: Boolean) = _live.update { it.copy(serviceRunning = running) }
    fun setAlarmRinging(ringing: Boolean) = _live.update { it.copy(alarmRinging = ringing) }
    fun setListenerConnected(connected: Boolean) = _live.update { it.copy(listenerConnected = connected) }

    fun clearConnections() = _live.update {
        it.copy(mqtt = emptyList(), telegram = emptyList(), pollingBotIds = emptySet(), telegramLastMessage = "", telegramUnknownChat = null)
    }

    private fun merge(old: List<LinkStatus>, new: List<LinkStatus>): List<LinkStatus> {
        val oldById = old.associateBy { it.id }
        return new.map { link -> oldById[link.id]?.let { link.copy(level = it.level, text = it.text) } ?: link }
    }
}
