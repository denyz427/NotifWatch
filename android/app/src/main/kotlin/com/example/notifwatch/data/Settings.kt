package com.example.notifwatch.data

import com.example.notifwatch.mqtt.MqttEndpoint
import com.example.notifwatch.rules.Rule

/** What the app is doing. The numbers are stored on phones (settings key `mode`): never change them. */
enum class Mode(val storedValue: Int) {
    /** Nothing runs; the notification listener is unbound as well. */
    OFF(0),
    /** Notifications are written to the recording log; no alarm, no messages. */
    RECORDING(1),
    /** Rules fire: alarm, MQTT and Telegram. A foreground service runs. */
    MONITORING(2);

    companion object {
        fun fromStored(value: Int): Mode = entries.firstOrNull { it.storedValue == value } ?: OFF
    }
}

data class AlarmSettings(
    /** "" plays the phone's alarm tone. */
    val defaultSoundUri: String = "",
    val vibrate: Boolean = true,
    /** Alarms vibrate without any sound (vibration is then forced on). */
    val vibrateOnly: Boolean = false,
    /** Raises the alarm volume to maximum while ringing and restores it afterwards. */
    val forceMaxVolume: Boolean = true,
    val fullScreen: Boolean = true,
    /** How long an alarm rings when nobody stops it and the rule sets no duration. 0 = until stopped. */
    val defaultAlarmSeconds: Int = 600,
)

/**
 * The main MQTT settings: the default of every rule, which may set its own values for any field
 * (see engine.ConnectionResolver). The password and the shared secret live in [SecretStore].
 */
data class MqttSettings(
    val broker: String = "",
    val port: Int = MqttEndpoint.defaultPort(MqttEndpoint.TCP),
    val scheme: String = MqttEndpoint.TCP,
    /** Topic rules listen on when they set none. Empty: such rules only publish. */
    val topic: String = "",
    val user: String = "",
)

/** The main Telegram settings, the default of every rule. The bot token lives in [SecretStore]. */
data class TelegramSettings(
    /** Chats whose messages may fire rules. Messages from any other chat are ignored. */
    val allowedChatIds: List<Long> = emptyList(),
    /** Where rule messages go when a rule names no chat. Empty: the first allowed chat. */
    val defaultChat: String = "",
)

/** Everything the user set, as one immutable snapshot. */
data class Settings(
    val mode: Mode = Mode.OFF,
    /** End of the current recording in epoch ms; 0 = no limit. */
    val recordUntilMs: Long = 0,
    /** Last chosen recording length in minutes, to highlight its button; 0 = unlimited, -1 = none. */
    val recordMinutes: Int = -1,
    /** Apps recorded in RECORD mode. Empty = all apps. */
    val recordPackages: Set<String> = emptySet(),
    val rules: List<Rule> = emptyList(),
    val alarm: AlarmSettings = AlarmSettings(),
    val mqtt: MqttSettings = MqttSettings(),
    val telegram: TelegramSettings = TelegramSettings(),
    /** When MONITOR was last switched on (epoch ms). Telegram messages sent before it are ignored. */
    val monitoringSinceMs: Long = 0,
    /** The app turned itself OFF because the user force-stopped it; the screen explains this once. */
    val stoppedByForceStop: Boolean = false,
)
