package com.example.notifwatch.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RuleMatcherTest {

    private val markets = Rule(id = 1, name = "Markets", keywordExpression = "gold", appPackages = setOf("com.example.markets"))
    private val anyApp = Rule(id = 2, name = "Any app", keywordExpression = "gold || transfer", exclusions = listOf("demo"))
    private val telegramOnly = Rule(id = 3, name = "Telegram", keywordExpression = "alert", watchNotifications = false, watchTelegram = true)
    private val mqttOnly = Rule(id = 4, name = "Laptop", watchMqtt = true, mqttCommand = " ring-now ")
    private val disabled = Rule(id = 5, name = "Off", keywordExpression = "transfer", enabled = false, watchMqtt = true, mqttCommand = "off")
    private val mqttSwitchedOff = Rule(id = 6, name = "Paused", watchMqtt = false, mqttCommand = "paused")
    private val mqttWithoutCommand = Rule(id = 7, name = "Empty", watchMqtt = true)

    private val matcher = RuleMatcher(listOf(markets, anyApp, telegramOnly, mqttOnly, disabled, mqttSwitchedOff, mqttWithoutCommand))

    @Test
    fun firstMatchingRuleWins_inListOrder() {
        assertEquals(markets, matcher.matchNotification("com.example.markets", "gold rally"))
        assertEquals(anyApp, matcher.matchNotification("com.whatsapp", "gold rally"))
    }

    @Test
    fun exclusionsAndDisabledRules_doNotFire() {
        assertNull(matcher.matchNotification("com.whatsapp", "demo transfer"))
        assertEquals(anyApp, matcher.matchNotification("com.bank", "transfer received"))
    }

    @Test
    fun sources_areKeptApart() {
        assertNull(matcher.matchNotification("com.whatsapp", "alert"))
        assertEquals(telegramOnly, matcher.matchTelegram("alert from laptop") { true })
        assertNull(matcher.matchTelegram("gold") { true })
    }

    @Test
    fun telegram_onlyFiresRulesThatAcceptTheBotAndChat() {
        assertNull(matcher.matchTelegram("alert from laptop") { false })
        assertEquals(telegramOnly, matcher.matchTelegram("alert") { it.id == 3L })
    }

    @Test
    fun mqttRules_needTheSwitchACommandAndTheRuleOn() {
        assertEquals(listOf(mqttOnly), matcher.mqttRules)
    }

    @Test
    fun noRules_matchNothing() {
        val empty = RuleMatcher(emptyList())
        assertNull(empty.matchNotification("p", "anything"))
        assertNull(empty.matchTelegram("anything") { true })
        assertEquals(emptyList<Rule>(), empty.mqttRules)
    }
}
