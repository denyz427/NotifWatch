package com.example.notifwatch.engine

import com.example.notifwatch.data.ConnectionSecrets
import com.example.notifwatch.data.MqttSettings
import com.example.notifwatch.data.TelegramSettings
import com.example.notifwatch.mqtt.MqttEndpoint
import com.example.notifwatch.rules.RuleMqtt
import com.example.notifwatch.rules.RuleTelegram
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionResolverTest {

    private val main = MqttSettings(broker = "broker.hivemq.com", port = 8000, scheme = "ws", topic = "laptop/cmd", user = "me")
    private val mainSecrets = ConnectionSecrets(mqttPassword = "main-pass", mqttSharedSecret = "main-secret", telegramToken = TOKEN_A)
    private val none = ConnectionSecrets()

    private fun listen(setting: RuleMqtt, secrets: ConnectionSecrets = none) = ConnectionResolver.mqttListen(setting, secrets, main, mainSecrets)

    @Test
    fun emptySetting_usesEveryMainValue() {
        val route = listen(RuleMqtt(1))!!
        assertEquals(MqttEndpoint("ws", "broker.hivemq.com", 8000, "/mqtt"), route.link.endpoint)
        assertEquals("me", route.link.user)
        assertEquals("main-pass", route.link.password)
        assertEquals("laptop/cmd", route.topic)
        assertEquals("main-secret", route.sharedSecret)
        assertEquals(ConnectionResolver.mainMqttLink(main, mainSecrets), route.link)
    }

    @Test
    fun ownFields_replaceOnlyThemselves() {
        val route = listen(RuleMqtt(1, topic = "phone/a"), ConnectionSecrets(mqttSharedSecret = "own"))!!
        assertEquals("phone/a", route.topic)
        assertEquals("own", route.sharedSecret)
        assertEquals(ConnectionResolver.mainMqttLink(main, mainSecrets), route.link)
    }

    @Test
    fun sendTopic_defaultsToTheRulesTopic_notTheMainListenTopic() {
        val inherited = ConnectionResolver.mqttSend(RuleMqtt(1), none, "apps/out", main, mainSecrets)!!
        assertEquals("apps/out", inherited.topic)
        val own = ConnectionResolver.mqttSend(RuleMqtt(1, topic = "other/out"), none, "apps/out", main, mainSecrets)!!
        assertEquals("other/out", own.topic)
        assertEquals("", ConnectionResolver.mqttSend(RuleMqtt(1), none, "", main, mainSecrets)!!.topic)
    }

    @Test
    fun ownBroker_neverReceivesTheMainLogin() {
        val route = listen(RuleMqtt(1, broker = "test.mosquitto.org"))!!
        assertEquals("", route.link.user)
        assertEquals("", route.link.password)
        // Everything else still falls back: type, port, topic and shared secret.
        assertEquals(MqttEndpoint("ws", "test.mosquitto.org", 8000, "/mqtt"), route.link.endpoint)
        assertEquals("laptop/cmd", route.topic)
        assertEquals("main-secret", route.sharedSecret)
    }

    @Test
    fun ownBroker_usesItsOwnLogin() {
        val route = listen(RuleMqtt(1, broker = "test.mosquitto.org", user = "rw"), ConnectionSecrets(mqttPassword = "readwrite"))!!
        assertEquals("rw", route.link.user)
        assertEquals("readwrite", route.link.password)
    }

    @Test
    fun theMainHostTypedAgain_stillGetsTheMainLogin() {
        val route = listen(RuleMqtt(1, broker = "BROKER.hivemq.com", scheme = "tcp"))!!
        assertEquals("me", route.link.user)
        assertEquals("main-pass", route.link.password)
        assertEquals(MqttEndpoint("tcp", "BROKER.hivemq.com", 1883, ""), route.link.endpoint)
    }

    @Test
    fun automaticPort_followsTheTypeTheSettingSets() {
        fun port(setting: RuleMqtt) = listen(setting)!!.link.endpoint.port
        assertEquals(8000, port(RuleMqtt(1)))                                   // main port
        assertEquals(8884, port(RuleMqtt(1, scheme = "wss")))                   // standard port of the own type
        assertEquals(1234, port(RuleMqtt(1, scheme = "wss", port = 1234)))      // own port wins
        assertEquals(8000, port(RuleMqtt(1, broker = "other.example.com")))     // own host, main type and port
        assertEquals(8883, port(RuleMqtt(1, broker = "ssl://other.example.com"))) // type written in the address
    }

    @Test
    fun ownTypeOnTheMainHost_keepsTheMainHost() {
        assertEquals(MqttEndpoint("tcp", "broker.hivemq.com", 1883, ""), listen(RuleMqtt(1, scheme = "tcp"))!!.link.endpoint)
        val mainTcp = MqttSettings(broker = "broker.hivemq.com", port = 1883, scheme = "tcp")
        val wss = ConnectionResolver.mqttListen(RuleMqtt(1, scheme = "wss"), none, mainTcp, mainSecrets)!!
        assertEquals(MqttEndpoint("wss", "broker.hivemq.com", 8884, "/mqtt"), wss.link.endpoint)
    }

    @Test
    fun noBrokerAnywhere_meansNoConnection() {
        assertNull(ConnectionResolver.mqttListen(RuleMqtt(1, topic = "x"), none, MqttSettings(), mainSecrets))
        assertNull(ConnectionResolver.mainMqttLink(MqttSettings(), mainSecrets))
    }

    @Test
    fun telegramListen_fallsBackFieldByField() {
        val mainTelegram = TelegramSettings(allowedChatIds = listOf(111, 222), defaultChat = "@channel")
        val inherited = ConnectionResolver.telegramListen(RuleTelegram(1), none, mainTelegram, mainSecrets)!!
        assertEquals(TOKEN_A, inherited.token)
        assertEquals(setOf(111L, 222L), inherited.allowedChats)
        assertEquals(123456789L, inherited.botId)

        val own = ConnectionResolver.telegramListen(RuleTelegram(1, listOf("333")), ConnectionSecrets(telegramToken = TOKEN_B), mainTelegram, mainSecrets)!!
        assertEquals(TOKEN_B, own.token)
        assertEquals(setOf(333L), own.allowedChats)
    }

    @Test
    fun sendChats_areOwnThenMainDefaultThenFirstMainAllowed() {
        val noDefault = TelegramSettings(allowedChatIds = listOf(111, 222))
        assertEquals(listOf("111"), ConnectionResolver.sendChats(RuleTelegram(1), noDefault))
        assertEquals(listOf("@c"), ConnectionResolver.sendChats(RuleTelegram(1), noDefault.copy(defaultChat = "@c")))
        assertEquals(listOf("333", "@d"), ConnectionResolver.sendChats(RuleTelegram(1, listOf("333", " @d ", "333")), noDefault))
        assertEquals(emptyList<String>(), ConnectionResolver.sendChats(RuleTelegram(1), TelegramSettings()))
    }

    @Test
    fun telegram_needsAValidToken() {
        assertNull(ConnectionResolver.telegramListen(RuleTelegram(1), none, TelegramSettings(), none))
        assertNull(ConnectionResolver.telegramSend(RuleTelegram(1), ConnectionSecrets(telegramToken = "not a token"), TelegramSettings(), none))
    }

    @Test
    fun printedValues_neverShowSecrets() {
        val route = listen(RuleMqtt(1))!!
        val telegram = ConnectionResolver.telegramSend(RuleTelegram(1), none, TelegramSettings(), mainSecrets)!!
        for (text in listOf(route.toString(), telegram.toString(), mainSecrets.toString())) {
            for (secret in listOf("main-pass", "main-secret", TOKEN_A)) {
                assertFalse("$secret printed in $text", secret in text)
            }
        }
    }

    private companion object {
        val TOKEN_A = "123456789:" + "A".repeat(35)
        val TOKEN_B = "987654321:" + "B".repeat(35)
    }
}
