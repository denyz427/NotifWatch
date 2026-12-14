package com.example.notifwatch.mqtt

/** A normalised MQTT broker address. [path] is used by ws/wss only. */
data class MqttEndpoint(
    val scheme: String,
    val host: String,
    val port: Int,
    val path: String,
) {
    val uri: String get() = "$scheme://$host:$port$path"
    val usesTls: Boolean get() = scheme == SSL || scheme == WSS

    override fun toString(): String = uri

    companion object {
        const val TCP = "tcp"
        const val SSL = "ssl"
        const val WS = "ws"
        const val WSS = "wss"
        val SCHEMES = listOf(TCP, SSL, WS, WSS)

        private const val DEFAULT_WEBSOCKET_PATH = "/mqtt"
        private val IPV4_LITERAL = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

        /**
         * The ports of the public HiveMQ broker. tcp 1883 and ssl 8883 are standard on nearly every
         * broker; ws/wss have no standard (HiveMQ 8000/8884, EMQX 8083/8084, Mosquitto 8080/8081),
         * which is why a port the user typed is never replaced.
         */
        fun defaultPort(scheme: String): Int = when (scheme) {
            SSL -> 8883
            WS -> 8000
            WSS -> 8884
            else -> 1883
        }

        /** The connection type written in an address such as `wss://host/mqtt`, or null when there is none. */
        fun schemeIn(rawHost: String): String? {
            val end = rawHost.indexOf("://")
            if (end <= 0) return null
            return rawHost.substring(0, end).trim().lowercase().takeIf { it in SCHEMES }
        }

        /**
         * Accepts what people paste: `broker.hivemq.com`, `broker.hivemq.com/mqtt`,
         * `[2001:db8::1]:1883`, `ws://broker.hivemq.com:8000/mqtt`. A scheme or port written in the
         * address wins over [scheme] and [port]. ws/wss without a path get `/mqtt` (HiveMQ and
         * Mosquitto default); tcp/ssl lose any path, because Paho rejects such URIs with
         * IllegalArgumentException.
         */
        fun parse(rawHost: String, port: Int, scheme: String): MqttEndpoint {
            var host = rawHost.trim()
            var resolvedScheme = scheme.trim().lowercase().ifBlank { TCP }
            var resolvedPort = port

            val schemeEnd = host.indexOf("://")
            if (schemeEnd > 0) {
                resolvedScheme = host.substring(0, schemeEnd).lowercase()
                host = host.substring(schemeEnd + 3)
            }
            if (resolvedScheme !in SCHEMES) resolvedScheme = TCP

            var path = ""
            val slash = host.indexOf('/')
            if (slash >= 0) {
                path = host.substring(slash)
                host = host.substring(0, slash)
            }

            // An IPv6 address without brackets cannot be told apart from host:port: leave it alone.
            val bareIpv6 = host.count { it == ':' } > 1 && !host.contains(']')
            val colon = host.lastIndexOf(':')
            if (colon > 0 && !bareIpv6 && colon > host.lastIndexOf(']')) {
                host.substring(colon + 1).toIntOrNull()?.let { resolvedPort = it }
                host = host.substring(0, colon)
            }

            val websocket = resolvedScheme == WS || resolvedScheme == WSS
            if (path == "/") path = ""
            if (websocket && path.isEmpty()) path = DEFAULT_WEBSOCKET_PATH
            if (!websocket) path = ""
            if (resolvedPort !in 1..65535) resolvedPort = defaultPort(resolvedScheme)

            return MqttEndpoint(resolvedScheme, host.trim(), resolvedPort, path)
        }

        /**
         * The user's endpoint first, then the other schemes on their default ports, ordered from the
         * one most often allowed through firewalls to the one most often blocked. For brokers other
         * than HiveMQ the extra candidates usually fail fast; a firewall that drops packets makes each
         * one wait for the connect timeout.
         */
        fun withFallbacks(primary: MqttEndpoint): List<MqttEndpoint> =
            listOf(primary) + listOf(WSS, SSL, WS, TCP)
                .filter { it != primary.scheme }
                .map { scheme ->
                    val websocket = scheme == WS || scheme == WSS
                    MqttEndpoint(scheme, primary.host, defaultPort(scheme), if (websocket) DEFAULT_WEBSOCKET_PATH else "")
                }

        fun isIpLiteral(host: String): Boolean =
            host.startsWith("[") || host.contains(':') || IPV4_LITERAL.matches(host)

        /**
         * True when [host] is written as a home-network address (private or link-local IPv4, IPv6
         * link-local or unique-local, or a .local/.lan/.home/.internal name). Android 17 then needs
         * the local network permission.
         */
        fun looksLocal(host: String): Boolean {
            val h = host.trim().lowercase().removePrefix("[").removeSuffix("]")
            if (h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home") || h.endsWith(".internal")) return true
            if (IPV4_LITERAL.matches(h)) {
                val parts = h.split('.').map { it.toIntOrNull() ?: return false }
                val (a, b) = parts
                return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254)
            }
            return h.contains(':') && (h.startsWith("fe80:") || h.startsWith("fc") || h.startsWith("fd"))
        }
    }
}
