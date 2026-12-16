package com.example.notifwatch.engine

import android.content.Context
import com.example.notifwatch.AlarmService
import com.example.notifwatch.R
import com.example.notifwatch.alarm.AlarmRequest
import com.example.notifwatch.data.LogStore
import com.example.notifwatch.data.Mode
import com.example.notifwatch.data.RuntimeStatus
import com.example.notifwatch.data.SettingsRepository
import com.example.notifwatch.data.StatusLevel
import com.example.notifwatch.mqtt.MqttSignature
import com.example.notifwatch.rules.MessageTemplate
import com.example.notifwatch.rules.Rule
import com.example.notifwatch.rules.RuleMatcher
import com.example.notifwatch.telegram.TelegramMessage

/**
 * Where events meet rules: notifications (from NotifListener), MQTT commands and Telegram messages
 * (from AlarmService's connections). In RECORD mode notifications are only logged; in MONITOR mode
 * the first matching rule fires its actions, each over the rule's own connection and bot ([routing]).
 * Called from several background threads; matching is fast (no I/O) and actions are handed on.
 */
class RuleEngine(
    private val context: Context,
    private val settings: SettingsRepository,
    private val log: LogStore,
    private val status: RuntimeStatus,
    private val guard: OutboundGuard,
) {
    /** Set by AlarmService while it runs; null otherwise. */
    @Volatile var actions: MonitorActions? = null

    /** Each rule's MQTT connection and Telegram bot; set by AlarmService while MONITOR runs. */
    @Volatile var routing: Routing = Routing.EMPTY

    private var matcherRules: List<Rule>? = null
    private var matcher = RuleMatcher(emptyList())

    /** Latest message per MQTT connection (by status id), to drop a repeat; entries expire after a few seconds. */
    private val recentMqttMessages = HashMap<String, Pair<String, Long>>()

    /** Rules compiled for the current rule list; compiled again only when the list changes. */
    fun matcher(): RuleMatcher {
        val rules = settings.current.rules
        synchronized(this) {
            if (rules !== matcherRules) {
                matcher = RuleMatcher(rules)
                matcherRules = rules
                guard.retainRules(rules.mapTo(HashSet()) { it.id })
            }
            return matcher
        }
    }

    /** A notification of another app (listener's worker thread). */
    fun onNotification(packageName: String, appName: String, title: String, text: String, contentHidden: Boolean) {
        val current = settings.current
        when (current.mode) {
            Mode.OFF -> return
            Mode.RECORDING -> {
                if (current.recordPackages.isNotEmpty() && packageName !in current.recordPackages) return
                // The rule name is logged too, so rules can be tested without any alarm.
                val rule = matcher().matchNotification(packageName, "$title $text".lowercase())
                log.append(packageName, title, text, rule?.name, contentHidden)
            }
            Mode.MONITORING -> {
                // The Telegram app's notification of a message this app just sent must not fire again.
                if (guard.isEcho(text)) return
                val rule = matcher().matchNotification(packageName, "$title $text".lowercase()) ?: return
                fire(rule, TriggerEvent(TriggerSource.NOTIFICATION, appName, title, text, contentHidden))
            }
        }
    }

    /**
     * A message on a subscribed MQTT topic of connection [link] (Paho's callback thread: returns
     * quickly). [linkId] names the connection's status line.
     */
    fun onMqttMessage(link: MqttLink, linkId: String, topic: String, payload: String) {
        if (settings.current.mode != Mode.MONITORING) return
        if (guard.isEcho(payload)) {
            status.setMqtt(linkId, StatusLevel.INFO, context.getString(R.string.mqtt_status_own_message))
            return
        }
        if (isRepeat(linkId, topic, payload)) {
            status.setMqtt(linkId, StatusLevel.INFO, context.getString(R.string.mqtt_status_duplicate))
            return
        }
        when (val match = routing.matchMqtt(matcher().mqttRules, link, topic, payload) { p, secret -> MqttSignature.verify(p, secret) }) {
            is MqttMatch.Fired -> {
                status.setMqtt(linkId, StatusLevel.OK, context.getString(R.string.mqtt_status_triggered, match.rule.name))
                fire(match.rule, TriggerEvent(TriggerSource.MQTT, topic, match.command, match.command))
            }
            MqttMatch.NoListener -> status.setMqtt(linkId, StatusLevel.INFO, context.getString(R.string.mqtt_status_no_listener, topic))
            MqttMatch.Rejected -> status.setMqtt(linkId, StatusLevel.PROBLEM, context.getString(R.string.mqtt_status_rejected))
            is MqttMatch.NoRule -> status.setMqtt(linkId, StatusLevel.INFO, context.getString(R.string.mqtt_status_no_rule, match.command))
        }
    }

    /** Brokers may deliver the same message again after a reconnect: a repeat within a few seconds is dropped. */
    private fun isRepeat(linkId: String, topic: String, payload: String): Boolean {
        val now = System.currentTimeMillis()
        val message = topic + '\u0000' + payload
        synchronized(recentMqttMessages) {
            recentMqttMessages.values.removeAll { now - it.second >= DUPLICATE_WINDOW_MS }
            if (recentMqttMessages[linkId]?.first == message) return true
            recentMqttMessages[linkId] = message to now
            return false
        }
    }

    /**
     * A message from an allowed chat of the bot with [token] (poller thread). [linkId] names the
     * bot's status line.
     */
    fun onTelegramMessage(token: String, linkId: String, message: TelegramMessage) {
        if (settings.current.mode != Mode.MONITORING) return
        status.setTelegramLastMessage(
            context.getString(R.string.telegram_last_message, message.chat.title, message.text.take(LAST_MESSAGE_CHARS))
        )
        if (guard.isEcho(message.text)) return
        val routing = routing
        val rule = matcher().matchTelegram(message.text.lowercase()) { routing.acceptsTelegram(it.id, token, message.chat.id) } ?: return
        status.setTelegram(linkId, StatusLevel.OK, context.getString(R.string.telegram_status_triggered, rule.name))
        fire(rule, TriggerEvent(TriggerSource.TELEGRAM, message.chat.title, "", message.text))
    }

    private fun fire(rule: Rule, event: TriggerEvent) {
        val actions = actions
        if (rule.ringAlarm) {
            val request = AlarmRequest(rule.name, alarmLabel(event), rule.soundUri, rule.alarmSeconds)
            if (actions != null) actions.ringAlarm(request) else AlarmService.ringFromBackground(context, request)
        }
        if (rule.publishMqtt) publishMqtt(rule, event, actions)
        if (rule.sendTelegram) sendTelegram(rule, event, actions)
    }

    /** Publishes through every send setting of the rule (each counts toward the rule's message limit). */
    private fun publishMqtt(rule: Rule, event: TriggerEvent, actions: MonitorActions?) {
        val routes = routing.mqttSend(rule.id)
        if (actions == null) return status.setLastAction(context.getString(R.string.action_not_running, rule.name))
        if (routes.isEmpty()) return status.setLastAction(context.getString(R.string.action_mqtt_not_configured, rule.name))
        val message = expand(rule.mqttPublishMessage, rule, event)
        for (route in routes) {
            when {
                route.topic.isEmpty() -> status.setLastAction(context.getString(R.string.action_mqtt_no_topic, rule.name))
                !guard.tryAcquire(rule.id) -> return reportRateLimited(rule)
                else -> actions.publishMqtt(rule.name, route.link, route.topic) { MqttSignature.sign(message, route.sharedSecret) }
            }
        }
    }

    /** Sends through every send setting of the rule, to each of its chats. */
    private fun sendTelegram(rule: Rule, event: TriggerEvent, actions: MonitorActions?) {
        val routes = routing.telegramSend(rule.id)
        if (actions == null) return status.setLastAction(context.getString(R.string.action_not_running, rule.name))
        if (routes.isEmpty()) return status.setLastAction(context.getString(R.string.action_telegram_not_configured, rule.name))
        val text = expand(rule.telegramMessage, rule, event)
        for (route in routes) {
            if (route.chats.isEmpty()) {
                status.setLastAction(context.getString(R.string.action_no_telegram_chat, rule.name))
                continue
            }
            for (chat in route.chats) {
                if (!guard.tryAcquire(rule.id)) return reportRateLimited(rule)
                actions.sendTelegram(rule.name, route.token, chat, text)
            }
        }
    }

    private fun reportRateLimited(rule: Rule) = status.setLastAction(
        context.resources.getQuantityString(R.plurals.action_rate_limited, guard.maxMessages, guard.maxMessages, rule.name)
    )

    private fun expand(template: String, rule: Rule, event: TriggerEvent): String {
        val hidden = context.getString(R.string.content_hidden)
        return MessageTemplate.expand(
            template.ifBlank { DEFAULT_MESSAGE },
            mapOf(
                MessageTemplate.RULE to rule.name,
                MessageTemplate.SOURCE to sourceName(event.source),
                MessageTemplate.APP to event.origin,
                MessageTemplate.TITLE to if (event.contentHidden) hidden else event.title,
                MessageTemplate.TEXT to if (event.contentHidden) hidden else event.text,
            ),
        )
    }

    private fun alarmLabel(event: TriggerEvent): String = when (event.source) {
        TriggerSource.NOTIFICATION ->
            if (event.contentHidden || event.title.isBlank()) event.origin
            else context.getString(R.string.alarm_label_notification, event.origin, event.title)
        TriggerSource.MQTT -> context.getString(R.string.alarm_label_mqtt, event.text)
        TriggerSource.TELEGRAM -> context.getString(R.string.alarm_label_telegram, event.origin, event.text.take(LAST_MESSAGE_CHARS))
        TriggerSource.TEST -> event.text
    }

    private fun sourceName(source: TriggerSource): String = context.getString(
        when (source) {
            TriggerSource.NOTIFICATION -> R.string.source_notification
            TriggerSource.MQTT -> R.string.source_mqtt
            TriggerSource.TELEGRAM -> R.string.source_telegram
            TriggerSource.TEST -> R.string.source_test
        }
    )

    private companion object {
        const val DUPLICATE_WINDOW_MS = 5_000L
        const val LAST_MESSAGE_CHARS = 200
        /** Used when a rule's message is left empty. */
        const val DEFAULT_MESSAGE = "{rule}: {title} {text}"
    }
}
