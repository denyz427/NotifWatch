package com.example.notifwatch.engine

import com.example.notifwatch.data.ConnectionSecrets
import com.example.notifwatch.data.MqttSettings
import com.example.notifwatch.data.TelegramSettings
import com.example.notifwatch.mqtt.MqttEndpoint
import com.example.notifwatch.rules.RuleMqtt
import com.example.notifwatch.rules.RuleTelegram
import com.example.notifwatch.telegram.TelegramFormat

/**
 * One connection to an MQTT broker: where, and with which login. Settings that resolve to the same
 * link share one connection. Never printed with its password.
 */
data class MqttLink(val endpoint: MqttEndpoint, val user: String, val password: String) {
    override fun toString(): String = "MqttLink(${endpoint.uri}, user=$user)"
}

/**
 * What one MQTT setting of a rule uses: its connection, its topic (listen: subscribed to; send:
 * published to; "" = none) and its shared secret.
 */
data class RuleMqttRoute(val link: MqttLink, val topic: String, val sharedSecret: String) {
    override fun toString(): String = "RuleMqttRoute($link, topic=$topic)"
}

/** A Telegram listen setting resolved: the bot and the chats whose messages may fire the rule. */
data class TelegramListenRoute(val token: String, val allowedChats: Set<Long>) {
    /** The bot's public id (part of [token]). */
    val botId: Long get() = TelegramFormat.botId(token) ?: 0L

    override fun toString(): String = "TelegramListenRoute(bot=$botId, chats=$allowedChats)"
}

/** A Telegram send setting resolved: the bot and the chats messages go to (empty: nowhere known). */
data class TelegramSendRoute(val token: String, val chats: List<String>) {
    val botId: Long get() = TelegramFormat.botId(token) ?: 0L

    override fun toString(): String = "TelegramSendRoute(bot=$botId, chats=$chats)"
}

/**
 * Works out what a rule's connection setting really uses: its own value for every field it sets,
 * the main MQTT or Telegram settings for every field it leaves empty (the topic of an MQTT send
 * setting: the rule's publish topic). One exception: the main username and password are used only
 * when the setting connects to the main broker's host, so another server never receives them.
 * Pure functions (no Android, no I/O), shared by MONITOR and the Test buttons, so a test checks
 * exactly what MONITOR will use.
 */
object ConnectionResolver {

    /** A listen setting; null when no broker is set, neither in the setting nor in the main settings. */
    fun mqttListen(setting: RuleMqtt, secrets: ConnectionSecrets, main: MqttSettings, mainSecrets: ConnectionSecrets): RuleMqttRoute? =
        mqtt(setting, secrets, main, mainSecrets, defaultTopic = main.topic)

    /** A send setting; its topic defaults to [rulePublishTopic]. Null when no broker is set anywhere. */
    fun mqttSend(
        setting: RuleMqtt,
        secrets: ConnectionSecrets,
        rulePublishTopic: String,
        main: MqttSettings,
        mainSecrets: ConnectionSecrets,
    ): RuleMqttRoute? = mqtt(setting, secrets, main, mainSecrets, defaultTopic = rulePublishTopic)

    private fun mqtt(
        setting: RuleMqtt,
        secrets: ConnectionSecrets,
        main: MqttSettings,
        mainSecrets: ConnectionSecrets,
        defaultTopic: String,
    ): RuleMqttRoute? {
        val mainEndpoint = MqttEndpoint.parse(main.broker, main.port, main.scheme)
        val ownBroker = setting.broker.trim()
        val ownPort = setting.port.takeIf { it in 1..65535 }

        val endpoint = if (ownBroker.isNotEmpty()) {
            // A type set by the setting: chosen, or written in its address (wss://…).
            val ownScheme = setting.scheme.takeIf { it in MqttEndpoint.SCHEMES } ?: MqttEndpoint.schemeIn(ownBroker)
            val port = ownPort ?: if (ownScheme != null) MqttEndpoint.defaultPort(ownScheme) else mainEndpoint.port
            MqttEndpoint.parse(ownBroker, port, ownScheme ?: mainEndpoint.scheme)
        } else {
            if (mainEndpoint.host.isBlank()) return null
            val ownScheme = setting.scheme.takeIf { it in MqttEndpoint.SCHEMES }
            if (ownScheme == null && ownPort == null) {
                mainEndpoint
            } else {
                val scheme = ownScheme ?: mainEndpoint.scheme
                val port = ownPort ?: if (ownScheme != null) MqttEndpoint.defaultPort(scheme) else mainEndpoint.port
                // The main host (and its WebSocket path); parse() drops the path for tcp and ssl.
                MqttEndpoint.parse(mainEndpoint.host + mainEndpoint.path, port, scheme)
            }
        }
        if (endpoint.host.isBlank()) return null

        val onMainBroker = isMainBroker(endpoint, main)
        val user = setting.user.trim().ifEmpty { if (onMainBroker) main.user.trim() else "" }
        val password = secrets.mqttPassword.ifEmpty { if (onMainBroker) mainSecrets.mqttPassword else "" }
        return RuleMqttRoute(
            link = MqttLink(endpoint, user, password),
            topic = setting.topic.trim().ifEmpty { defaultTopic.trim() },
            sharedSecret = secrets.mqttSharedSecret.ifEmpty { mainSecrets.mqttSharedSecret },
        )
    }

    /** True when [endpoint] is on the main broker's host: only then may it use the main username and password. */
    fun isMainBroker(endpoint: MqttEndpoint, main: MqttSettings): Boolean {
        val mainHost = MqttEndpoint.parse(main.broker, main.port, main.scheme).host
        return mainHost.isNotBlank() && endpoint.host.equals(mainHost, ignoreCase = true)
    }

    /** The link of the main MQTT settings alone (what a setting with every field empty uses), or null. */
    fun mainMqttLink(main: MqttSettings, mainSecrets: ConnectionSecrets): MqttLink? =
        mqttListen(RuleMqtt(id = 0), ConnectionSecrets(), main, mainSecrets)?.link

    /** A listen setting; null when no valid bot token is set, neither in the setting nor in the main settings. */
    fun telegramListen(setting: RuleTelegram, secrets: ConnectionSecrets, main: TelegramSettings, mainSecrets: ConnectionSecrets): TelegramListenRoute? {
        val token = token(secrets, mainSecrets) ?: return null
        val own = TelegramFormat.parseChatIds(setting.chats.joinToString(","))
        return TelegramListenRoute(token, own.ifEmpty { main.allowedChatIds }.toSet())
    }

    /** A send setting; null when no valid bot token is set anywhere. */
    fun telegramSend(setting: RuleTelegram, secrets: ConnectionSecrets, main: TelegramSettings, mainSecrets: ConnectionSecrets): TelegramSendRoute? {
        val token = token(secrets, mainSecrets) ?: return null
        return TelegramSendRoute(token, sendChats(setting, main))
    }

    /** Where a send setting's messages go: its own chats, else the main default chat, else the first main allowed chat. */
    fun sendChats(setting: RuleTelegram, main: TelegramSettings): List<String> {
        val own = setting.chats.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (own.isNotEmpty()) return own
        val fallback = main.defaultChat.trim().ifEmpty { main.allowedChatIds.firstOrNull()?.toString().orEmpty() }
        return listOfNotNull(fallback.ifEmpty { null })
    }

    private fun token(secrets: ConnectionSecrets, mainSecrets: ConnectionSecrets): String? =
        secrets.telegramToken.trim().ifEmpty { mainSecrets.telegramToken.trim() }.takeIf(TelegramFormat::isValidToken)
}
