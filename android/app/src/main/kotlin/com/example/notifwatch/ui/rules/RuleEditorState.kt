package com.example.notifwatch.ui.rules

import com.example.notifwatch.data.ConnectionSecrets
import com.example.notifwatch.rules.Rule
import com.example.notifwatch.ui.components.MqttTestState
import com.example.notifwatch.ui.components.TelegramTestState

/** Which secrets the main settings hold, so the panels can say "set" or "none" (never the value). */
data class MainSecretsSet(
    val mqttPassword: Boolean = false,
    val mqttSharedSecret: Boolean = false,
    val telegramToken: Boolean = false,
)

/**
 * The open rule editor, kept by the ViewModel so it survives rotation. The rule's connection
 * settings and their secrets live here (not in the saved instance state); its other fields are kept
 * by the editor itself.
 */
data class RuleEditorState(
    /** The rule as it was when the editor opened (a new rule has an id not yet in the list). */
    val rule: Rule,
    val isNew: Boolean,
    /** The connection settings as edited; written together with the rule on Save. */
    val connections: RuleConnections,
    /** The rule's secrets as stored, so an unchanged set is not written (and nothing reconnects). */
    val storedSecrets: Map<Int, ConnectionSecrets> = emptyMap(),
    val mainSecretsSet: MainSecretsSet = MainSecretsSet(),
    /** The settings panel being edited; null = no panel open. */
    val draft: SettingsDraft? = null,
    /** Test results in the open panel, by setting id. */
    val mqttTests: Map<Int, MqttTestState> = emptyMap(),
    val telegramTests: Map<Int, TelegramTestState> = emptyMap(),
)
