package com.example.notifwatch.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutboundGuardTest {

    private var now = 1_000_000L
    private val guard = OutboundGuard(clock = { now }, maxMessages = 3, windowMs = 60_000, echoMs = 30_000)

    @Test
    fun eachRule_isLimitedPerWindow() {
        repeat(3) { assertTrue(guard.tryAcquire(ruleId = 1)) }
        assertFalse(guard.tryAcquire(ruleId = 1))
        assertTrue("another rule has its own budget", guard.tryAcquire(ruleId = 2))
        now += 60_000
        assertTrue("the window has passed", guard.tryAcquire(ruleId = 1))
    }

    @Test
    fun ownMessages_areRecognisedAsEchoForAWhile() {
        guard.rememberSent("ALERT: GOLD ")
        assertTrue(guard.isEcho("ALERT: GOLD"))
        assertFalse(guard.isEcho("ALERT: SILVER"))
        now += 30_000
        assertFalse(guard.isEcho("ALERT: GOLD"))
    }

    @Test
    fun blankTexts_areNeverEchoes() {
        guard.rememberSent("   ")
        assertFalse(guard.isEcho(""))
    }
}
