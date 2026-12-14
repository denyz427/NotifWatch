package com.example.notifwatch.mqtt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class MqttSignatureTest {

    // Expected signatures computed with Python's hmac module, as scripts/mqtt_sender.py does:
    // hmac.new(secret, f"{ts}:{cmd}".encode(), hashlib.sha256).hexdigest()[:16]
    @Test
    fun verify_acceptsPayloadSignedByPythonSender() {
        val now = 1_700_000_000_123L
        assertEquals("ring-now", MqttSignature.verify("81d0c2b8c0bf25a1:1700000000.123:ring-now", "key-A", now))
    }

    @Test
    fun verify_acceptsPythonFloatTimestampText() {
        val now = 1_764_565_448_000L
        assertEquals("true", MqttSignature.verify("c7b0068ee54e46bf:1764565447.8237433:true", "shared-secret", now))
    }

    @Test
    fun verify_keepsColonsInsideTheCommand() {
        val now = 1_700_000_001_000L
        assertEquals(
            "cmd:with:colons",
            MqttSignature.verify("9cdec705ec403ffe:1700000000.000:cmd:with:colons", "s:with:colons", now),
        )
    }

    @Test
    fun sign_producesWhatPythonWouldAccept() {
        assertEquals("81d0c2b8c0bf25a1:1700000000.123:ring-now", MqttSignature.sign("ring-now", "key-A", 1_700_000_000_123L))
    }

    @Test
    fun signThenVerify_roundTrips() {
        val now = 1_750_000_000_456L
        val payload = MqttSignature.sign("alarm on", "secret", now)
        assertEquals("alarm on", MqttSignature.verify(payload, "secret", now + 1_000))
    }

    @Test
    fun verify_refusesStaleOrFutureMessages() {
        val payload = MqttSignature.sign("x", "secret", 1_700_000_000_000L)
        assertNull(MqttSignature.verify(payload, "secret", 1_700_000_006_000L))
        assertNull(MqttSignature.verify(payload, "secret", 1_699_999_994_000L))
    }

    @Test
    fun verify_refusesWrongSecretOrTamperedCommand() {
        val now = 1_700_000_000_000L
        val payload = MqttSignature.sign("open", "secret", now)
        assertNull(MqttSignature.verify(payload, "other", now))
        assertNull(MqttSignature.verify(payload.replace(":open", ":close"), "secret", now))
        assertNull(MqttSignature.verify("garbage", "secret", now))
        assertNull(MqttSignature.verify("a:notanumber:cmd", "secret", now))
    }

    @Test
    fun verify_refusesTimesThatAreNotFiniteNumbers() {
        val now = 1_700_000_000_000L
        assertEquals("x", MqttSignature.verify(signedWithTime("1700000000.000", "x", "secret"), "secret", now))
        for (timestamp in listOf("NaN", "Infinity", "-Infinity")) {
            assertNull(timestamp, MqttSignature.verify(signedWithTime(timestamp, "x", "secret"), "secret", now))
        }
    }

    /** A correctly signed payload with any timestamp text, also ones MqttSignature.sign never writes. */
    private fun signedWithTime(timestamp: String, command: String, secret: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val digest = mac.doFinal("$timestamp:$command".toByteArray(Charsets.UTF_8))
        val signature = digest.joinToString("") { "%02x".format(it) }.take(16)
        return "$signature:$timestamp:$command"
    }

    @Test
    fun withoutSecret_theWholePayloadIsTheCommand() {
        assertEquals("ring-now", MqttSignature.sign("ring-now", "", 0))
        assertEquals("ring-now", MqttSignature.verify("  ring-now \n", "", 0))
        assertNull(MqttSignature.verify("   ", "", 0))
    }
}
