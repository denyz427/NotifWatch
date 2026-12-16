package com.example.notifwatch.engine

import com.example.notifwatch.alarm.AlarmRequest

/**
 * What a rule can do while MONITOR runs. Implemented by AlarmService, which owns the alarm player and
 * the MQTT connections and Telegram bots. Every function returns at once; the work happens elsewhere.
 */
interface MonitorActions {
    fun ringAlarm(request: AlarmRequest)

    /**
     * Publishes over [link]'s connection. [buildPayload] runs right before the message leaves (it signs
     * the message when the rule has a shared secret), so a message that waited for a reconnect is fresh.
     */
    fun publishMqtt(ruleName: String, link: MqttLink, topic: String, buildPayload: () -> String)

    fun sendTelegram(ruleName: String, token: String, chat: String, text: String)
}
