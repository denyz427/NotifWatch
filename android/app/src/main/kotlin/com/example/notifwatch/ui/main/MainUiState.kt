package com.example.notifwatch.ui.main

import androidx.annotation.StringRes
import com.example.notifwatch.data.AlarmSettings
import com.example.notifwatch.data.LiveStatus
import com.example.notifwatch.data.Mode
import com.example.notifwatch.data.Settings
import com.example.notifwatch.mqtt.MqttEndpoint
import com.example.notifwatch.rules.Rule
import com.example.notifwatch.system.PermissionState
import com.example.notifwatch.telegram.TelegramFormat
import com.example.notifwatch.ui.components.MqttTestState
import com.example.notifwatch.ui.components.TelegramTestState
import com.example.notifwatch.ui.rules.MqttSettingForm
import com.example.notifwatch.ui.rules.RuleEditorState
import com.example.notifwatch.ui.rules.SettingsDraft
import com.example.notifwatch.ui.rules.SettingsKind
import com.example.notifwatch.ui.rules.TelegramSettingForm

/** The MQTT card's fields as typed; saved only with Save. */
data class MqttForm(
    val broker: String = "",
    val port: String = MqttEndpoint.defaultPort(MqttEndpoint.TCP).toString(),
    val scheme: String = MqttEndpoint.TCP,
    val topic: String = "",
    val user: String = "",
    val password: String = "",
    val sharedSecret: String = "",
) {
    val portNumber: Int get() = port.toIntOrNull()?.takeIf { it in 1..65535 } ?: MqttEndpoint.defaultPort(scheme)
}

/** The Telegram card's fields as typed; saved only with Save. */
data class TelegramForm(
    val token: String = "",
    val allowedChats: String = "",
    val defaultChat: String = "",
) {
    val tokenLooksValid: Boolean get() = token.isBlank() || TelegramFormat.isValidToken(token.trim())
    val defaultChatLooksValid: Boolean get() = defaultChat.isBlank() || TelegramFormat.isValidChatTarget(defaultChat.trim())
}

data class LogState(val text: String = "", val sizeBytes: Long = 0)

/** A short message for the snackbar, as a string resource so the ViewModel needs no Context. */
data class UiMessage(@param:StringRes val id: Int, val args: List<Any> = emptyList())

data class MainUiState(
    val settings: Settings = Settings(),
    val permissions: PermissionState = PermissionState(),
    val live: LiveStatus = LiveStatus(),
    val mqttForm: MqttForm = MqttForm(),
    val mqttTest: MqttTestState = MqttTestState(),
    val telegramForm: TelegramForm = TelegramForm(),
    val telegramTest: TelegramTestState = TelegramTestState(),
    val log: LogState = LogState(),
    val ruleEditor: RuleEditorState? = null,
    val message: UiMessage? = null,
)

sealed interface MainEvent {
    data class SetMode(val mode: Mode, val recordMinutes: Int = 0) : MainEvent
    data object DismissForceStopNotice : MainEvent
    data class SetRecordPackages(val packages: Set<String>) : MainEvent

    data class NewRule(val defaultName: String, val defaultMessage: String) : MainEvent
    data class EditRule(val rule: Rule) : MainEvent
    data object CloseEditor : MainEvent
    data class SaveRule(val rule: Rule) : MainEvent
    data class DeleteRule(val ruleId: Long) : MainEvent
    /** Saves a copy of [rule] (as shown in the editor) with all its connection settings and secrets. */
    data class DuplicateRule(val rule: Rule) : MainEvent
    /** Opens one of the rule's settings lists in a panel. */
    data class OpenSettings(val kind: SettingsKind) : MainEvent
    data class UpdateSettings(val draft: SettingsDraft) : MainEvent
    /** Done in the panel: the list goes back to the editor (saved with the rule). */
    data object ApplySettings : MainEvent
    data object CloseSettings : MainEvent
    /** Tests one setting as typed (not yet saved), completed with the main settings. */
    data class TestMqttSetting(val form: MqttSettingForm) : MainEvent
    data class TestTelegramSetting(val form: TelegramSettingForm) : MainEvent
    data class ReorderRules(val rules: List<Rule>) : MainEvent
    data class ToggleRule(val ruleId: Long, val enabled: Boolean) : MainEvent

    data class SetAlarm(val alarm: AlarmSettings) : MainEvent
    data object TestAlarm : MainEvent

    data object LoadLog : MainEvent
    data object ClearLog : MainEvent

    data class EditMqtt(val form: MqttForm) : MainEvent
    data object SaveMqtt : MainEvent
    data object TestMqtt : MainEvent
    data object ApplyMqttFix : MainEvent

    data class EditTelegram(val form: TelegramForm) : MainEvent
    data object SaveTelegram : MainEvent
    data object TestTelegram : MainEvent
    data class AllowTelegramChat(val chatId: Long) : MainEvent

    data object Resumed : MainEvent
    data object MessageShown : MainEvent
}
