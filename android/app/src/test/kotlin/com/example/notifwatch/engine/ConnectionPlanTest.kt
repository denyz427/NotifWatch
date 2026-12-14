package com.example.notifwatch.engine

import com.example.notifwatch.data.ConnectionSecrets
import com.example.notifwatch.data.MqttSettings
import com.example.notifwatch.data.TelegramSettings
import com.example.notifwatch.rules.Rule
import com.example.notifwatch.rules.RuleMqtt
import com.example.notifwatch.rules.RuleTelegram
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionPlanTest {

    private val mainMqtt = MqttSettings(broker = "broker.hivemq.com", port = 1883, scheme = "tcp", topic = "laptop/cmd")
    private val mainTelegram = TelegramSettings(allowedChatIds = listOf(111))
    private val mainSecrets = ConnectionSecrets(telegramToken = TOKEN_A)

    private val listensOnMain = Rule(id = 1, name = "Listen", watchNotifications = false, watchMqtt = true, mqttCommand = "a")
    private val publishesOnMain = Rule(id = 2, name = "Publish", keywordExpression = "x", publishMqtt = true, mqttPublishTopic = "out")
    private val twoBrokers = Rule(
        id = 3, name = "Two", watchNotifications = false, watchMqtt = true, mqttCommand = "b",
        mqttListen = listOf(RuleMqtt(1, broker = "test.mosquitto.org", topic = "phone/#"), RuleMqtt(2)),
        publishMqtt = true, mqttPublishTopic = "rule/out",
        mqttSend = listOf(RuleMqtt(3, broker = "test.mosquitto.org"), RuleMqtt(4, topic = "own/out")),
    )
    private val readsMainBot = Rule(id = 4, name = "Read", watchNotifications = false, watchTelegram = true, keywordExpression = "alert")
    private val sendsWithOwnBot = Rule(
        id = 5, name = "Send", keywordExpression = "x", sendTelegram = true,
        telegramSend = listOf(RuleTelegram(1, listOf("999", "@chan")), RuleTelegram(2)),
    )
    private val disabled = Rule(id = 6, name = "Off", enabled = false, watchMqtt = true, mqttCommand = "c", mqttListen = listOf(RuleMqtt(1, broker = "off.example.com")))
    private val notificationsOnly = Rule(id = 7, name = "Plain", keywordExpression = "gold")

    private val rules = listOf(listensOnMain, publishesOnMain, twoBrokers, readsMainBot, sendsWithOwnBot, disabled, notificationsOnly)
    private val secretsAskedFor = ArrayList<Long>()
    private val plan = ConnectionPlan.build(rules, mainMqtt, mainTelegram, mainSecrets) { rule ->
        secretsAskedFor += rule.id
        if (rule.id == 5L) mapOf(1 to ConnectionSecrets(telegramToken = TOKEN_B)) else emptyMap()
    }

    @Test
    fun settingsOnTheSameBrokerAndLogin_shareOneConnection() {
        assertEquals(2, plan.mqttLinks.size)
        val main = plan.mqttLinks.values.single { it.isMain }
        assertEquals(setOf("laptop/cmd"), main.topics)                 // only listen settings subscribe
        assertEquals(listOf("Listen", "Publish", "Two"), main.ruleNames)
        val mosquitto = plan.mqttLinks.values.single { !it.isMain }
        assertEquals(setOf("phone/#"), mosquitto.topics)
        assertEquals(listOf("Two"), mosquitto.ruleNames)
    }

    @Test
    fun oneRule_listensAndSendsThroughEverySetting() {
        val routes = plan.routing.rules.getValue(3L)
        assertEquals(listOf("phone/#", "laptop/cmd"), routes.mqttListen.map { it.topic })
        // Send topics: own, else the rule's topic (never the main listen topic).
        assertEquals(listOf("rule/out", "own/out"), routes.mqttSend.map { it.topic })
    }

    @Test
    fun routes_existOnlyForEnabledRulesThatUseAConnection() {
        assertEquals(setOf(1L, 2L, 3L, 4L, 5L), plan.routing.rules.keys)
        assertTrue(plan.routing.rules.getValue(1L).mqttSend.isEmpty())   // listens only
        // Secrets are decrypted only for rules that use a connection.
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), secretsAskedFor)
    }

    @Test
    fun bots_areGroupedByToken() {
        assertEquals(2, plan.bots.size)
        val mainBot = plan.bots.getValue(TOKEN_A)
        assertTrue(mainBot.isMain)
        assertTrue(mainBot.listens)
        assertEquals(setOf(111L), mainBot.allowedChats)
        assertEquals(listOf("Read", "Send"), mainBot.ruleNames)      // rule 5's second setting uses the main bot
        val ownBot = plan.bots.getValue(TOKEN_B)
        assertFalse(ownBot.isMain)
        assertFalse(ownBot.listens)                                    // only sends: no polling
        val sends = plan.routing.telegramSend(5L)
        assertEquals(listOf(listOf("999", "@chan"), listOf("111")), sends.map { it.chats })
    }

    @Test
    fun noRuleUsesAConnection_meansNothingOpens() {
        val quiet = ConnectionPlan.build(listOf(notificationsOnly, disabled), mainMqtt, mainTelegram, mainSecrets) { emptyMap() }
        assertTrue(quiet.mqttLinks.isEmpty())
        assertTrue(quiet.bots.isEmpty())
    }

    @Test
    fun settingsThatResolveTheSame_sendOnlyOnce() {
        val rule = publishesOnMain.copy(mqttSend = listOf(RuleMqtt(1), RuleMqtt(2, broker = "broker.hivemq.com", port = 1883, scheme = "tcp")))
        val routes = ConnectionPlan.build(listOf(rule), mainMqtt, mainTelegram, mainSecrets) { emptyMap() }.routing.mqttSend(2L)
        assertEquals(1, routes.size)
    }

    private companion object {
        val TOKEN_A = "123456789:" + "A".repeat(35)
        val TOKEN_B = "987654321:" + "B".repeat(35)
    }
}
