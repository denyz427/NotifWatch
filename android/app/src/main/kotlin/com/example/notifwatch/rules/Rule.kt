package com.example.notifwatch.rules

/**
 * One alarm rule: WHEN something matches (notification keywords, a Telegram message, an MQTT
 * command), THEN run its actions (ring the alarm, publish an MQTT message, send a Telegram message).
 * Stored as JSON by [RuleJson]. Every field added after version 1 has a default that reproduces the
 * old behaviour, so rules written by older versions keep working unchanged.
 */
data class Rule(
    val id: Long,
    val name: String,
    val enabled: Boolean = true,

    // When
    /** React to notifications of other apps (limited to [appPackages] when not empty). */
    val watchNotifications: Boolean = true,
    /** React to Telegram messages received through [telegramListen]. */
    val watchTelegram: Boolean = false,
    /** Keyword expression such as `(gold || silver) && !demo`; see [KeywordExpression]. */
    val keywordExpression: String = "",
    /** If any of these words appears, the rule does not fire even when the keywords match. */
    val exclusions: List<String> = emptyList(),
    /** Keywords and exclusions match whole words only ("gold" does not match "golden"). */
    val wholeWord: Boolean = false,
    /** Packages whose notifications this rule checks. Empty means all apps. */
    val appPackages: Set<String> = emptySet(),
    /** React to MQTT messages received through [mqttListen] that equal [mqttCommand]. */
    val watchMqtt: Boolean = false,
    /** The exact command that fires this rule while [watchMqtt] is on (after the signature check). */
    val mqttCommand: String = "",

    // Then
    val ringAlarm: Boolean = true,
    /** "" uses the default sound, [SOUND_NONE] vibrates only, anything else is a sound URI. */
    val soundUri: String = "",
    /** How long the alarm rings when nobody stops it, in seconds. 0 uses the global default. */
    val alarmSeconds: Int = 0,
    val publishMqtt: Boolean = false,
    /** Topic of the [mqttSend] settings that set none. */
    val mqttPublishTopic: String = "",
    /** Message to publish; may contain [MessageTemplate] placeholders. */
    val mqttPublishMessage: String = "",
    val sendTelegram: Boolean = false,
    /** Message to send; may contain [MessageTemplate] placeholders. */
    val telegramMessage: String = "",

    // Connections. Each list holds one or more settings; every empty field of a setting uses the main
    // MQTT or Telegram settings. An empty list is one setting with every field empty: the main settings.
    /** Where the MQTT commands that fire this rule come from. */
    val mqttListen: List<RuleMqtt> = emptyList(),
    /** Where this rule publishes. */
    val mqttSend: List<RuleMqtt> = emptyList(),
    /** Which bots and chats can fire this rule. */
    val telegramListen: List<RuleTelegram> = emptyList(),
    /** Which bots send this rule's messages, and to which chats. */
    val telegramSend: List<RuleTelegram> = emptyList(),
) {
    /** Ids of all the rule's connection settings (their passwords and tokens are stored under them). */
    val settingIds: Set<Int>
        get() = (mqttListen.map { it.id } + mqttSend.map { it.id } + telegramListen.map { it.id } + telegramSend.map { it.id }).toSet()

    /** An id that none of the rule's connection settings uses yet. */
    fun nextSettingId(): Int = (settingIds.maxOrNull() ?: 0) + 1

    companion object {
        /** Stored in [soundUri] to mean "this rule makes no sound". Stored on phones: never change. */
        const val SOUND_NONE = "__none__"

        /** Longest keyword expression, exclusion list, topic or message the editor accepts. */
        const val MAX_TEXT_LENGTH = 1_000

        /** Longest rule name the editor accepts. */
        const val MAX_NAME_LENGTH = 80

        /** A new id that no rule in [existing] uses. Ids only need to be unique, not ordered. */
        fun newId(existing: Collection<Rule>, nowMs: Long = System.currentTimeMillis()): Long {
            val used = existing.mapTo(HashSet()) { it.id }
            var id = nowMs
            while (id in used) id++
            return id
        }
    }
}

/**
 * One MQTT setting of a rule (listen or send). Every empty field uses the main MQTT settings; the
 * topic of a send setting uses the rule's publish topic. The password and the shared secret are
 * encrypted in SecretStore under the rule's id and [id].
 */
data class RuleMqtt(
    /** Unique within the rule; permanent, because secrets are stored under it. */
    val id: Int,
    /** Broker host, or a full address such as `wss://host:8884/mqtt`. */
    val broker: String = "",
    /** [AUTOMATIC_PORT]: the main settings' port, or the standard port of the type this setting sets. */
    val port: Int = AUTOMATIC_PORT,
    /** Connection type (tcp, ssl, ws, wss); "" uses the main settings' type. */
    val scheme: String = "",
    /** Listen: the topic to subscribe to (wildcards + and # allowed). Send: the topic to publish to. */
    val topic: String = "",
    val user: String = "",
) {
    /** Equal in every field but the id. */
    fun sameAs(other: RuleMqtt): Boolean = copy(id = other.id) == other

    companion object {
        const val AUTOMATIC_PORT = 0
    }
}

/**
 * One Telegram setting of a rule (listen or send). The bot token is encrypted in SecretStore under
 * the rule's id and [id]; an empty token uses the main bot.
 */
data class RuleTelegram(
    /** Unique within the rule; permanent, because the token is stored under it. */
    val id: Int,
    /**
     * Listen: the numeric ids of the chats whose messages may fire the rule; empty uses the main
     * allowed chats. Send: the chats (ids or @channel) messages go to; empty uses the main default chat.
     */
    val chats: List<String> = emptyList(),
) {
    fun sameAs(other: RuleTelegram): Boolean = copy(id = other.id) == other
}
