package com.example.notifwatch.mqtt

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MqttTopicTest {

    @Test
    fun validFilters() {
        for (filter in listOf("a", "a/b", "a/+/c", "a/#", "#", "+", "+/+", "/a", "a//b")) {
            assertTrue(filter, MqttTopic.isValidFilter(filter))
        }
    }

    @Test
    fun invalidFilters() {
        for (filter in listOf("", "a/b#", "a/#/c", "a+", "a/+b", "#/a")) {
            assertFalse(filter, MqttTopic.isValidFilter(filter))
        }
    }

    @Test
    fun plusMatchesExactlyOneLevel() {
        assertTrue(MqttTopic.matches("home/+/alarm", "home/kitchen/alarm"))
        assertFalse(MqttTopic.matches("home/+/alarm", "home/kitchen/door/alarm"))
        assertTrue(MqttTopic.matches("+/+", "/finance"))
        assertFalse(MqttTopic.matches("+", "a/b"))
    }

    @Test
    fun hashMatchesTheParentAndEveryLevelBelow() {
        assertTrue(MqttTopic.matches("sport/#", "sport"))
        assertTrue(MqttTopic.matches("sport/#", "sport/tennis/player1"))
        assertTrue(MqttTopic.matches("#", "anything/at/all"))
        assertFalse(MqttTopic.matches("sport/#", "sports"))
    }

    @Test
    fun exactTopics_matchOnlyThemselves() {
        assertTrue(MqttTopic.matches("laptop/alarm", "laptop/alarm"))
        assertFalse(MqttTopic.matches("laptop/alarm", "laptop/alarm2"))
        assertFalse(MqttTopic.matches("laptop/alarm", "laptop"))
    }

    @Test
    fun dollarTopics_areNotMatchedByALeadingWildcard() {
        assertFalse(MqttTopic.matches("#", "\$SYS/broker/uptime"))
        assertFalse(MqttTopic.matches("+/broker/uptime", "\$SYS/broker/uptime"))
        assertTrue(MqttTopic.matches("\$SYS/#", "\$SYS/broker/uptime"))
    }
}
