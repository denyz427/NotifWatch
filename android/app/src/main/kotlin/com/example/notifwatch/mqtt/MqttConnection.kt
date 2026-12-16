package com.example.notifwatch.mqtt

import android.content.Context
import android.os.SystemClock
import com.example.notifwatch.R
import com.example.notifwatch.data.StatusLevel
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttCallback
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * One MQTT connection while MONITOR is on: subscribes to the topics its rules listen on (none: publish
 * only) and publishes the messages of its rules. When the connection drops it connects again with a new
 * client, as MONITOR does when it starts: Paho's automatic reconnect stops for good after one attempt
 * that the broker never answers. After [stop] it reports no status and no message.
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
    /** The client of the current connection; null while connecting (again) and after [stop]. */
    @Volatile private var client: MqttClient? = null
    @Volatile private var stopped = false
    private var worker: Thread? = null
    // Guards the hand-over and stop(); signalled on both and when a connection is lost. stop() does not
    // interrupt the worker: Paho would finish an interrupted connect() with nobody left to close it, and
    // MqttNetwork's address race would throw.
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    /** A publish is waiting for the connection, so the worker skips its pause. Guarded by [lock]. */
    private var retryNow = false
    /** The one early retry since the last connection is used up, so publishes no longer skip pauses. Guarded by [lock]. */
    private var retriedEarly = false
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
        val current = lock.withLock {
            if (stopped) return
            stopped = true
            changed.signalAll()
            client.also { client = null }
        }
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
     * Publishes the payload [buildPayload] returns with QoS 1 and waits up to [PUBLISH_WAIT_MS] for the
     * broker to confirm it; with a clean session Paho does not send an unconfirmed message again.
     * While the connection is being restored it first waits up to [CONNECTION_WAIT_MS] for it, and
     * calls [buildPayload] only then, so a signed message is still fresh when it leaves.
     * [onResult] receives null on success or an error text; it runs on the MQTT I/O thread.
     */
    fun publish(publishTopic: String, buildPayload: () -> String, onResult: (error: String?) -> Unit) {
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CONNECTION_WAIT_MS)
        val task = Runnable {
            val current = awaitConnection(deadlineNanos)
            val error = when (current) {
                null -> context.getString(R.string.mqtt_not_connected)
                else -> try {
                    current.publish(publishTopic, MqttMessage(buildPayload().toByteArray(Charsets.UTF_8)).apply {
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

    /** The connected client, waiting until [deadlineNanos] while it connects again; null when stopped or still offline. */
    private fun awaitConnection(deadlineNanos: Long): MqttClient? {
        lock.withLock {
            while (!stopped) {
                val current = client
                if (current != null && current.isConnected) return current
                val leftNanos = deadlineNanos - System.nanoTime()
                if (leftNanos <= 0) return null
                if (!retriedEarly) {
                    retriedEarly = true
                    retryNow = true
                    changed.signalAll()
                }
                changed.awaitNanos(leftNanos)
            }
        }
        return null
    }

    /**
     * Connects, waits until the connection drops and connects again with a new client, until [stop].
     * Each round tries the endpoint, then its fallbacks. After a failed round, or a connection that
     * dropped within [STABLE_CONNECTION_MS], it pauses 3 s to 60 s, so a flapping broker is not flooded.
     */
    private fun connectLoop() {
        if (endpoint.host.isBlank()) {
            report(StatusLevel.PROBLEM, context.getString(R.string.mqtt_status_host_empty))
            return
        }
        val candidates = MqttEndpoint.withFallbacks(endpoint)
        var pauseMs = FIRST_PAUSE_MS
        while (!stopped) {
            val connected = connectFirst(candidates)
            if (stopped) return
            if (connected == null) {
                report(StatusLevel.PROBLEM, context.resources.getQuantityString(R.plurals.mqtt_status_all_failed, candidates.size, candidates.size, pauseMs / 1000))
            } else {
                val connectedAtMs = SystemClock.elapsedRealtime()
                if (!awaitLoss(connected)) return     // stopped: stop() closes it
                closeNow(connected)
                if (SystemClock.elapsedRealtime() - connectedAtMs >= STABLE_CONNECTION_MS) {
                    pauseMs = FIRST_PAUSE_MS
                    continue
                }
            }
            if (!pause(pauseMs)) return
            pauseMs = (pauseMs * 2).coerceAtMost(MAX_PAUSE_MS)
        }
    }

    /** The first candidate that connects, or null when all failed or stop() was called. */
    private fun connectFirst(candidates: List<MqttEndpoint>): MqttClient? {
        for (candidate in candidates) {
            if (stopped) return null
            connect(candidate)?.let { return it }
        }
        return null
    }

    /** Connects to [candidate] and hands the client over; null when that failed or stop() was called. */
    private fun connect(candidate: MqttEndpoint): MqttClient? {
        report(StatusLevel.INFO, context.getString(R.string.mqtt_status_connecting, candidate.uri))
        val reachable = MqttNetwork.pickReachableAddress(candidate) { ip ->
            report(StatusLevel.INFO, context.getString(R.string.mqtt_status_locked, ip))
        }
        // The address check can take seconds: open no broker session for a connection stopped meanwhile.
        if (stopped) return null
        val connected = open(reachable) ?: return null
        // Under the lock: a stop() between the check and the hand-over would never close this client.
        val handedOver = lock.withLock {
            if (!stopped) {
                client = connected
                retryNow = false
                retriedEarly = false
                changed.signalAll()
            }
            !stopped
        }
        if (!handedOver) {
            runCatching { connected.disconnectForcibly(500) }
            runCatching { connected.close() }
            return null
        }
        subscribe(connected, reachable)
        return connected
    }

    /** A new client connected to [reachable], or null after reporting why that failed. */
    private fun open(reachable: MqttEndpoint): MqttClient? {
        var attempt: MqttClient? = null
        return try {
            attempt = MqttClient(reachable.uri, MqttNetwork.newClientId("nw"), MemoryPersistence())
            attempt.setCallback(callback)
            // Paho limits only the socket and TLS set-up, not the wait for the broker's answer: without
            // this limit a CONNACK that never comes would block this thread for good.
            attempt.timeToWait = CONNECT_WAIT_MS
            attempt.connect(MqttNetwork.connectOptions(user, password))
            attempt.timeToWait = PUBLISH_WAIT_MS
            attempt
        } catch (e: Exception) {
            attempt?.let(::closeNow)
            report(StatusLevel.PROBLEM, context.getString(R.string.mqtt_status_failed, reachable.uri, MqttNetwork.describe(e)))
            null
        }
    }

    /**
     * Reports the new connection. Subscribes on the I/O thread, one topic at a time, so a topic the
     * broker refuses does not cost the others.
     */
    private fun subscribe(connected: MqttClient, reachable: MqttEndpoint) {
        if (topics.isEmpty()) {
            report(StatusLevel.OK, context.getString(R.string.mqtt_status_connected_publish_only, reachable.uri))
            return
        }
        try {
            io.execute {
                val failures = topics.mapNotNull { topic ->
                    try {
                        connected.subscribe(topic, 1)
                        null
                    } catch (e: Exception) {
                        "\"$topic\": ${MqttNetwork.describe(e)}"
                    }
                }
                // Lost meanwhile: the loss is on screen already.
                if (!connected.isConnected) return@execute
                if (failures.isEmpty()) {
                    report(StatusLevel.OK, context.getString(R.string.mqtt_status_connected, reachable.uri, topics.joinToString(", ") { "\"$it\"" }))
                } else {
                    report(StatusLevel.PROBLEM, context.getString(R.string.mqtt_status_subscribe_failed, failures.joinToString("; ")))
                }
            }
        } catch (e: RejectedExecutionException) {
            // stop() was called meanwhile.
        }
    }

    /** Blocks until [connected] loses its connection (true) or stop() is called (false). */
    private fun awaitLoss(connected: MqttClient): Boolean = lock.withLock {
        while (!stopped && connected.isConnected) changed.awaitUninterruptibly()
        if (!stopped) client = null
        !stopped
    }

    /** Waits [ms] before the next round, less when a publish is waiting; false when stop() was called. */
    private fun pause(ms: Long): Boolean = lock.withLock {
        var leftNanos = TimeUnit.MILLISECONDS.toNanos(ms)
        while (!stopped && !retryNow && leftNanos > 0) leftNanos = changed.awaitNanos(leftNanos)
        retryNow = false
        !stopped
    }

    /** Ends [target] at once, also while its connect still waits for the broker; nothing of it stays running. */
    private fun closeNow(target: MqttClient) {
        runCatching { target.disconnectForcibly(0, 0, false) }
        runCatching { target.close() }
    }

    /** Status lines are numbered per service run, so a stopped connection could overwrite a newer one's. */
    private fun report(level: StatusLevel, text: String) {
        if (!stopped) onStatus(level, text)
    }

    private val callback = object : MqttCallback {
        override fun connectionLost(cause: Throwable?) {
            report(StatusLevel.PROBLEM, context.getString(R.string.mqtt_status_lost, cause?.message.orEmpty()))
            lock.withLock { changed.signalAll() }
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
        /** Longest wait for a whole connect: above Paho's 15 s socket and 15 s TLS limits together. */
        const val CONNECT_WAIT_MS = 40_000L
        /** Longest time a publish waits for a lost connection to come back. */
        const val CONNECTION_WAIT_MS = 30_000L
        /** A connection that dropped sooner is reconnected only after a pause. */
        const val STABLE_CONNECTION_MS = 30_000L
        const val FIRST_PAUSE_MS = 3_000L
        const val MAX_PAUSE_MS = 60_000L
    }
}
