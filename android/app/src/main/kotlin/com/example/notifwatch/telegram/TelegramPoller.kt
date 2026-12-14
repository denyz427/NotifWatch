package com.example.notifwatch.telegram

import android.content.Context
import com.example.notifwatch.R
import com.example.notifwatch.data.StatusLevel

/**
 * Receives the bot's messages by long polling while MONITOR is on. Telegram holds one getUpdates
 * request open for up to [POLL_TIMEOUT_SECONDS] and answers as soon as a message arrives, so an idle
 * phone makes about one request per minute.
 */
class TelegramPoller(
    private val context: Context,
    private val api: TelegramApi,
    private val allowedChats: Set<Long>,
    private val startOffset: Long,
    private val acceptSinceMs: Long,
    private val onOffset: (Long) -> Unit,
    private val onMessage: (TelegramMessage) -> Unit,
    private val onUnknownChat: (TelegramChat) -> Unit,
    private val onStatus: (StatusLevel, String) -> Unit,
) {
    @Volatile private var stopped = false
    private var worker: Thread? = null

    fun start() {
        if (worker != null) return
        worker = Thread(::loop, "notifwatch-telegram").apply { isDaemon = true; start() }
    }

    /** Stops at once: the open request is aborted. Safe to call more than once. */
    fun stop() {
        stopped = true
        worker?.interrupt()
        worker = null
        api.abort()
    }

    private fun loop() {
        var pauseMs = MIN_PAUSE_MS
        // getMe first: it proves the token and gives the bot's name for the status line.
        while (!stopped) {
            when (val me = api.getMe()) {
                is TelegramResult.Success -> {
                    onStatus(StatusLevel.OK, context.getString(R.string.telegram_status_listening, me.value))
                    break
                }
                is TelegramResult.ApiError -> if (isFatal(me)) return else pauseMs = waitAfter(me, pauseMs)
                is TelegramResult.NetworkError -> pauseMs = waitAfterNetworkError(me, pauseMs)
            }
        }

        var offset = startOffset
        pauseMs = MIN_PAUSE_MS
        while (!stopped) {
            when (val result = api.getUpdates(offset, POLL_TIMEOUT_SECONDS)) {
                is TelegramResult.Success -> {
                    pauseMs = MIN_PAUSE_MS
                    for (message in result.value.messages) handle(message)
                    if (result.value.nextOffset != offset) {
                        offset = result.value.nextOffset
                        onOffset(offset)
                    }
                }
                is TelegramResult.ApiError -> if (isFatal(result)) return else pauseMs = waitAfter(result, pauseMs)
                is TelegramResult.NetworkError -> pauseMs = waitAfterNetworkError(result, pauseMs)
            }
        }
    }

    private fun handle(message: TelegramMessage) {
        if (stopped) return
        // Anyone who finds a bot's username can write to it: only the allowed chats count.
        if (message.chat.id !in allowedChats) {
            onUnknownChat(message.chat)
            onStatus(StatusLevel.INFO, context.getString(R.string.telegram_status_unknown_chat, message.chat.title, message.chat.id))
            return
        }
        // Sent before MONITOR was switched on: confirmed but ignored. The grace is for a phone clock
        // that runs a little ahead of Telegram's.
        if (message.dateSeconds * 1000 < acceptSinceMs - CLOCK_GRACE_MS) return
        onMessage(message)
    }

    /** A wrong or revoked token cannot heal by retrying: report and stop polling. */
    private fun isFatal(error: TelegramResult.ApiError): Boolean {
        if (error.code != 401 && error.code != 404) return false
        onStatus(StatusLevel.PROBLEM, context.getString(R.string.telegram_status_bad_token))
        return true
    }

    private fun waitAfter(error: TelegramResult.ApiError, pauseMs: Long): Long {
        val waitMs = when (error.code) {
            // Telegram allows one reader per bot: another app or script polls the same token, or a
            // webhook is set.
            409 -> {
                onStatus(StatusLevel.PROBLEM, context.getString(R.string.telegram_status_conflict))
                CONFLICT_PAUSE_MS
            }
            429 -> {
                val seconds = (error.retryAfterSeconds ?: 5).coerceIn(1, 3_600)
                onStatus(StatusLevel.INFO, context.getString(R.string.telegram_status_rate_limited, seconds))
                seconds * 1000L
            }
            else -> {
                onStatus(StatusLevel.PROBLEM, context.getString(R.string.telegram_status_error, error.code, error.description, pauseMs / 1000))
                pauseMs
            }
        }
        sleep(waitMs)
        return (pauseMs * 2).coerceAtMost(MAX_PAUSE_MS)
    }

    private fun waitAfterNetworkError(error: TelegramResult.NetworkError, pauseMs: Long): Long {
        if (stopped) return pauseMs
        onStatus(StatusLevel.PROBLEM, context.getString(R.string.telegram_status_network_error, error.message, pauseMs / 1000))
        sleep(pauseMs)
        return (pauseMs * 2).coerceAtMost(MAX_PAUSE_MS)
    }

    private fun sleep(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (e: InterruptedException) {
            stopped = true
        }
    }

    private companion object {
        const val POLL_TIMEOUT_SECONDS = 50
        const val MIN_PAUSE_MS = 3_000L
        const val MAX_PAUSE_MS = 60_000L
        const val CONFLICT_PAUSE_MS = 30_000L
        const val CLOCK_GRACE_MS = 10_000L
    }
}
