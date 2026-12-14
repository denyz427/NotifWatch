package com.example.notifwatch.mqtt

import java.security.MessageDigest
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/**
 * The message format shared with scripts/mqtt_sender.py and scripts/mqtt_listener.py: changing
 * anything here breaks them. Without a shared secret the payload is the command itself, unsigned.
 * With a secret it is `sig:ts:command`: `ts` is Unix time in seconds (may have decimals), `sig` the
 * first 16 hex characters of HMAC-SHA256(secret, "ts:command"). Messages older or newer than
 * [MAX_CLOCK_DIFFERENCE_SECONDS] are refused, so a recorded message cannot be replayed later.
 */
object MqttSignature {

    const val MAX_CLOCK_DIFFERENCE_SECONDS = 5.0
    private const val SIGNATURE_HEX_CHARS = 16
    private const val ALGORITHM = "HmacSHA256"

    /** Payload to publish for [command]: signed when [secret] is not empty. */
    fun sign(command: String, secret: String, nowMs: Long = System.currentTimeMillis()): String {
        if (secret.isEmpty()) return command
        // Seconds with three decimals; the verifier signs the timestamp text exactly as received.
        val timestamp = String.format(Locale.ROOT, "%d.%03d", nowMs / 1000, nowMs % 1000)
        return "${hmacHex(secret, "$timestamp:$command")}:$timestamp:$command"
    }

    /** The command inside [payload] when it is valid (and fresh, with a secret); otherwise null. */
    fun verify(payload: String, secret: String, nowMs: Long = System.currentTimeMillis()): String? {
        if (secret.isEmpty()) return payload.trim().ifEmpty { null }

        val parts = payload.split(':', limit = 3)
        if (parts.size < 3) return null
        val (signature, timestamp, command) = parts
        // NaN would pass the age check below, so such a message would never expire.
        val sentAt = timestamp.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        if (abs(nowMs / 1000.0 - sentAt) > MAX_CLOCK_DIFFERENCE_SECONDS) return null

        val expected = hmacHex(secret, "$timestamp:$command")
        // Constant-time comparison, like hmac.compare_digest in Python.
        val valid = MessageDigest.isEqual(
            signature.toByteArray(Charsets.UTF_8),
            expected.toByteArray(Charsets.UTF_8),
        )
        return if (valid) command else null
    }

    private fun hmacHex(secret: String, message: String): String {
        val mac = Mac.getInstance(ALGORITHM)
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), ALGORITHM))
        val digest = mac.doFinal(message.toByteArray(Charsets.UTF_8))
        val hex = CharArray(SIGNATURE_HEX_CHARS)
        for (i in 0 until SIGNATURE_HEX_CHARS / 2) {
            val b = digest[i].toInt() and 0xFF
            hex[i * 2] = HEX_DIGITS[b ushr 4]
            hex[i * 2 + 1] = HEX_DIGITS[b and 0x0F]
        }
        return String(hex)
    }

    private val HEX_DIGITS = "0123456789abcdef".toCharArray()
}
