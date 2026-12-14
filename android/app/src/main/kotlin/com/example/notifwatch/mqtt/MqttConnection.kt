package com.example.notifwatch.mqtt

import android.content.Context
import com.example.notifwatch.R
import com.example.notifwatch.data.StatusLevel
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * One MQTT connection while MONITOR is on: subscribes to the topics its rules listen on (none: publish
 * only) and publishes the messages of its rules. After [stop] it reports no status and no message.
 */
class MqttConnection(
    private val context: Context,
    private val endpoint: MqttEndpoint,
    private val topics: Set<String>,
    private val user: String,
    private val password: String,
    private val onMessage: (topic: String, payload: String) -> Unit,
    private val onStatus: (StatusLevel, String) -> Unit,
) {
    @Volatile private var client: MqttClient? = null
    @Volatile private var stopped = false
    private var worker: Thread? = null
    // Ends the pause between connection rounds. stop() does not interrupt the worker: Paho would finish
    // an interrupted connect() with nobody left to close it, and MqttNetwork's address race would throw.
    private val stopSignal = CountDownLatch(1)
    // Publishes and subscribes: Paho's blocking calls must never run on its own callback thread.
    private val io: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "notifwatch-mqtt-io").apply { isDaemon = true }
    }

    val isConnected: Boolean get() = client?.isConnected == true

    fun start() {
        if (worker != null) return
        worker = Thread(::connectLoop, "notifwatch-mqtt-connect").apply { isDaemon = true; start() }
    }

    /** Disconnects in the background; safe to call more than once. */
    fun stop() {
        val current = synchronized(this) {
            if (stopped) return
            stopped = true
            client.also { client = null }
        }
        stopSignal.countDown()
        worker = null
        io.execute {
            if (current != null) {
                // Forcibly only when the clean disconnect failed: after one, Paho's quiesce waits its full 30 s.
                if (runCatching { current.disconnect(1_000) }.isFailure) runCatching { current.disconnectForcibly(500) }
                runCatching { current.close() }
            }
        }
        io.shutdown()
    }

    /**
     * Publishes [payload] to [publishTopic] with QoS 1 and waits up to [PUBLISH_WAIT_MS] for the broker
     * to confirm it; with a clean session Paho does not send an unconfirmed message again.
     * [onResult] receives null on success or an error text; it runs on the MQTT I/O thread.
     */
    fun publish(publishTopic: String, payload: String, onResult: (error: String?) -> Unit) {
        val task = Runnable {
            val current = client
            val error = when {
                current == null || !current.isConnected -> context.getString(R.string.mqtt_not_connected)
                else -> try {
                    current.publish(publishTopic, MqttMessage(payload.toByteArray(Charsets.UTF_8)).apply {
                        qos = 1
                        isRetained = false
                    })
                    null
                } catch (e: Exception) {
                    MqttNetwork.describe(e)
                }
            }
            onResult(error)
        }
        try {
            io.execute(task)
        } catch (e: RejectedExecutionException) {
            onResult(context.getString(R.string.mqtt_not_connected))
        }
    }

    /**
     * Retries the first connection forever, pausing 3 s to 60 s: Paho's automatic reconnect only
     * covers connections that once succeeded.
     */
    private fun connectLoop() {
        if (endpoint.host.isBlank()) {
            report(StatusLevel.PROBLEM, context.getString(R.string.mqtt_status_host_empty))
            return
        }
        val candidates = MqttEndpoint.withFallbacks(endpoint)
        var pauseMs = 3_000L
        while (!stopped) {
            for (candidate in candidates) {
                if (stopped) return
                if (connect(candidate)) return     // connected: Paho handles reconnects from now on
            }
            report(StatusLevel.PROBLEM, context.resources.getQuantityString(R.plurals.mqtt_status_all_failed, candidates.size, candidates.size, pauseMs / 1000))
            if (stopSignal.await(pauseMs, TimeUnit.MILLISECONDS)) return
            pauseMs = (pauseMs * 2).coerceAtMost(60_000L)
        }
    }

    private fun connect(candidate: MqttEndpoint): Boolean {
        report(StatusLevel.INFO, context.getString(R.string.mqtt_status_connecting, candidate.uri))
        val reachable = MqttNetwork.pickReachableAddress(candidate) { ip ->
            report(StatusLevel.INFO, context.getString(R.string.mqtt_status_locked, ip))
        }
        // The address check can take seconds: open no broker session for a connection stopped meanwhile.
        if (stopped) return false
        var attempt: MqttClient? = null
        return try {
            attempt = MqttClient(reachable.uri, MqttNetwork.newClientId("nw"), MemoryPersistence())
            attempt.setCallback(callback(attempt, reachable))
            attempt.connect(MqttNetwork.connectOptions(user, password, autoReconnect = true))
            // Set only now: connect() also waits at most timeToWait, and must keep its own 15 s limit.
            attempt.timeToWait = PUBLISH_WAIT_MS
            // Under the lock: a stop() between the check and the hand-over would never close this client.
            val handedOver = synchronized(this) {
                if (!stopped) client = attempt
                !stopped
            }
            if (!handedOver) {
                runCatching { attempt.disconnectForcibly(500) }
                runCatching { attempt.close() }
                return false
            }
            true
        } catch (e: Exception) {
            runCatching { attempt?.close() }
            report(StatusLevel.PROBLEM, context.getString(R.string.mqtt_status_failed, reachable.uri, MqttNetwork.describe(e)))
            false
        }
    }

    /** Status lines are numbered per service run, so a stopped connection could overwrite a newer one's. */
    private fun report(level: StatusLevel, text: String) {
        if (!stopped) onStatus(level, text)
    }

    private fun callback(owner: MqttClient, connected: MqttEndpoint) = object : MqttCallbackExtended {
        override fun connectComplete(reconnect: Boolean, serverURI: String?) {
            if (stopped) return
            if (topics.isEmpty()) {
                report(StatusLevel.OK, context.getString(R.string.mqtt_status_connected_publish_only, connected.uri))
                return
            }
            // A clean session forgets subscriptions, so subscribe again after every (re)connect.
            // subscribe() blocks until the broker answers: never on this callback thread. One topic
            // at a time, so a topic the broker refuses does not cost the others.
            try {
                io.execute {
                    val failures = topics.mapNotNull { topic ->
                        try {
                            owner.subscribe(topic, 1)
                            null
                        } catch (e: Exception) {
                            "\"$topic\": ${MqttNetwork.describe(e)}"
                        }
                    }
                    if (failures.isEmpty()) {
                        report(StatusLevel.OK, context.getString(R.string.mqtt_status_connected, connected.uri, topics.joinToString(", ") { "\"$it\"" }))
                    } else {
                        report(StatusLevel.PROBLEM, context.getString(R.string.mqtt_status_subscribe_failed, failures.joinToString("; ")))
                    }
                }
            } catch (e: RejectedExecutionException) {
                // stop() was called meanwhile.
            }
        }

        override fun connectionLost(cause: Throwable?) {
            report(StatusLevel.PROBLEM, context.getString(R.string.mqtt_status_lost, cause?.message.orEmpty()))
        }

        override fun messageArrived(messageTopic: String?, message: MqttMessage?) {
            if (stopped || message == null) return
            // Retained messages are old ones the broker repeats on every subscribe: they would ring
            // the alarm again after each reconnect.
            if (message.isRetained) {
                report(StatusLevel.INFO, context.getString(R.string.mqtt_status_retained_ignored, messageTopic.orEmpty()))
                return
            }
            onMessage(messageTopic.orEmpty(), String(message.payload, Charsets.UTF_8))
        }

        override fun deliveryComplete(token: IMqttDeliveryToken?) = Unit
    }

    private companion object {
        /** Longest wait for the broker to confirm a publish or subscribe. */
        const val PUBLISH_WAIT_MS = 10_000L
    }
}
