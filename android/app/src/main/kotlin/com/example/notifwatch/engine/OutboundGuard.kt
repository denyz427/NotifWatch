package com.example.notifwatch.engine

/**
 * Prevents message loops and floods from rules that send MQTT or Telegram messages.
 * Echo: a text this app sent a moment ago that comes back unchanged (its own MQTT message on the
 * subscribed topic, or the Telegram app's notification of the bot's message) does not fire rules.
 * Rate: each rule sends at most [maxMessages] messages per [windowMs], so a loop that the echo check
 * cannot see still stops quickly. Memory is bounded: [maxMessages] timestamps per rule and
 * [ECHO_CAPACITY] remembered texts. Thread-safe: called from the notification, MQTT and Telegram threads.
 */
class OutboundGuard(
    private val clock: () -> Long = System::currentTimeMillis,
    val maxMessages: Int = 10,
    val windowMs: Long = 60_000,
    private val echoMs: Long = 30_000,
) {
    private val sentTimesByRule = HashMap<Long, ArrayDeque<Long>>()
    private val recentTexts = ArrayDeque<Pair<String, Long>>()

    /** Reserves one outgoing message for [ruleId]; false when the rule hit its limit. */
    @Synchronized
    fun tryAcquire(ruleId: Long): Boolean {
        val now = clock()
        val times = sentTimesByRule.getOrPut(ruleId) { ArrayDeque() }
        while (times.isNotEmpty() && now - times.first() >= windowMs) times.removeFirst()
        if (times.size >= maxMessages) return false
        times.addLast(now)
        return true
    }

    /** Remembers [text] as just sent, for [isEcho]. */
    @Synchronized
    fun rememberSent(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        recentTexts.addLast(trimmed to clock())
        while (recentTexts.size > ECHO_CAPACITY) recentTexts.removeFirst()
    }

    /** True when [text] equals a text this app sent within the echo window. */
    @Synchronized
    fun isEcho(text: String): Boolean {
        val now = clock()
        while (recentTexts.isNotEmpty() && now - recentTexts.first().second >= echoMs) recentTexts.removeFirst()
        if (recentTexts.isEmpty()) return false
        val trimmed = text.trim()
        return recentTexts.any { it.first == trimmed }
    }

    /** Forgets the counters of rules that no longer exist. */
    @Synchronized
    fun retainRules(ruleIds: Set<Long>) {
        sentTimesByRule.keys.retainAll(ruleIds)
    }

    private companion object {
        const val ECHO_CAPACITY = 32
    }
}
