package com.example.notifwatch.engine

/** Where an event that can fire a rule came from. */
enum class TriggerSource { NOTIFICATION, MQTT, TELEGRAM, TEST }

/**
 * Something that happened and may fire a rule: a notification, an MQTT command or a Telegram message.
 *
 * @property origin app name, MQTT topic or Telegram chat name, shown on the alarm screen.
 * @property contentHidden true for notifications the posting app marked secret: their title and text
 *   are used for matching in memory only, never stored in the log or put into outgoing messages.
 */
data class TriggerEvent(
    val source: TriggerSource,
    val origin: String,
    val title: String,
    val text: String,
    val contentHidden: Boolean = false,
)
