package com.example.notifwatch.rules

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Reads and writes the rule list as JSON (settings key `rules_json`). The keys are permanent:
 * installed phones hold rules written by every earlier version. Reading is tolerant (unknown keys are
 * ignored, missing keys get the default, one broken rule does not drop the others); writing always
 * uses the current format.
 */
object RuleJson {

    private const val ID = "id"
    private const val NAME = "name"
    private const val ENABLED = "on"
    private const val WATCH_NOTIFICATIONS = "src_n"
    private const val WATCH_TELEGRAM = "src_t"
    private const val KEYWORDS = "kwx"
    /** Read only: a version 1.0 rule holds a plain list of words, all joined by OR. */
    private const val LEGACY_KEYWORD_LIST = "kw"
    private const val EXCLUSIONS = "ex"
    private const val WHOLE_WORD = "ww"
    private const val APPS = "pkgs"
    private const val MQTT_COMMAND = "mqtt"
    private const val RING_ALARM = "alarm"
    private const val SOUND = "sound"
    private const val ALARM_SECONDS = "asec"
    private const val PUBLISH_MQTT = "pub"
    private const val PUBLISH_TOPIC = "pub_topic"
    private const val PUBLISH_MESSAGE = "pub_msg"
    private const val SEND_TELEGRAM = "tg"
    private const val TELEGRAM_MESSAGE = "tg_msg"

    private const val WATCH_MQTT = "src_m"

    // The lists of connection settings, then the keys of one setting.
    private const val MQTT_LISTEN = "mqtt_listen"
    private const val MQTT_SEND = "mqtt_send"
    private const val TELEGRAM_LISTEN = "tg_listen"
    private const val TELEGRAM_SEND = "tg_send"
    private const val SETTING_ID = "id"
    private const val MQTT_BROKER = "host"
    private const val MQTT_PORT = "port"
    private const val MQTT_SCHEME = "type"
    private const val MQTT_TOPIC = "topic"
    private const val MQTT_USER = "user"
    private const val TELEGRAM_CHATS = "chats"

    // Read only, to upgrade older rules: a 2.0 rule holds one chat for sending, a 2.1 rule one MQTT
    // and one Telegram setting.
    private const val LEGACY_TELEGRAM_SEND_CHAT = "tg_chat"
    private const val LEGACY_MQTT_CONNECTION = "mqtt_conn"
    private const val LEGACY_TELEGRAM_CONNECTION = "tg_conn"

    /**
     * Ids given to the settings made from a rule written before 2.2. SecretStore reads the secrets
     * 2.1 stored per rule (not per setting) for these ids. Permanent.
     */
    object LegacySettingIds {
        const val MQTT_LISTEN = 1
        const val MQTT_SEND = 2
        const val TELEGRAM_LISTEN = 3
        const val TELEGRAM_SEND = 4
    }

    private const val FALLBACK_NAME = "Rule"

    fun toJson(rules: List<Rule>): String {
        val array = JSONArray()
        for (rule in rules) {
            array.put(
                JSONObject()
                    .put(ID, rule.id)
                    .put(NAME, rule.name)
                    .put(ENABLED, rule.enabled)
                    .put(WATCH_NOTIFICATIONS, rule.watchNotifications)
                    .put(WATCH_TELEGRAM, rule.watchTelegram)
                    .put(KEYWORDS, rule.keywordExpression)
                    .put(EXCLUSIONS, JSONArray(rule.exclusions))
                    .put(WHOLE_WORD, rule.wholeWord)
                    .put(APPS, JSONArray(rule.appPackages.sorted()))
                    .put(WATCH_MQTT, rule.watchMqtt)
                    .put(MQTT_COMMAND, rule.mqttCommand)
                    .put(RING_ALARM, rule.ringAlarm)
                    .put(SOUND, rule.soundUri)
                    .put(ALARM_SECONDS, rule.alarmSeconds)
                    .put(PUBLISH_MQTT, rule.publishMqtt)
                    .put(PUBLISH_TOPIC, rule.mqttPublishTopic)
                    .put(PUBLISH_MESSAGE, rule.mqttPublishMessage)
                    .put(SEND_TELEGRAM, rule.sendTelegram)
                    .put(TELEGRAM_MESSAGE, rule.telegramMessage)
                    .put(MQTT_LISTEN, mqttArray(rule.mqttListen))
                    .put(MQTT_SEND, mqttArray(rule.mqttSend))
                    .put(TELEGRAM_LISTEN, telegramArray(rule.telegramListen))
                    .put(TELEGRAM_SEND, telegramArray(rule.telegramSend))
            )
        }
        return array.toString()
    }

    /** Never throws. Unreadable entries are skipped; duplicate ids get a new id. */
    fun fromJson(json: String): List<Rule> {
        if (json.isBlank()) return emptyList()
        val array = try {
            JSONArray(json)
        } catch (e: JSONException) {
            return emptyList()
        }
        val rules = ArrayList<Rule>(array.length())
        val usedIds = HashSet<Long>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val rule = try {
                readRule(item, index)
            } catch (e: JSONException) {
                continue
            }
            val uniqueRule = if (usedIds.add(rule.id)) rule else rule.copy(id = Rule.newId(rules))
            usedIds.add(uniqueRule.id)
            rules.add(uniqueRule)
        }
        return rules
    }

    private fun mqttArray(settings: List<RuleMqtt>): JSONArray = JSONArray().apply {
        for (setting in settings) {
            put(
                JSONObject()
                    .put(SETTING_ID, setting.id)
                    .put(MQTT_BROKER, setting.broker)
                    .put(MQTT_PORT, setting.port)
                    .put(MQTT_SCHEME, setting.scheme)
                    .put(MQTT_TOPIC, setting.topic)
                    .put(MQTT_USER, setting.user)
            )
        }
    }

    private fun telegramArray(settings: List<RuleTelegram>): JSONArray = JSONArray().apply {
        for (setting in settings) put(JSONObject().put(SETTING_ID, setting.id).put(TELEGRAM_CHATS, JSONArray(setting.chats)))
    }

    private fun readRule(o: JSONObject, index: Int): Rule {
        val mqttCommand = o.optString(MQTT_COMMAND, "")
        val (mqttListen, mqttSend) = readMqtt(o)
        val (telegramListen, telegramSend) = readTelegram(o)
        return Rule(
            id = o.optLong(ID, index.toLong()),
            name = o.optString(NAME, FALLBACK_NAME).ifBlank { FALLBACK_NAME },
            enabled = o.optBoolean(ENABLED, true),
            watchNotifications = o.optBoolean(WATCH_NOTIFICATIONS, true),
            watchTelegram = o.optBoolean(WATCH_TELEGRAM, false),
            // Version 1.0 rules hold a word list under "kw"; joined with || they behave exactly as before.
            keywordExpression = if (o.has(KEYWORDS)) {
                o.optString(KEYWORDS, "")
            } else {
                o.optJSONArray(LEGACY_KEYWORD_LIST).toStringList().joinToString(" || ")
            },
            exclusions = o.optJSONArray(EXCLUSIONS).toStringList(),
            wholeWord = o.optBoolean(WHOLE_WORD, false),
            appPackages = o.optJSONArray(APPS).toStringList().toHashSet(),
            // A rule from before 2.1 has no such key: it listens to MQTT whenever it has a command.
            watchMqtt = o.optBoolean(WATCH_MQTT, mqttCommand.isNotBlank()),
            mqttCommand = mqttCommand,
            ringAlarm = o.optBoolean(RING_ALARM, true),
            soundUri = o.optString(SOUND, ""),
            alarmSeconds = o.optInt(ALARM_SECONDS, 0).coerceAtLeast(0),
            publishMqtt = o.optBoolean(PUBLISH_MQTT, false),
            mqttPublishTopic = o.optString(PUBLISH_TOPIC, ""),
            mqttPublishMessage = o.optString(PUBLISH_MESSAGE, ""),
            sendTelegram = o.optBoolean(SEND_TELEGRAM, false),
            telegramMessage = o.optString(TELEGRAM_MESSAGE, ""),
            mqttListen = mqttListen,
            mqttSend = mqttSend,
            telegramListen = telegramListen,
            telegramSend = telegramSend,
        ).withUniqueSettingIds()
    }

    /** Listen and send MQTT settings; a rule from before 2.2 gets its one setting (2.1) for both. */
    private fun readMqtt(o: JSONObject): Pair<List<RuleMqtt>, List<RuleMqtt>> {
        if (o.has(MQTT_LISTEN) || o.has(MQTT_SEND)) {
            return readMqttList(o.optJSONArray(MQTT_LISTEN)) to readMqttList(o.optJSONArray(MQTT_SEND))
        }
        val legacy = o.optJSONObject(LEGACY_MQTT_CONNECTION)?.let { readMqttSetting(it, LegacySettingIds.MQTT_LISTEN) }
            ?: RuleMqtt(LegacySettingIds.MQTT_LISTEN)
        // The 2.1 topic is the listen topic; such a rule publishes to its publish topic.
        return listOf(legacy) to listOf(legacy.copy(id = LegacySettingIds.MQTT_SEND, topic = ""))
    }

    /** Listen and send Telegram settings; a rule from before 2.2 gets its allowed chats and its chat for sending. */
    private fun readTelegram(o: JSONObject): Pair<List<RuleTelegram>, List<RuleTelegram>> {
        if (o.has(TELEGRAM_LISTEN) || o.has(TELEGRAM_SEND)) {
            return readTelegramList(o.optJSONArray(TELEGRAM_LISTEN)) to readTelegramList(o.optJSONArray(TELEGRAM_SEND))
        }
        val allowed = o.optJSONObject(LEGACY_TELEGRAM_CONNECTION)?.optJSONArray(TELEGRAM_CHATS).toLongList()
        val sendChat = o.optString(LEGACY_TELEGRAM_SEND_CHAT, "").trim()
        return listOf(RuleTelegram(LegacySettingIds.TELEGRAM_LISTEN, allowed.map { it.toString() })) to
            listOf(RuleTelegram(LegacySettingIds.TELEGRAM_SEND, listOfNotNull(sendChat.ifEmpty { null })))
    }

    private fun readMqttList(array: JSONArray?): List<RuleMqtt> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            array.optJSONObject(i)?.let { readMqttSetting(it, it.optInt(SETTING_ID, 0)) }
        }
    }

    private fun readMqttSetting(o: JSONObject, id: Int) = RuleMqtt(
        id = id,
        broker = o.optString(MQTT_BROKER, ""),
        port = o.optInt(MQTT_PORT, RuleMqtt.AUTOMATIC_PORT).takeIf { it in 1..65535 } ?: RuleMqtt.AUTOMATIC_PORT,
        scheme = o.optString(MQTT_SCHEME, ""),
        topic = o.optString(MQTT_TOPIC, ""),
        user = o.optString(MQTT_USER, ""),
    )

    private fun readTelegramList(array: JSONArray?): List<RuleTelegram> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            RuleTelegram(item.optInt(SETTING_ID, 0), item.optJSONArray(TELEGRAM_CHATS).toStringList())
        }
    }

    /** Gives a new id to a setting whose id is missing or used twice (damaged data), so secrets never mix. */
    private fun Rule.withUniqueSettingIds(): Rule {
        val used = HashSet<Int>()
        var next = nextSettingId()
        fun unique(id: Int): Int = if (id > 0 && used.add(id)) id else next++.also { used.add(it) }
        return copy(
            mqttListen = mqttListen.map { it.copy(id = unique(it.id)) },
            mqttSend = mqttSend.map { it.copy(id = unique(it.id)) },
            telegramListen = telegramListen.map { it.copy(id = unique(it.id)) },
            telegramSend = telegramSend.map { it.copy(id = unique(it.id)) },
        )
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        val list = ArrayList<String>(length())
        for (i in 0 until length()) {
            val value = optString(i, "")
            if (value.isNotEmpty()) list.add(value)
        }
        return list
    }

    /** Chat ids; entries that are not whole numbers are skipped. */
    private fun JSONArray?.toLongList(): List<Long> {
        if (this == null) return emptyList()
        val list = ArrayList<Long>(length())
        for (i in 0 until length()) {
            when (val value = opt(i)) {
                is Long -> list.add(value)
                is Int -> list.add(value.toLong())
            }
        }
        return list.distinct()
    }
}
