package com.example.notifwatch.data

import android.content.Context
import android.content.SharedPreferences
import com.example.notifwatch.mqtt.MqttEndpoint
import com.example.notifwatch.rules.Rule
import com.example.notifwatch.rules.RuleJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The only door to the user's settings, stored in the private SharedPreferences file [FILE_NAME]. All
 * writes go through this class (one process), which keeps [settings], an in-memory snapshot, current.
 * Readers never touch the disk again after the first load.
 */
class SettingsRepository(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    // Rules are parsed again only when their JSON text changed.
    private var cachedRulesJson: String? = null
    private var cachedRules: List<Rule> = emptyList()

    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<Settings> = _settings.asStateFlow()
    val current: Settings get() = _settings.value

    /** The settings file: version 1 kept secrets in it as plain text, which [SecretStore] encrypts and removes. */
    internal val legacyPrefs: SharedPreferences get() = prefs

    /** @param recordMinutes recording length; 0 records until switched off. */
    fun setMode(mode: Mode, recordMinutes: Int = 0, nowMs: Long = System.currentTimeMillis()) = write {
        putInt(KEY_MODE, mode.storedValue)
        putLong(KEY_RECORD_UNTIL, if (mode == Mode.RECORDING && recordMinutes > 0) nowMs + recordMinutes * 60_000L else 0L)
        putInt(KEY_RECORD_MINUTES, if (mode == Mode.RECORDING) recordMinutes else -1)
        if (mode == Mode.MONITORING) putLong(KEY_MONITORING_SINCE, nowMs)
        putBoolean(KEY_STOPPED_BY_FORCE_STOP, false)
    }

    /** The app switched itself off after a force stop. */
    fun markStoppedByForceStop() = write {
        putInt(KEY_MODE, Mode.OFF.storedValue)
        putLong(KEY_RECORD_UNTIL, 0L)
        putInt(KEY_RECORD_MINUTES, -1)
        putBoolean(KEY_STOPPED_BY_FORCE_STOP, true)
    }

    fun dismissForceStopNotice() = write { putBoolean(KEY_STOPPED_BY_FORCE_STOP, false) }

    fun setRecordPackages(packages: Set<String>) = write {
        // A copy: SharedPreferences keeps a reference to the set it is given.
        putStringSet(KEY_RECORD_PACKAGES, HashSet(packages))
    }

    fun setRules(rules: List<Rule>) = write { putString(KEY_RULES, RuleJson.toJson(rules)) }

    fun setAlarm(alarm: AlarmSettings) = write {
        putString(KEY_SOUND, alarm.defaultSoundUri)
        putBoolean(KEY_VIBRATE, alarm.vibrate)
        putBoolean(KEY_VIBRATE_ONLY, alarm.vibrateOnly)
        putBoolean(KEY_FORCE_VOLUME, alarm.forceMaxVolume)
        putBoolean(KEY_FULL_SCREEN, alarm.fullScreen)
        putInt(KEY_ALARM_SECONDS, alarm.defaultAlarmSeconds.coerceAtLeast(0))
    }

    fun setMqtt(mqtt: MqttSettings) = write {
        val scheme = mqtt.scheme.takeIf { it in MqttEndpoint.SCHEMES } ?: MqttEndpoint.TCP
        putString(KEY_MQTT_BROKER, mqtt.broker.trim())
        // A port outside the valid range (for example an empty field) falls back to the scheme default.
        putInt(KEY_MQTT_PORT, if (mqtt.port in 1..65535) mqtt.port else MqttEndpoint.defaultPort(scheme))
        putString(KEY_MQTT_SCHEME, scheme)
        putString(KEY_MQTT_TOPIC, mqtt.topic.trim())
        putString(KEY_MQTT_USER, mqtt.user.trim())
    }

    fun setTelegram(telegram: TelegramSettings) = write {
        putString(KEY_TELEGRAM_CHATS, telegram.allowedChatIds.joinToString(","))
        putString(KEY_TELEGRAM_DEFAULT_CHAT, telegram.defaultChat.trim())
    }

    @Synchronized
    private fun write(block: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(block).apply()
        _settings.value = read()
    }

    @Synchronized
    private fun read(): Settings {
        val scheme = prefs.getString(KEY_MQTT_SCHEME, MqttEndpoint.TCP) ?: MqttEndpoint.TCP
        return Settings(
            mode = Mode.fromStored(prefs.getInt(KEY_MODE, Mode.OFF.storedValue)),
            recordUntilMs = prefs.getLong(KEY_RECORD_UNTIL, 0L),
            recordMinutes = prefs.getInt(KEY_RECORD_MINUTES, -1),
            recordPackages = prefs.getStringSet(KEY_RECORD_PACKAGES, null)?.toHashSet() ?: emptySet(),
            rules = readRules(),
            alarm = AlarmSettings(
                defaultSoundUri = prefs.getString(KEY_SOUND, "") ?: "",
                vibrate = prefs.getBoolean(KEY_VIBRATE, true),
                vibrateOnly = prefs.getBoolean(KEY_VIBRATE_ONLY, false),
                forceMaxVolume = prefs.getBoolean(KEY_FORCE_VOLUME, true),
                fullScreen = prefs.getBoolean(KEY_FULL_SCREEN, true),
                defaultAlarmSeconds = prefs.getInt(KEY_ALARM_SECONDS, 600),
            ),
            mqtt = MqttSettings(
                broker = prefs.getString(KEY_MQTT_BROKER, "") ?: "",
                port = prefs.getInt(KEY_MQTT_PORT, MqttEndpoint.defaultPort(scheme)),
                scheme = scheme,
                topic = prefs.getString(KEY_MQTT_TOPIC, "") ?: "",
                user = prefs.getString(KEY_MQTT_USER, "") ?: "",
            ),
            telegram = TelegramSettings(
                allowedChatIds = (prefs.getString(KEY_TELEGRAM_CHATS, "") ?: "")
                    .split(',').mapNotNull { it.trim().toLongOrNull() },
                defaultChat = prefs.getString(KEY_TELEGRAM_DEFAULT_CHAT, "") ?: "",
            ),
            monitoringSinceMs = prefs.getLong(KEY_MONITORING_SINCE, 0L),
            stoppedByForceStop = prefs.getBoolean(KEY_STOPPED_BY_FORCE_STOP, false),
        )
    }

    private fun readRules(): List<Rule> {
        val json = prefs.getString(KEY_RULES, "") ?: ""
        if (json != cachedRulesJson) {
            cachedRules = RuleJson.fromJson(json)
            cachedRulesJson = json
        }
        return cachedRules
    }

    private companion object {
        /** Settings file name. Permanent: renaming it loses every user's settings. */
        const val FILE_NAME = "notifwatch"

        // All keys below are permanent: renaming one loses that setting on every phone.
        const val KEY_MODE = "mode"
        const val KEY_RECORD_UNTIL = "record_until"
        const val KEY_RECORD_MINUTES = "record_minutes"
        const val KEY_RULES = "rules_json"
        const val KEY_SOUND = "sound_uri"
        const val KEY_RECORD_PACKAGES = "rec_packages"
        const val KEY_VIBRATE = "vibrate"
        const val KEY_VIBRATE_ONLY = "vibrate_only"
        const val KEY_FORCE_VOLUME = "force_volume"
        const val KEY_FULL_SCREEN = "fullscreen"
        const val KEY_ALARM_SECONDS = "alarm_seconds"
        const val KEY_MQTT_BROKER = "mqtt_broker"
        const val KEY_MQTT_PORT = "mqtt_port"
        const val KEY_MQTT_TOPIC = "mqtt_topic"
        const val KEY_MQTT_SCHEME = "mqtt_scheme"
        const val KEY_MQTT_USER = "mqtt_user"

        const val KEY_TELEGRAM_CHATS = "tg_chats"
        const val KEY_TELEGRAM_DEFAULT_CHAT = "tg_default_chat"
        const val KEY_MONITORING_SINCE = "monitoring_since"
        const val KEY_STOPPED_BY_FORCE_STOP = "stopped_by_force_stop"
    }
}
