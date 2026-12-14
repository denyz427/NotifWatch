package com.example.notifwatch.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * Small values the app remembers for itself (not user settings), in the private file [FILE_NAME].
 * Kept apart from the settings because Telegram offsets change with every received message.
 */
class AppStateStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    /**
     * Next Telegram update id to ask bot [botId] for (the number before ':' in its token); it
     * confirms every earlier update to Telegram. Update ids count per bot, so each bot has its own.
     */
    fun telegramOffset(botId: Long): Long = prefs.getLong(offsetKey(botId), 0L)

    fun setTelegramOffset(botId: Long, offset: Long) = prefs.edit { putLong(offsetKey(botId), offset) }

    /**
     * Data stored by version 2.0 holds one offset, that of the main Telegram bot. Gives it to
     * [mainBotId]; null (no valid main bot) just drops it.
     */
    fun adoptLegacyTelegramOffset(mainBotId: Long?) {
        if (!prefs.contains(KEY_LEGACY_TELEGRAM_OFFSET)) return
        val legacy = prefs.getLong(KEY_LEGACY_TELEGRAM_OFFSET, 0L)
        prefs.edit {
            if (mainBotId != null && !prefs.contains(offsetKey(mainBotId))) putLong(offsetKey(mainBotId), legacy)
            remove(KEY_LEGACY_TELEGRAM_OFFSET)
        }
    }

    /** Forgets the offsets of bots that are not in [botIds] (bots no longer used anywhere). */
    fun retainTelegramOffsets(botIds: Set<Long>) {
        val unused = prefs.all.keys.filter { key ->
            key.startsWith(OFFSET_PREFIX) && key.removePrefix(OFFSET_PREFIX).toLongOrNull() !in botIds
        }
        if (unused.isNotEmpty()) prefs.edit { unused.forEach(::remove) }
    }

    /** Timestamp of the newest process exit already examined for a force stop. */
    var handledExitTimestamp: Long
        get() = prefs.getLong(KEY_HANDLED_EXIT, 0L)
        set(value) = prefs.edit { putLong(KEY_HANDLED_EXIT, value) }

    private fun offsetKey(botId: Long) = "$OFFSET_PREFIX$botId"

    private companion object {
        /** File and key names are permanent: renaming one loses the values stored on phones. */
        const val FILE_NAME = "notifwatch_state"
        const val KEY_LEGACY_TELEGRAM_OFFSET = "tg_offset"
        const val OFFSET_PREFIX = "tg_offset:"
        const val KEY_HANDLED_EXIT = "handled_exit_ts"
    }
}
