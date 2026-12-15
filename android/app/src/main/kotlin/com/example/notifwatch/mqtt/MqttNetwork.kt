package com.example.notifwatch.mqtt

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.example.notifwatch.R
import com.example.notifwatch.system.SystemAccess
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttException
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** Result of "Test connection": a readable report plus the endpoint that worked, if any. */
data class MqttDiagnosis(
    val report: String,
    val workingEndpoint: MqttEndpoint?,
    /** True when the working endpoint uses another scheme or port than the settings (offer "Apply"). */
    val differsFromSettings: Boolean,
)

/**
 * Network helpers for MQTT that work without the monitoring service. All functions here block: call
 * them off the main thread.
 */
object MqttNetwork {

    private const val PROBE_TIMEOUT_MS = 2_500
    private const val PROBE_STAGGER_MS = 250L

    fun connectOptions(
        user: String,
        password: String,
        timeoutSeconds: Int = 15,
    ): MqttConnectOptions = MqttConnectOptions().apply {
        // Off: MqttConnection reconnects with a new client, because Paho's own reconnect can stop for good.
        isAutomaticReconnect = false
        isCleanSession = true
        connectionTimeout = timeoutSeconds
        keepAliveInterval = 30
        // ssl/wss: the broker's certificate must match its host name.
        isHttpsHostnameVerificationEnabled = true
        if (user.isNotBlank()) userName = user
        // Some brokers (flespi) use a token as user name with an EMPTY password: send it only if set.
        if (password.isNotEmpty()) this.password = password.toCharArray()
    }

    /** A useful error text: Paho's own message is generic, the real cause (with the IP) is in getCause(). */
    fun describe(error: Throwable): String = when (error) {
        is MqttException -> {
            val cause = error.cause?.let { " / ${it.javaClass.simpleName}: ${it.message}" } ?: ""
            "${error.message} [reason ${error.reasonCode}]$cause"
        }
        else -> "${error.javaClass.simpleName}: ${error.message}"
    }

    /** Short random client id: some public brokers allow 23 characters, and equal ids kick each other out. */
    fun newClientId(prefix: String): String = prefix + Random.nextInt(1 shl 24).toString(16)

    /**
     * Paho connects through `InetSocketAddress(host, port)`, which takes exactly one address from DNS.
     * On phones with IPv6 that is usually an IPv6 address, and when the carrier's IPv6 route to the
     * host is broken Paho fails with reason 32103 although the host's IPv4 addresses work. So this
     * returns [endpoint] with its host replaced by a reachable IP when the preferred address is
     * unreachable. It returns [endpoint] unchanged when the preferred address works (the broker may
     * move, so the host name is better), for TLS (an IP would break certificate checks) and for IPs.
     */
    fun pickReachableAddress(endpoint: MqttEndpoint, report: ((String) -> Unit)? = null): MqttEndpoint {
        if (endpoint.usesTls || MqttEndpoint.isIpLiteral(endpoint.host)) return endpoint
        val all = resolveAll(endpoint.host)
        if (all.size <= 1) return endpoint

        val preferred = addressPahoWouldUse(endpoint.host, endpoint.port) ?: all.first()
        // Phase 1: the preferred address against one of the other family (at most two sockets).
        val firstRound = LinkedHashSet<InetAddress>().apply {
            add(preferred)
            all.firstOrNull { (it is Inet6Address) != (preferred is Inet6Address) }?.let { add(it) }
        }
        var winner = race(firstRound.toList(), endpoint.port)
        // Phase 2, only if both failed: the remaining addresses one by one.
        if (winner == null) {
            winner = all.firstOrNull { it !in firstRound && canConnect(it, endpoint.port) == null }
        }
        if (winner == null || winner == preferred) return endpoint
        val ip = winner.hostAddress ?: return endpoint
        report?.invoke(ip)
        return endpoint.copy(host = if (winner is Inet6Address) "[$ip]" else ip)
    }

    /** Full test up to SUBSCRIBE, then disconnects. Returns null on success, else the error text. */
    fun testConnection(endpoint: MqttEndpoint, topic: String, user: String, password: String): String? {
        var client: MqttClient? = null
        return try {
            client = MqttClient(endpoint.uri, newClientId("nwtest"), MemoryPersistence())
            client.connect(connectOptions(user, password, timeoutSeconds = 10))
            if (topic.isNotBlank()) client.subscribe(topic, 1)
            null
        } catch (e: Exception) {
            describe(e)
        } finally {
            runCatching { if (client?.isConnected == true) client.disconnect(500) }
            runCatching { client?.close() }
        }
    }

    /**
     * The multi-line report behind "Test connection". Tries the MQTT protocol first (exactly what
     * MONITOR does), so the result cannot contradict the real connection.
     */
    fun diagnose(
        context: Context,
        rawHost: String,
        port: Int,
        scheme: String,
        topic: String,
        user: String,
        password: String,
    ): MqttDiagnosis {
        val primary = MqttEndpoint.parse(rawHost, port, scheme)
        if (primary.host.isBlank()) return MqttDiagnosis(context.getString(R.string.mqtt_diag_host_empty), null, false)

        val out = StringBuilder()
        out.append(context.getString(R.string.mqtt_diag_network, networkType(context))).append('\n')
        if (SystemAccess.needsLocalNetworkPermission(context, primary.host)) {
            out.append(context.getString(R.string.mqtt_diag_local_permission)).append("\n\n")
        }

        val started = System.currentTimeMillis()
        val addresses = resolveAll(primary.host)
        if (addresses.isEmpty() && !MqttEndpoint.isIpLiteral(primary.host)) {
            out.append(context.getString(R.string.mqtt_diag_dns_failed, primary.host))
            return MqttDiagnosis(out.toString(), null, false)
        }
        val elapsed = (System.currentTimeMillis() - started).toInt()
        out.append(context.resources.getQuantityString(R.plurals.mqtt_diag_dns, addresses.size, addresses.size, primary.host, elapsed)).append('\n')
        val pahoChoice = addressPahoWouldUse(primary.host, primary.port)
        for (address in addresses) {
            out.append("   ").append(if (address is Inet6Address) "IPv6 " else "IPv4 ").append(address.hostAddress)
            if (address == pahoChoice) out.append("  ").append(context.getString(R.string.mqtt_diag_picked))
            out.append('\n')
        }
        out.append('\n')

        var working: MqttEndpoint? = null
        var locked = false
        for (candidate in MqttEndpoint.withFallbacks(primary)) {
            val ready = pickReachableAddress(candidate)
            if (ready.host != candidate.host) {
                out.append("     ").append(context.getString(R.string.mqtt_diag_locked, ready.host)).append('\n')
            }
            val error = testConnection(ready, topic, user, password)
            if (error == null) {
                out.append(context.getString(R.string.mqtt_diag_ok, ready.uri)).append('\n')
                working = candidate          // keep the host NAME, not the IP
                locked = ready.host != candidate.host
                break
            }
            out.append(context.getString(R.string.mqtt_diag_failed, ready.uri)).append("\n      ").append(error).append('\n')
        }

        out.append('\n')
        // A different ADDRESS is not a settings change: the app handles it on every connect.
        val differs = working != null && (working.scheme != primary.scheme || working.port != primary.port)
        out.append(
            when {
                working == null -> context.getString(R.string.mqtt_diag_none_worked)
                differs -> context.getString(R.string.mqtt_diag_use_other, working.scheme, working.port)
                locked -> context.getString(R.string.mqtt_diag_correct_locked)
                else -> context.getString(R.string.mqtt_diag_correct)
            }
        )
        return MqttDiagnosis(out.toString(), working, differs)
    }

    private fun networkType(context: Context): String {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
            ?: return context.getString(R.string.network_unknown)
        val capabilities = connectivity.activeNetwork?.let { connectivity.getNetworkCapabilities(it) }
            ?: return context.getString(R.string.network_none)
        val kinds = buildList {
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add(context.getString(R.string.network_wifi))
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add(context.getString(R.string.network_mobile))
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add(context.getString(R.string.network_ethernet))
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add(context.getString(R.string.network_vpn))
        }
        val name = if (kinds.isEmpty()) context.getString(R.string.network_other) else kinds.joinToString("+")
        val validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        return if (validated) name else context.getString(R.string.network_not_validated, name)
    }

    private fun resolveAll(host: String): List<InetAddress> =
        runCatching { InetAddress.getAllByName(host).toList() }.getOrDefault(emptyList())

    /** The single address `InetSocketAddress(host, port)` (and therefore Paho) would use. */
    private fun addressPahoWouldUse(host: String, port: Int): InetAddress? =
        runCatching { InetSocketAddress(host, port).address }.getOrNull()

    /** Null when a TCP connection to [address] opens within the timeout, else the error text. */
    private fun canConnect(address: InetAddress, port: Int): String? = try {
        Socket().use { it.connect(InetSocketAddress(address, port), PROBE_TIMEOUT_MS) }
        null
    } catch (e: Exception) {
        "${e.javaClass.simpleName}: ${e.message}"
    }

    /**
     * Connects to all [addresses] at once (each later one starts [PROBE_STAGGER_MS] after the previous,
     * giving the preferred address a head start) and returns the first that answers, or null.
     */
    private fun race(addresses: List<InetAddress>, port: Int): InetAddress? {
        if (addresses.isEmpty()) return null
        if (addresses.size == 1) return addresses[0].takeIf { canConnect(it, port) == null }
        val winners = ArrayBlockingQueue<InetAddress>(addresses.size)
        addresses.forEachIndexed { index, address ->
            Thread({
                try {
                    if (index > 0) Thread.sleep(PROBE_STAGGER_MS * index)
                    if (canConnect(address, port) == null) winners.offer(address)
                } catch (e: InterruptedException) {
                    // The race is over for this probe.
                }
            }, "notifwatch-mqtt-probe").apply { isDaemon = true }.start()
        }
        val waitMs = PROBE_TIMEOUT_MS + PROBE_STAGGER_MS * (addresses.size - 1) + 400
        return winners.poll(waitMs, TimeUnit.MILLISECONDS)
    }
}
