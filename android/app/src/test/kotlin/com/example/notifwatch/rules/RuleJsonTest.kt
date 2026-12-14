package com.example.notifwatch.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleJsonTest {

    /** Rules exactly as version 1 stored them; the second is a 1.0 rule with the "kw" list. */
    private val version1Json = """
        [
          {"id":1700000000001,"name":"Price alert","pkgs":["com.example.markets"],"kwx":"(gold || silver) && rally",
           "ex":["demo"],"ww":true,"sound":"content://media/internal/audio/media/12","asec":90,"mqtt":"ring-now","on":true},
          {"id":1700000000002,"name":"Old list","pkgs":[],"kw":["bank","transfer"],"ex":[],"ww":false,"sound":"__none__","asec":0,"on":false}
        ]
    """.trimIndent()

    @Test
    fun version1Rules_keepTheirBehaviour() {
        val rules = RuleJson.fromJson(version1Json)
        assertEquals(2, rules.size)

        val priceAlert = rules[0]
        assertEquals(1700000000001, priceAlert.id)
        assertEquals("(gold || silver) && rally", priceAlert.keywordExpression)
        assertEquals(setOf("com.example.markets"), priceAlert.appPackages)
        assertEquals(listOf("demo"), priceAlert.exclusions)
        assertTrue(priceAlert.wholeWord)
        assertEquals(90, priceAlert.alarmSeconds)
        assertEquals("ring-now", priceAlert.mqttCommand)
        // A rule from before 2.1 has no MQTT switch: it listens to MQTT because it has a command.
        assertTrue(priceAlert.watchMqtt)
        // Fields added in version 2 default to the old behaviour: notifications only, alarm on, no messages.
        assertTrue(priceAlert.watchNotifications)
        assertFalse(priceAlert.watchTelegram)
        assertTrue(priceAlert.ringAlarm)
        assertFalse(priceAlert.publishMqtt)
        assertFalse(priceAlert.sendTelegram)
        // Version 2.2's settings lists: one empty (main) setting each, with the ids that 2.1's secrets map to.
        assertEquals(listOf(RuleMqtt(1)), priceAlert.mqttListen)
        assertEquals(listOf(RuleMqtt(2)), priceAlert.mqttSend)
        assertEquals(listOf(RuleTelegram(3)), priceAlert.telegramListen)
        assertEquals(listOf(RuleTelegram(4)), priceAlert.telegramSend)

        val old = rules[1]
        assertEquals("bank || transfer", old.keywordExpression)
        assertEquals(Rule.SOUND_NONE, old.soundUri)
        assertFalse(old.enabled)
        assertFalse(old.watchMqtt)
    }

    @Test
    fun version2Rules_keepTheirChatAndCommand() {
        val rules = RuleJson.fromJson(
            """[{"id":3,"name":"v2","src_n":false,"src_t":true,"kwx":"alert","mqtt":"go","tg":true,"tg_chat":"@channel","tg_msg":"{rule}"}]"""
        )
        val rule = rules.single()
        assertTrue(rule.watchMqtt)
        assertEquals("go", rule.mqttCommand)
        assertEquals(listOf(RuleTelegram(4, listOf("@channel"))), rule.telegramSend)
        assertEquals(listOf(RuleTelegram(3)), rule.telegramListen)
    }

    @Test
    fun version21Rules_becomeOneListenAndOneSendSetting() {
        val rule = RuleJson.fromJson(
            """[{"id":8,"name":"v2.1","src_m":true,"mqtt":"go","pub":true,"pub_topic":"out",
                "mqtt_conn":{"host":"test.mosquitto.org","port":1883,"type":"tcp","topic":"phone/cmd","user":"u"},
                "tg_conn":{"chats":[123456789,-1001234567890]},"tg_chat":"@channel"}]"""
        ).single()
        val own = RuleMqtt(1, broker = "test.mosquitto.org", port = 1883, scheme = "tcp", topic = "phone/cmd", user = "u")
        assertEquals(listOf(own), rule.mqttListen)
        // 2.1 published to the rule's topic, so the send setting has none of its own.
        assertEquals(listOf(own.copy(id = 2, topic = "")), rule.mqttSend)
        assertEquals(listOf(RuleTelegram(3, listOf("123456789", "-1001234567890"))), rule.telegramListen)
        assertEquals(listOf(RuleTelegram(4, listOf("@channel"))), rule.telegramSend)
    }

    @Test
    fun repeatedSettingIds_getNewIds() {
        val rule = RuleJson.fromJson("""[{"id":1,"name":"r","mqtt_listen":[{"id":5},{"id":5}],"tg_send":[{"id":5},{"id":0}]}]""").single()
        val ids = rule.mqttListen.map { it.id } + rule.telegramSend.map { it.id }
        assertEquals(4, ids.toSet().size)
        assertEquals(5, ids.first())
    }

    @Test
    fun switchedOffMqtt_keepsItsCommand() {
        val rule = Rule(id = 9, name = "Paused", watchMqtt = false, mqttCommand = "cmd")
        val read = RuleJson.fromJson(RuleJson.toJson(listOf(rule))).single()
        assertFalse(read.watchMqtt)
        assertEquals("cmd", read.mqttCommand)
    }

    @Test
    fun invalidStoredPort_meansAutomatic() {
        val rule = RuleJson.fromJson("""[{"id":1,"name":"p","mqtt_listen":[{"id":1,"host":"h","port":70000}]}]""").single()
        assertEquals(RuleMqtt.AUTOMATIC_PORT, rule.mqttListen.single().port)
        assertEquals("h", rule.mqttListen.single().broker)
    }

    @Test
    fun writeThenRead_roundTripsEveryField() {
        val rule = Rule(
            id = 42, name = "All fields", enabled = false, watchNotifications = false, watchTelegram = true,
            keywordExpression = "a && !b", exclusions = listOf("x", "y z"), wholeWord = true,
            appPackages = setOf("p.one", "p.two"), watchMqtt = true, mqttCommand = "cmd", ringAlarm = false, soundUri = "content://s",
            alarmSeconds = 125, publishMqtt = true, mqttPublishTopic = "phone/alerts", mqttPublishMessage = "{rule}",
            sendTelegram = true, telegramMessage = "hi {text}",
            mqttListen = listOf(RuleMqtt(1, broker = "wss://broker.example.com/mqtt", port = 8884, scheme = "wss", topic = "home/+/alarm", user = "me"), RuleMqtt(2)),
            mqttSend = listOf(RuleMqtt(3, topic = "own/out")),
            telegramListen = listOf(RuleTelegram(4, listOf("123456789", "-1001234567890"))),
            telegramSend = listOf(RuleTelegram(5, listOf("@channel", "123456789")), RuleTelegram(6)),
        )
        assertEquals(listOf(rule), RuleJson.fromJson(RuleJson.toJson(listOf(rule))))
    }

    @Test
    fun brokenInput_neverThrows() {
        assertEquals(emptyList<Rule>(), RuleJson.fromJson(""))
        assertEquals(emptyList<Rule>(), RuleJson.fromJson("not json"))
        assertEquals(emptyList<Rule>(), RuleJson.fromJson("{\"a\":1}"))
        // One broken entry does not drop the others.
        val rules = RuleJson.fromJson("""[42, {"id":5,"name":"ok","kwx":"a"}]""")
        assertEquals(listOf(5L), rules.map { it.id })
    }

    @Test
    fun duplicateIds_areMadeUnique() {
        val rules = RuleJson.fromJson("""[{"id":7,"name":"a"},{"id":7,"name":"b"}]""")
        assertEquals(2, rules.size)
        assertEquals(2, rules.map { it.id }.toSet().size)
        assertEquals(listOf("a", "b"), rules.map { it.name })
    }
}
