package com.example.notifwatch.engine

import com.example.notifwatch.mqtt.MqttTopic
import com.example.notifwatch.rules.Rule

/** What became of an MQTT message. */
sealed interface MqttMatch {
    data class Fired(val rule: Rule, val command: String) : MqttMatch

    /** No rule listens on this connection and topic. */
    data object NoListener : MqttMatch

    /** Every rule listening there refused it: wrong signature, or older than 5 seconds. */
    data object Rejected : MqttMatch

    /** The message was valid, but no rule has this command. */
    data class NoRule(val command: String) : MqttMatch
}

/** One rule's connection settings, resolved and without duplicates. Holds decrypted secrets, in memory only. */
data class RuleRoutes(
    val mqttListen: List<RuleMqttRoute> = emptyList(),
    val mqttSend: List<RuleMqttRoute> = emptyList(),
    val telegramListen: List<TelegramListenRoute> = emptyList(),
    val telegramSend: List<TelegramSendRoute> = emptyList(),
)

/** Which MQTT connections and Telegram bots each rule listens and sends with while MONITOR runs, by rule id. Built by [ConnectionPlan]. */
class Routing(val rules: Map<Long, RuleRoutes>) {

    /**
     * Finds the rule an MQTT message fires: the first of [listeningRules] (priority order) with a
     * listen setting on [link] whose topic matches [topic], and whose command equals the verified
     * message. Each shared secret checks the message once, however many settings use it.
     *
     * @param verify returns the command inside a valid payload, or null (see MqttSignature.verify).
     */
    fun matchMqtt(
        listeningRules: List<Rule>,
        link: MqttLink,
        topic: String,
        payload: String,
        verify: (payload: String, secret: String) -> String?,
    ): MqttMatch {
        val commandBySecret = HashMap<String, String?>()
        var anyListener = false
        var validCommand: String? = null
        for (rule in listeningRules) {
            val routes = rules[rule.id]?.mqttListen ?: continue
            for (route in routes) {
                if (route.link != link || route.topic.isEmpty() || !MqttTopic.matches(route.topic, topic)) continue
                anyListener = true
                val secret = route.sharedSecret
                if (!commandBySecret.containsKey(secret)) commandBySecret[secret] = verify(payload, secret)
                val command = commandBySecret[secret] ?: continue
                validCommand = command
                if (command.trim() == rule.mqttCommand.trim()) return MqttMatch.Fired(rule, command)
            }
        }
        return when {
            !anyListener -> MqttMatch.NoListener
            validCommand == null -> MqttMatch.Rejected
            else -> MqttMatch.NoRule(validCommand)
        }
    }

    /** True when rule [ruleId] listens to the bot with [token] and allows messages from [chatId]. */
    fun acceptsTelegram(ruleId: Long, token: String, chatId: Long): Boolean =
        rules[ruleId]?.telegramListen.orEmpty().any { it.token == token && chatId in it.allowedChats }

    fun mqttSend(ruleId: Long): List<RuleMqttRoute> = rules[ruleId]?.mqttSend.orEmpty()

    fun telegramSend(ruleId: Long): List<TelegramSendRoute> = rules[ruleId]?.telegramSend.orEmpty()

    companion object {
        val EMPTY = Routing(emptyMap())
    }
}
