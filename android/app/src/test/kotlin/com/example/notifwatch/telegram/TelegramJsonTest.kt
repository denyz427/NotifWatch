package com.example.notifwatch.telegram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TelegramJsonTest {

    @Test
    fun updates_yieldTextMessagesAndConfirmEveryUpdate() {
        val body = """
            {"ok":true,"result":[
              {"update_id":100,"message":{"message_id":1,"date":1700000000,"chat":{"id":123456789,"type":"private","first_name":"Ann","last_name":"Lee"},"text":"alert GOLD"}},
              {"update_id":101,"message":{"message_id":2,"date":1700000001,"chat":{"id":123456789,"type":"private"},"sticker":{}}},
              {"update_id":102,"channel_post":{"message_id":3,"date":1700000002,"chat":{"id":-1001234567890,"type":"channel","title":"Signals"},"caption":"photo caption"}},
              {"update_id":103,"my_chat_member":{}}
            ]}
        """.trimIndent()
        val result = TelegramJson.parse(body) { TelegramJson.readUpdates(it, currentOffset = 0) }
        assertTrue(result is TelegramResult.Success)
        val batch = (result as TelegramResult.Success).value
        assertEquals(104L, batch.nextOffset)
        assertEquals(listOf("alert GOLD", "photo caption"), batch.messages.map { it.text })
        assertEquals(TelegramChat(123456789, "Ann Lee"), batch.messages[0].chat)
        assertEquals(TelegramChat(-1001234567890, "Signals"), batch.messages[1].chat)
        assertEquals(1700000000L, batch.messages[0].dateSeconds)
    }

    @Test
    fun emptyUpdateList_keepsTheOffset() {
        val result = TelegramJson.parse("""{"ok":true,"result":[]}""") { TelegramJson.readUpdates(it, currentOffset = 55) }
        assertEquals(TelegramUpdateBatch(emptyList(), 55), (result as TelegramResult.Success).value)
    }

    @Test
    fun errors_carryCodeDescriptionAndRetryAfter() {
        val result = TelegramJson.parse(
            """{"ok":false,"error_code":429,"description":"Too Many Requests: retry after 7","parameters":{"retry_after":7}}"""
        ) { it }
        assertEquals(TelegramResult.ApiError(429, "Too Many Requests: retry after 7", 7), result)
        assertEquals(
            TelegramResult.ApiError(401, "Unauthorized", null),
            TelegramJson.parse("""{"ok":false,"error_code":401,"description":"Unauthorized"}""") { it },
        )
    }

    @Test
    fun malformedAnswers_becomeErrorsNotCrashes() {
        for (body in listOf("", "<html>", "[]", """{"ok":true,"result":{"not":"a list"}}""")) {
            val result = TelegramJson.parse(body) { TelegramJson.readUpdates(it, 0) }
            assertTrue(body, result is TelegramResult.NetworkError)
        }
    }

    @Test
    fun botName_prefersUsername() {
        assertEquals("@my_bot", TelegramJson.readBotName(org.json.JSONObject("""{"id":1,"is_bot":true,"first_name":"My","username":"my_bot"}""")))
        assertEquals("My", TelegramJson.readBotName(org.json.JSONObject("""{"id":1,"is_bot":true,"first_name":"My"}""")))
    }

    @Test
    fun formats_rejectAnythingThatCouldBreakTheUrlOrRequest() {
        val fakeToken = "123456789:" + "Ab1_-".repeat(7)          // made up; same shape as a real token
        assertTrue(TelegramFormat.isValidToken(fakeToken))
        assertFalse(TelegramFormat.isValidToken("123456789:short"))
        assertFalse(TelegramFormat.isValidToken("$fakeToken/../x"))
        assertFalse(TelegramFormat.isValidToken("$fakeToken?x=1"))
        assertTrue(TelegramFormat.isValidChatTarget("-1001234567890"))
        assertTrue(TelegramFormat.isValidChatTarget("@my_channel"))
        assertFalse(TelegramFormat.isValidChatTarget("@x"))
        assertFalse(TelegramFormat.isValidChatTarget("12a"))
        assertEquals(listOf(123L, -100456L), TelegramFormat.parseChatIds("123, -100456; abc 123"))
        assertTrue(TelegramFormat.hasInvalidChatIds("123, @mychannel"))
        assertFalse(TelegramFormat.hasInvalidChatIds(" 123,123 , -100456 "))
        assertTrue(TelegramFormat.hasInvalidChatIds("99999999999999999999"))   // does not fit a 64-bit id
        assertEquals(4096, TelegramFormat.fitMessage("x".repeat(5000)).length)
    }
}
