package com.example.notifwatch.engine

import com.example.notifwatch.data.ConnectionSecrets
import com.example.notifwatch.data.MqttSettings
import com.example.notifwatch.data.TelegramSettings
import com.example.notifwatch.rules.Rule
import com.example.notifwatch.rules.RuleMqtt
import com.example.notifwatch.rules.RuleTelegram
import com.example.notifwatch.telegram.TelegramFormat

/** What one MQTT connection is for. */
data class MqttLinkPlan(
    /** Topics to subscribe to; empty = publish only. */
    val topics: Set<String>,
    /** It is the connection of the main MQTT settings. */
    val isMain: Boolean,
    /** The rules that use it, for its status line. */
    val ruleNames: List<String>,
)

/** What one Telegram bot is for. */
data class BotPlan(
    val botId: Long,
    /** A rule reacts to the bot's messages, so they are polled. */
    val listens: Boolean,
    /** Chats whose messages reach the rules: all chats the listening rules allow. */
    val allowedChats: Set<Long>,
    /** It is the bot of the main Telegram settings. */
    val isMain: Boolean,
    val ruleNames: List<String>,
)

/**
 * Everything MONITOR connects to, worked out from the rules: one MQTT connection per distinct link and
 * one bot per distinct token, however many rules and settings use them, plus each rule's [routing].
 * Only enabled rules that listen or send get routes; a connection nobody needs is not opened.
 */
class ConnectionPlan(
    val routing: Routing,
    val mqttLinks: Map<MqttLink, MqttLinkPlan>,
    /** By bot token (in memory only). */
    val bots: Map<String, BotPlan>,
) {
    companion object {
        val EMPTY = ConnectionPlan(Routing.EMPTY, emptyMap(), emptyMap())

        /**
         * [ruleSecrets] gives the secrets of a rule's connection settings, by setting id. It decrypts
         * with the Keystore, so it runs once per rule that uses a connection.
         */
        fun build(
            rules: List<Rule>,
            mainMqtt: MqttSettings,
            mainTelegram: TelegramSettings,
            mainSecrets: ConnectionSecrets,
            ruleSecrets: (Rule) -> Map<Int, ConnectionSecrets>,
        ): ConnectionPlan {
            val routes = HashMap<Long, RuleRoutes>()
            // Insertion-ordered, so status lines follow the rule order.
            val linkTopics = LinkedHashMap<MqttLink, MutableSet<String>>()
            val linkRules = HashMap<MqttLink, LinkedHashSet<String>>()
            val botChats = LinkedHashMap<String, MutableSet<Long>>()
            val botListens = HashMap<String, Boolean>()
            val botRules = HashMap<String, LinkedHashSet<String>>()

            for (rule in rules) {
                if (!rule.enabled) continue
                val listensMqtt = rule.watchMqtt && rule.mqttCommand.isNotBlank()
                val listensTelegram = rule.watchTelegram && rule.keywordExpression.isNotBlank()
                if (!listensMqtt && !rule.publishMqtt && !listensTelegram && !rule.sendTelegram) continue
                val secrets = ruleSecrets(rule)
                fun secretsOf(settingId: Int) = secrets[settingId] ?: ConnectionSecrets()

                val mqttListen = if (!listensMqtt) emptyList() else rule.mqttListen.orMain { RuleMqtt(0) }
                    .mapNotNull { ConnectionResolver.mqttListen(it, secretsOf(it.id), mainMqtt, mainSecrets) }.distinct()
                val mqttSend = if (!rule.publishMqtt) emptyList() else rule.mqttSend.orMain { RuleMqtt(0) }
                    .mapNotNull { ConnectionResolver.mqttSend(it, secretsOf(it.id), rule.mqttPublishTopic, mainMqtt, mainSecrets) }.distinct()
                val telegramListen = if (!listensTelegram) emptyList() else rule.telegramListen.orMain { RuleTelegram(0) }
                    .mapNotNull { ConnectionResolver.telegramListen(it, secretsOf(it.id), mainTelegram, mainSecrets) }.distinct()
                val telegramSend = if (!rule.sendTelegram) emptyList() else rule.telegramSend.orMain { RuleTelegram(0) }
                    .mapNotNull { ConnectionResolver.telegramSend(it, secretsOf(it.id), mainTelegram, mainSecrets) }.distinct()
                routes[rule.id] = RuleRoutes(mqttListen, mqttSend, telegramListen, telegramSend)

                for (route in mqttListen + mqttSend) {
                    linkTopics.getOrPut(route.link) { LinkedHashSet() }
                    linkRules.getOrPut(route.link) { LinkedHashSet() } += rule.name
                }
                for (route in mqttListen) if (route.topic.isNotEmpty()) linkTopics.getValue(route.link) += route.topic
                for (route in telegramListen) {
                    botChats.getOrPut(route.token) { LinkedHashSet() } += route.allowedChats
                    botListens[route.token] = true
                    botRules.getOrPut(route.token) { LinkedHashSet() } += rule.name
                }
                for (route in telegramSend) {
                    botChats.getOrPut(route.token) { LinkedHashSet() }
                    botRules.getOrPut(route.token) { LinkedHashSet() } += rule.name
                }
            }

            val mainLink = ConnectionResolver.mainMqttLink(mainMqtt, mainSecrets)
            val mainToken = mainSecrets.telegramToken.trim()
            return ConnectionPlan(
                routing = Routing(routes),
                mqttLinks = linkTopics.mapValues { (link, topics) ->
                    MqttLinkPlan(topics, isMain = link == mainLink, ruleNames = linkRules[link].orEmpty().toList())
                },
                bots = botChats.mapValues { (token, chats) ->
                    BotPlan(
                        botId = TelegramFormat.botId(token) ?: 0L,
                        listens = botListens[token] == true,
                        allowedChats = chats,
                        isMain = token == mainToken,
                        ruleNames = botRules[token].orEmpty().toList(),
                    )
                },
            )
        }

        /** An empty list of settings means one setting with every field empty: the main settings. */
        private inline fun <T> List<T>.orMain(empty: () -> T): List<T> = ifEmpty { listOf(empty()) }
    }
}
