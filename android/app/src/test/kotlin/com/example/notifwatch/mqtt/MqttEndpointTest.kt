package com.example.notifwatch.mqtt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MqttEndpointTest {

    @Test
    fun hostOnly_usesSchemeAndPortFromSettings() {
        assertEquals(MqttEndpoint("tcp", "broker.hivemq.com", 1883, ""), MqttEndpoint.parse(" broker.hivemq.com ", 1883, "tcp"))
        assertEquals(MqttEndpoint("ws", "broker.hivemq.com", 8000, "/mqtt"), MqttEndpoint.parse("broker.hivemq.com", 8000, "ws"))
    }

    @Test
    fun fullUri_winsOverSettings() {
        assertEquals(
            MqttEndpoint("wss", "broker.hivemq.com", 8884, "/custom"),
            MqttEndpoint.parse("wss://broker.hivemq.com:8884/custom", 1883, "tcp"),
        )
        // Paho refuses tcp/ssl URIs with a path, so the path is dropped.
        assertEquals(MqttEndpoint("ssl", "h", 8883, ""), MqttEndpoint.parse("ssl://h:8883/mqtt", 1883, "tcp"))
    }

    @Test
    fun ipv6_withBracketsKeepsPort_bareIpv6IsLeftAlone() {
        assertEquals(MqttEndpoint("tcp", "[2001:db8::1]", 1884, ""), MqttEndpoint.parse("[2001:db8::1]:1884", 1883, "tcp"))
        assertEquals(MqttEndpoint("tcp", "2001:db8::1", 1883, ""), MqttEndpoint.parse("2001:db8::1", 1883, "tcp"))
    }

    @Test
    fun invalidPortOrScheme_fallBackToDefaults() {
        assertEquals(8883, MqttEndpoint.parse("h", 0, "ssl").port)
        assertEquals(MqttEndpoint.TCP, MqttEndpoint.parse("ftp://h", 21, "tcp").scheme)
        assertEquals(1883, MqttEndpoint.parse("h", 70_000, "tcp").port)
    }

    @Test
    fun fallbacks_startWithTheUsersChoiceAndCoverEveryScheme() {
        val list = MqttEndpoint.withFallbacks(MqttEndpoint("ws", "h", 8080, "/mqtt"))
        assertEquals(MqttEndpoint("ws", "h", 8080, "/mqtt"), list.first())
        assertEquals(listOf("ws", "wss", "ssl", "tcp"), list.map { it.scheme })
        assertEquals(8884, list[1].port)
    }

    @Test
    fun looksLocal_recognisesHomeNetworkAddresses() {
        for (host in listOf("192.168.1.10", "10.0.0.5", "172.16.0.1", "172.31.255.1", "169.254.1.1", "pi.local", "nas.lan", "[fe80::1]", "fd12::3")) {
            assertTrue(host, MqttEndpoint.looksLocal(host))
        }
        for (host in listOf("broker.hivemq.com", "8.8.8.8", "172.32.0.1", "192.169.0.1", "2001:db8::1", "fcbroker.com")) {
            assertFalse(host, MqttEndpoint.looksLocal(host))
        }
    }
}
