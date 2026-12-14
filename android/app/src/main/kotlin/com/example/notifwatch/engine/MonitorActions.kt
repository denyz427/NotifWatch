package com.example.notifwatch.engine

import com.example.notifwatch.alarm.AlarmRequest

/**
 * What a rule can do while MONITOR runs. Implemented by AlarmService, which owns the alarm player and
 * the MQTT connections and Telegram bots. Every function returns at once; the work happens elsewhere.
 */
interface MonitorActions {
    fun ringAlarm(request: AlarmRequest)

    /** Publishes [payload] (already signed when the rule has a shared secret) over [link]'s connection. */
    fun publishMqtt(ruleName: String, link: MqttLink, topic: String, payload: String)

    fun sendTelegram(ruleName: String, token: String, chat: String, text: String)
}
