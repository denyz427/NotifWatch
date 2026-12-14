package com.example.notifwatch.ui.rules

import com.example.notifwatch.data.ConnectionSecrets
import com.example.notifwatch.rules.RuleMqtt
import com.example.notifwatch.rules.RuleTelegram
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsDraftTest {

    private val connections = RuleConnections(
        mqttListen = listOf(RuleMqtt(1, broker = "a.example.com", topic = "in")),
        mqttSend = listOf(RuleMqtt(2, broker = "b.example.com"), RuleMqtt(3, topic = "out")),
        telegramSend = listOf(RuleTelegram(4, listOf("@channel", "123"))),
        secrets = mapOf(2 to ConnectionSecrets(mqttPassword = "pw"), 4 to ConnectionSecrets(telegramToken = "token")),
    )

    @Test
    fun anEmptyList_opensWithOneEmptySetting() {
        val draft = connections.draft(SettingsKind.TELEGRAM_LISTEN)
        assertEquals(listOf(TelegramSettingForm(5)), draft.telegram)
    }

    @Test
    fun copy_replacesWithCopiesUnderNewIds_secretsIncluded() {
        val draft = connections.copyInto(connections.draft(SettingsKind.MQTT_LISTEN))
        assertEquals(listOf("b.example.com", ""), draft.mqtt.map { it.broker })
        assertEquals(listOf("pw", ""), draft.mqtt.map { it.password })
        assertTrue(draft.mqtt.none { it.id in setOf(1, 2, 3, 4) })       // the two lists stay independent
        assertEquals(2, draft.ids.size)
    }

    @Test
    fun copyIntoTelegramListen_keepsOnlyChatIds() {
        val draft = connections.copyInto(connections.draft(SettingsKind.TELEGRAM_LISTEN))
        assertEquals("123", draft.telegram.single().chats)
        assertEquals("token", draft.telegram.single().token)
    }

    @Test
    fun identicalSettings_areMergedIntoTheFirst() {
        val draft = SettingsDraft(
            SettingsKind.MQTT_SEND,
            mqtt = listOf(
                MqttSettingForm(7, broker = "x.example.com", password = "p"),
                MqttSettingForm(8, broker = " x.example.com ", password = "p"),   // same after trimming
                MqttSettingForm(9, broker = "x.example.com", password = "other"), // different secret: kept
            ),
        )
        val applied = connections.apply(draft)
        assertEquals(listOf(7, 9), applied.mqttSend.map { it.id })
        // The old send setting's password (id 2) is gone; other lists' secrets (id 4) stay.
        assertEquals(setOf(4, 7, 9), applied.secrets.keys)
    }

    @Test
    fun onlyEmptySettings_meanTheMainSettings() {
        val draft = SettingsDraft(SettingsKind.TELEGRAM_SEND, telegram = listOf(TelegramSettingForm(7), TelegramSettingForm(8)))
        val applied = connections.apply(draft)
        assertEquals(emptyList<RuleTelegram>(), applied.telegramSend)
        assertFalse(4 in applied.secrets)
    }

    @Test
    fun invalidFields_blockDone() {
        assertFalse(SettingsDraft(SettingsKind.MQTT_LISTEN, mqtt = listOf(MqttSettingForm(1, port = "70000"))).isValid)
        assertFalse(SettingsDraft(SettingsKind.MQTT_SEND, mqtt = listOf(MqttSettingForm(1, topic = "a/#"))).isValid)
        assertTrue(SettingsDraft(SettingsKind.MQTT_LISTEN, mqtt = listOf(MqttSettingForm(1, topic = "a/#"))).isValid)
        assertFalse(SettingsDraft(SettingsKind.TELEGRAM_LISTEN, telegram = listOf(TelegramSettingForm(1, chats = "@channel"))).isValid)
        assertTrue(SettingsDraft(SettingsKind.TELEGRAM_SEND, telegram = listOf(TelegramSettingForm(1, chats = "@channel, -100123"))).isValid)
    }
}
