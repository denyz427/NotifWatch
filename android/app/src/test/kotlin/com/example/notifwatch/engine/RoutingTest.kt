package com.example.notifwatch.engine

import com.example.notifwatch.mqtt.MqttEndpoint
import com.example.notifwatch.rules.Rule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutingTest {

    private val mainLink = MqttLink(MqttEndpoint("tcp", "broker.hivemq.com", 1883, ""), "", "")
    private val otherLink = MqttLink(MqttEndpoint("tcp", "test.mosquitto.org", 1883, ""), "", "")

    private val first = Rule(id = 1, name = "First", watchMqtt = true, mqttCommand = "go")
    private val second = Rule(id = 2, name = "Second", watchMqtt = true, mqttCommand = "go")
    private val wildcard = Rule(id = 3, name = "Wildcard", watchMqtt = true, mqttCommand = "ring")
    private val elsewhere = Rule(id = 4, name = "Elsewhere", watchMqtt = true, mqttCommand = "go")
    private val listening = listOf(first, second, wildcard, elsewhere)

    private val routing = Routing(
        mapOf(
            1L to RuleRoutes(mqttListen = listOf(RuleMqttRoute(mainLink, "laptop/cmd", "s1"))),
            2L to RuleRoutes(mqttListen = listOf(RuleMqttRoute(mainLink, "laptop/cmd", "s1"))),
            3L to RuleRoutes(mqttListen = listOf(RuleMqttRoute(otherLink, "x/y", ""), RuleMqttRoute(mainLink, "home/+/alarm", ""))),
            4L to RuleRoutes(mqttListen = listOf(RuleMqttRoute(otherLink, "laptop/cmd", "s1"))),
            5L to RuleRoutes(telegramListen = listOf(TelegramListenRoute("987654321:" + "B".repeat(35), setOf(222L)), TelegramListenRoute(TOKEN, setOf(111L)))),
        )
    )

    private val verifyCalls = ArrayList<String>()
    /** Stand-in for MqttSignature.verify: "<secret>|<command>" is valid for that secret. */
    private val verify: (String, String) -> String? = { payload, secret ->
        verifyCalls += secret
        if (secret.isEmpty()) payload else payload.removePrefix("$secret|").takeIf { payload.startsWith("$secret|") }
    }

    @Test
    fun firstListeningRuleOnTheConnectionAndTopic_fires() {
        assertEquals(MqttMatch.Fired(first, "go"), routing.matchMqtt(listening, mainLink, "laptop/cmd", "s1|go", verify))
        assertEquals(MqttMatch.Fired(elsewhere, "go"), routing.matchMqtt(listening, otherLink, "laptop/cmd", "s1|go", verify))
    }

    @Test
    fun eachSharedSecret_checksAMessageOnce() {
        routing.matchMqtt(listening, mainLink, "laptop/cmd", "s1|unknown", verify)
        assertEquals(listOf("s1"), verifyCalls)
    }

    @Test
    fun wildcardTopics_match() {
        assertEquals(MqttMatch.Fired(wildcard, "ring"), routing.matchMqtt(listening, mainLink, "home/kitchen/alarm", "ring", verify))
    }

    @Test
    fun outcomes_whenNothingFires() {
        assertEquals(MqttMatch.NoListener, routing.matchMqtt(listening, mainLink, "other/topic", "go", verify))
        assertEquals(MqttMatch.Rejected, routing.matchMqtt(listening, mainLink, "laptop/cmd", "wrong|go", verify))
        assertEquals(MqttMatch.NoRule("stop"), routing.matchMqtt(listening, mainLink, "laptop/cmd", "s1|stop", verify))
    }

    @Test
    fun rulesWithoutARoute_neverFire() {
        val unrouted = Rule(id = 9, name = "No route", watchMqtt = true, mqttCommand = "go")
        assertEquals(MqttMatch.NoListener, routing.matchMqtt(listOf(unrouted), mainLink, "laptop/cmd", "s1|go", verify))
    }

    @Test
    fun telegram_checksBotAndChatOfEachListenSetting() {
        assertTrue(routing.acceptsTelegram(5L, TOKEN, 111L))
        assertTrue(routing.acceptsTelegram(5L, "987654321:" + "B".repeat(35), 222L))
        assertFalse(routing.acceptsTelegram(5L, TOKEN, 222L))
        assertFalse(routing.acceptsTelegram(5L, "987654321:" + "B".repeat(35), 111L))
        assertFalse(routing.acceptsTelegram(6L, TOKEN, 111L))
    }

    private companion object {
        val TOKEN = "123456789:" + "A".repeat(35)
    }
}
