package com.example.notifwatch.rules

import org.junit.Assert.assertEquals
import org.junit.Test

class MessageTemplateTest {

    private val values = mapOf(
        MessageTemplate.RULE to "Alert",
        MessageTemplate.SOURCE to "Notification",
        MessageTemplate.APP to "Markets",
        MessageTemplate.TITLE to "GOLD",
        MessageTemplate.TEXT to "Price limit {rule} reached",
    )

    @Test
    fun placeholders_areFilledOnce() {
        assertEquals("Alert from Markets: GOLD", MessageTemplate.expand("{rule} from {app}: {title}", values))
        // A value that itself contains a placeholder is not expanded again.
        assertEquals("Price limit {rule} reached", MessageTemplate.expand("{text}", values))
    }

    @Test
    fun unknownOrBrokenPlaceholders_stayAsWritten() {
        assertEquals("{unknown} Alert", MessageTemplate.expand("{unknown} {rule}", values))
        assertEquals("open { brace", MessageTemplate.expand("open { brace", values))
        assertEquals("plain text", MessageTemplate.expand("plain text", values))
        assertEquals("", MessageTemplate.expand("", values))
    }
}
