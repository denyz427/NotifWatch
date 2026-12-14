package com.example.notifwatch.ui.rules

import com.example.notifwatch.data.ConnectionSecrets
import com.example.notifwatch.mqtt.MqttEndpoint
import com.example.notifwatch.mqtt.MqttTopic
import com.example.notifwatch.rules.Rule
import com.example.notifwatch.rules.RuleMqtt
import com.example.notifwatch.rules.RuleTelegram
import com.example.notifwatch.telegram.TelegramFormat

/** The four lists of connection settings a rule has. */
enum class SettingsKind {
    MQTT_LISTEN, MQTT_SEND, TELEGRAM_LISTEN, TELEGRAM_SEND;

    val isMqtt: Boolean get() = this == MQTT_LISTEN || this == MQTT_SEND
    val isListen: Boolean get() = this == MQTT_LISTEN || this == TELEGRAM_LISTEN

    /** The list the "Copy from" button copies: listen <-> send of the same service. */
    val counterpart: SettingsKind
        get() = when (this) {
            MQTT_LISTEN -> MQTT_SEND
            MQTT_SEND -> MQTT_LISTEN
            TELEGRAM_LISTEN -> TELEGRAM_SEND
            TELEGRAM_SEND -> TELEGRAM_LISTEN
        }
}

/** One MQTT setting as typed in a panel, secrets included (memory only). */
data class MqttSettingForm(
    val id: Int,
    val broker: String = "",
    /** Digits as typed; "" = automatic. */
    val port: String = "",
    /** "" = the main settings' type. */
    val scheme: String = "",
    val topic: String = "",
    val user: String = "",
    val password: String = "",
    val sharedSecret: String = "",
) {
    val portInvalid: Boolean get() = port.isNotEmpty() && port.toIntOrNull()?.takeIf { it in 1..65535 } == null

    /** Listen topics may use + and # (as whole levels); a publish topic may not use them at all. */
    fun topicInvalid(listen: Boolean): Boolean {
        val t = topic.trim()
        if (t.isEmpty()) return false
        return if (listen) !MqttTopic.isValidFilter(t) else '+' in t || '#' in t
    }

    fun isValid(listen: Boolean): Boolean = !portInvalid && !topicInvalid(listen)

    fun toSetting(): RuleMqtt = RuleMqtt(
        id = id,
        broker = broker.trim(),
        port = port.toIntOrNull()?.takeIf { it in 1..65535 } ?: RuleMqtt.AUTOMATIC_PORT,
        scheme = scheme.takeIf { it in MqttEndpoint.SCHEMES }.orEmpty(),
        topic = topic.trim(),
        user = user.trim(),
    )

    fun toSecrets(): ConnectionSecrets = ConnectionSecrets(mqttPassword = password, mqttSharedSecret = sharedSecret)

    override fun toString(): String = "MqttSettingForm(id=$id, broker=$broker)"

    companion object {
        fun of(setting: RuleMqtt, secrets: ConnectionSecrets?) = MqttSettingForm(
            id = setting.id,
            broker = setting.broker,
            port = if (setting.port == RuleMqtt.AUTOMATIC_PORT) "" else setting.port.toString(),
            scheme = setting.scheme,
            topic = setting.topic,
            user = setting.user,
            password = secrets?.mqttPassword.orEmpty(),
            sharedSecret = secrets?.mqttSharedSecret.orEmpty(),
        )
    }
}

/** One Telegram setting as typed in a panel, token included (memory only). */
data class TelegramSettingForm(
    val id: Int,
    val token: String = "",
    /** Chats as typed, comma-separated. */
    val chats: String = "",
) {
    val tokenInvalid: Boolean get() = token.isNotBlank() && !TelegramFormat.isValidToken(token.trim())

    /** Listen: only numeric chat ids. Send: chat ids or @channel names. */
    fun chatsInvalid(listen: Boolean): Boolean =
        if (listen) TelegramFormat.hasInvalidChatIds(chats) else chatEntries().any { !TelegramFormat.isValidChatTarget(it) }

    fun isValid(listen: Boolean): Boolean = !tokenInvalid && !chatsInvalid(listen)

    fun chatEntries(): List<String> = chats.split(',', ' ', '\n', ';').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    fun toSetting(): RuleTelegram = RuleTelegram(id, chatEntries())

    fun toSecrets(): ConnectionSecrets = ConnectionSecrets(telegramToken = token.trim())

    override fun toString(): String = "TelegramSettingForm(id=$id, chats=$chats)"

    companion object {
        fun of(setting: RuleTelegram, secrets: ConnectionSecrets?) =
            TelegramSettingForm(setting.id, secrets?.telegramToken.orEmpty(), setting.chats.joinToString(", "))
    }
}

/** One panel being edited: a copy of one of the rule's settings lists. Only the list of its [kind] is used. */
data class SettingsDraft(
    val kind: SettingsKind,
    val mqtt: List<MqttSettingForm> = emptyList(),
    val telegram: List<TelegramSettingForm> = emptyList(),
) {
    val isValid: Boolean
        get() = if (kind.isMqtt) mqtt.all { it.isValid(kind.isListen) } else telegram.all { it.isValid(kind.isListen) }

    val ids: Set<Int> get() = if (kind.isMqtt) mqtt.mapTo(HashSet()) { it.id } else telegram.mapTo(HashSet()) { it.id }

    fun withMqtt(form: MqttSettingForm) = copy(mqtt = mqtt.map { if (it.id == form.id) form else it })
    fun withTelegram(form: TelegramSettingForm) = copy(telegram = telegram.map { if (it.id == form.id) form else it })
    fun remove(id: Int) = copy(mqtt = mqtt.filter { it.id != id }, telegram = telegram.filter { it.id != id })

    /** Adds an empty setting (the main settings) with id [newId]. */
    fun add(newId: Int) =
        if (kind.isMqtt) copy(mqtt = mqtt + MqttSettingForm(newId)) else copy(telegram = telegram + TelegramSettingForm(newId))
}

/** The rule's four settings lists and their secrets, as edited in the rule editor (saved with the rule). */
data class RuleConnections(
    val mqttListen: List<RuleMqtt> = emptyList(),
    val mqttSend: List<RuleMqtt> = emptyList(),
    val telegramListen: List<RuleTelegram> = emptyList(),
    val telegramSend: List<RuleTelegram> = emptyList(),
    /** By setting id. */
    val secrets: Map<Int, ConnectionSecrets> = emptyMap(),
) {
    private val allIds: Set<Int>
        get() = (mqttListen + mqttSend).map { it.id }.toSet() + (telegramListen + telegramSend).map { it.id }

    /** A setting id no list (and no setting in [draft]) uses yet. */
    fun nextId(draft: SettingsDraft? = null): Int = ((allIds + draft?.ids.orEmpty()).maxOrNull() ?: 0) + 1

    fun mqtt(kind: SettingsKind): List<RuleMqtt> = if (kind == SettingsKind.MQTT_LISTEN) mqttListen else mqttSend
    fun telegram(kind: SettingsKind): List<RuleTelegram> = if (kind == SettingsKind.TELEGRAM_LISTEN) telegramListen else telegramSend

    /** Opens list [kind] for editing; an empty list shows one empty setting (the main settings). */
    fun draft(kind: SettingsKind): SettingsDraft {
        val draft = if (kind.isMqtt) {
            SettingsDraft(kind, mqtt = mqtt(kind).map { MqttSettingForm.of(it, secrets[it.id]) })
        } else {
            SettingsDraft(kind, telegram = telegram(kind).map { TelegramSettingForm.of(it, secrets[it.id]) })
        }
        return if (draft.ids.isEmpty()) draft.add(nextId()) else draft
    }

    /**
     * The other list of the same service ([SettingsKind.counterpart]) copied into [draft], replacing
     * its settings. Copies get new ids, so the two lists stay independent. Chat names (@channel)
     * cannot be allowed chats, so a copy into a Telegram listen list keeps only numeric ids.
     */
    fun copyInto(draft: SettingsDraft): SettingsDraft {
        val source = draft(draft.kind.counterpart)
        var next = nextId(draft)
        return if (draft.kind.isMqtt) {
            draft.copy(mqtt = source.mqtt.map { it.copy(id = next++) })
        } else {
            val numericOnly = draft.kind.isListen
            draft.copy(telegram = source.telegram.map { form ->
                val chats = if (numericOnly) form.chatEntries().filter { TelegramFormat.parseChatIds(it).isNotEmpty() } else form.chatEntries()
                form.copy(id = next++, chats = chats.joinToString(", "))
            })
        }
    }

    /**
     * Stores [draft] as list [SettingsDraft.kind]. Settings equal in every field and secret are merged
     * into the first of them; a list left with only an empty setting is stored empty (both mean the
     * main settings). Secrets of settings that are gone are dropped.
     */
    fun apply(draft: SettingsDraft): RuleConnections {
        val kind = draft.kind
        return if (kind.isMqtt) {
            val kept = merged(draft.mqtt.map { it.toSetting() to it.toSecrets() }, { it.copy(id = 0) }, { it.sameAs(RuleMqtt(it.id)) })
            val settings = kept.map { it.first }
            val newSecrets = withSecrets(mqtt(kind).map { it.id }, kept.map { it.first.id to it.second })
            if (kind == SettingsKind.MQTT_LISTEN) copy(mqttListen = settings, secrets = newSecrets) else copy(mqttSend = settings, secrets = newSecrets)
        } else {
            val kept = merged(draft.telegram.map { it.toSetting() to it.toSecrets() }, { it.copy(id = 0) }, { it.chats.isEmpty() })
            val settings = kept.map { it.first }
            val newSecrets = withSecrets(telegram(kind).map { it.id }, kept.map { it.first.id to it.second })
            if (kind == SettingsKind.TELEGRAM_LISTEN) copy(telegramListen = settings, secrets = newSecrets) else copy(telegramSend = settings, secrets = newSecrets)
        }
    }

    /**
     * Settings with their secrets: duplicates (equal apart from the id) merged into the first; a lone
     * empty setting without secrets becomes an empty list.
     */
    private fun <T> merged(
        settings: List<Pair<T, ConnectionSecrets>>,
        withoutId: (T) -> T,
        isEmpty: (T) -> Boolean,
    ): List<Pair<T, ConnectionSecrets>> {
        val kept = settings.distinctBy { (setting, secrets) -> withoutId(setting) to secrets }
        val onlyMain = kept.size == 1 && isEmpty(kept[0].first) && kept[0].second == ConnectionSecrets()
        return if (onlyMain) emptyList() else kept
    }

    /** [secrets] with the entries of [oldIds] replaced by [new] (empty secrets are not kept). */
    private fun withSecrets(oldIds: List<Int>, new: List<Pair<Int, ConnectionSecrets>>): Map<Int, ConnectionSecrets> =
        (secrets - oldIds.toSet()) + new.filter { it.second != ConnectionSecrets() }

    /** [rule] with these lists. */
    fun applyTo(rule: Rule): Rule =
        rule.copy(mqttListen = mqttListen, mqttSend = mqttSend, telegramListen = telegramListen, telegramSend = telegramSend)

    override fun toString(): String = "RuleConnections(${mqttListen.size}/${mqttSend.size}/${telegramListen.size}/${telegramSend.size})"

    companion object {
        fun of(rule: Rule, secrets: Map<Int, ConnectionSecrets>) =
            RuleConnections(rule.mqttListen, rule.mqttSend, rule.telegramListen, rule.telegramSend, secrets)
    }
}
