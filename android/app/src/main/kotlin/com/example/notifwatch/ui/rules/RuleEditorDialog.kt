package com.example.notifwatch.ui.rules

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.example.notifwatch.R
import com.example.notifwatch.data.ConnectionSecrets
import com.example.notifwatch.data.MqttSettings
import com.example.notifwatch.data.TelegramSettings
import com.example.notifwatch.engine.ConnectionResolver
import com.example.notifwatch.rules.KeywordExpression
import com.example.notifwatch.rules.Rule
import com.example.notifwatch.rules.RuleMqtt
import com.example.notifwatch.rules.RuleTelegram
import com.example.notifwatch.ui.components.HintText
import com.example.notifwatch.ui.components.NumberField
import com.example.notifwatch.ui.components.SettingSwitch
import com.example.notifwatch.ui.components.rememberHaptics
import com.example.notifwatch.ui.sound.rememberSoundPicker
import com.example.notifwatch.ui.sound.soundName

/**
 * Edits one rule. Field values survive rotation (rememberSaveable keyed by the rule id); the rule's
 * connection settings and their secrets live in [editor], kept by the ViewModel, and are edited in
 * [ConnectionSettingsDialog]. Save is disabled only while the publish topic is invalid; every problem
 * is shown on its own field.
 */
@Composable
fun RuleEditorDialog(
    editor: RuleEditorState,
    mainMqtt: MqttSettings,
    mainTelegram: TelegramSettings,
    onDismiss: () -> Unit,
    onSave: (Rule) -> Unit,
    onDuplicate: (Rule) -> Unit,
    onDelete: () -> Unit,
    onOpenSettings: (SettingsKind) -> Unit,
    onDraftChange: (SettingsDraft) -> Unit,
    onDraftDone: () -> Unit,
    onDraftDismiss: () -> Unit,
    onTestMqtt: (MqttSettingForm) -> Unit,
    onTestTelegram: (TelegramSettingForm) -> Unit,
) {
    val rule = editor.rule
    val connections = editor.connections
    val key = rule.id
    var name by rememberSaveable(key) { mutableStateOf(rule.name) }
    var watchNotifications by rememberSaveable(key) { mutableStateOf(rule.watchNotifications) }
    var watchTelegram by rememberSaveable(key) { mutableStateOf(rule.watchTelegram) }
    var keywords by rememberSaveable(key, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(rule.keywordExpression)) }
    var exclusions by rememberSaveable(key) { mutableStateOf(rule.exclusions.joinToString(", ")) }
    var wholeWord by rememberSaveable(key) { mutableStateOf(rule.wholeWord) }
    // Packages joined by newlines (package names never contain one), so the value is saveable.
    var apps by rememberSaveable(key) { mutableStateOf(rule.appPackages.sorted().joinToString("\n")) }
    var watchMqtt by rememberSaveable(key) { mutableStateOf(rule.watchMqtt) }
    var mqttCommand by rememberSaveable(key) { mutableStateOf(rule.mqttCommand) }
    var ringAlarm by rememberSaveable(key) { mutableStateOf(rule.ringAlarm) }
    var soundUri by rememberSaveable(key) { mutableStateOf(rule.soundUri) }
    var minutes by rememberSaveable(key) { mutableStateOf((rule.alarmSeconds / 60).toString()) }
    var seconds by rememberSaveable(key) { mutableStateOf((rule.alarmSeconds % 60).toString()) }
    var publishMqtt by rememberSaveable(key) { mutableStateOf(rule.publishMqtt) }
    var publishTopic by rememberSaveable(key) { mutableStateOf(rule.mqttPublishTopic) }
    var publishMessage by rememberSaveable(key) { mutableStateOf(rule.mqttPublishMessage) }
    var sendTelegram by rememberSaveable(key) { mutableStateOf(rule.sendTelegram) }
    var telegramMessage by rememberSaveable(key) { mutableStateOf(rule.telegramMessage) }
    var showAppPicker by rememberSaveable(key) { mutableStateOf(false) }

    val pickSound = rememberSoundPicker { soundUri = it }
    val resources = LocalResources.current
    val appSet = apps.split('\n').filter { it.isNotBlank() }.toSet()
    val expressionProblem = KeywordExpression.findProblem(keywords.text)
    val commandMissing = watchMqtt && mqttCommand.isBlank()
    val neverFires = (!watchMqtt || commandMissing) && (keywords.text.isBlank() || (!watchNotifications && !watchTelegram))
    val doesNothing = !ringAlarm && !publishMqtt && !sendTelegram
    val durationSeconds = (minutes.toIntOrNull() ?: 0) * 60 + (seconds.toIntOrNull() ?: 0)

    // Settings the rule really uses (an empty list = one setting on the main settings).
    val mqttListen = connections.mqttListen.ifEmpty { listOf(RuleMqtt(0)) }
    val mqttSend = connections.mqttSend.ifEmpty { listOf(RuleMqtt(0)) }
    val telegramListen = connections.telegramListen.ifEmpty { listOf(RuleTelegram(0)) }
    val telegramSend = connections.telegramSend.ifEmpty { listOf(RuleTelegram(0)) }
    fun ownToken(id: Int) = connections.secrets[id]?.telegramToken.orEmpty().isNotBlank()

    val publishTopicWildcard = publishTopic.contains('+') || publishTopic.contains('#')
    val publishTopicMissing = publishMqtt && publishTopic.isBlank() && mqttSend.any { it.topic.isBlank() }
    val topicInvalid = publishMqtt && (publishTopicWildcard || publishTopicMissing)
    val noBroker = mainMqtt.broker.isBlank() &&
        ((watchMqtt && !commandMissing && mqttListen.any { it.broker.isBlank() }) || (publishMqtt && mqttSend.any { it.broker.isBlank() }))
    val noListenTopic = watchMqtt && mainMqtt.topic.isBlank() && mqttListen.any { it.topic.isBlank() }
    val noToken = !editor.mainSecretsSet.telegramToken &&
        ((watchTelegram && telegramListen.any { !ownToken(it.id) }) || (sendTelegram && telegramSend.any { !ownToken(it.id) }))
    val noAllowedChats = watchTelegram && mainTelegram.allowedChatIds.isEmpty() && telegramListen.any { it.chats.isEmpty() }
    val sendChats = telegramSend.map { ConnectionResolver.sendChats(it, mainTelegram) }

    fun currentRule() = rule.copy(
        name = name.trim().ifEmpty { rule.name },
        watchNotifications = watchNotifications,
        watchTelegram = watchTelegram,
        keywordExpression = keywords.text.trim(),
        exclusions = exclusions.split(',').map { it.trim() }.filter { it.isNotEmpty() },
        wholeWord = wholeWord,
        appPackages = appSet,
        watchMqtt = watchMqtt,
        mqttCommand = mqttCommand.trim(),
        ringAlarm = ringAlarm,
        soundUri = soundUri,
        alarmSeconds = durationSeconds,
        publishMqtt = publishMqtt,
        mqttPublishTopic = publishTopic.trim(),
        mqttPublishMessage = publishMessage,
        sendTelegram = sendTelegram,
        telegramMessage = telegramMessage,
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.editor_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(Rule.MAX_NAME_LENGTH) },
                    label = { Text(stringResource(R.string.editor_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                SectionHeading(stringResource(R.string.editor_when))
                SettingSwitch(stringResource(R.string.editor_watch_notifications), watchNotifications, { watchNotifications = it })
                if (watchNotifications) {
                    OutlinedButton(onClick = { showAppPicker = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (appSet.isEmpty()) stringResource(R.string.editor_apps_all) else pluralStringResource(R.plurals.editor_apps_selected, appSet.size, appSet.size))
                    }
                }
                SettingSwitch(
                    stringResource(R.string.editor_watch_telegram),
                    watchTelegram,
                    { watchTelegram = it },
                    supportingText = stringResource(R.string.editor_watch_telegram_hint),
                )
                if (watchTelegram) {
                    SettingsButton(SettingsKind.TELEGRAM_LISTEN, connections, onOpenSettings)
                    if (noAllowedChats) HintText(stringResource(R.string.editor_warning_no_allowed_chats), color = MaterialTheme.colorScheme.error)
                }
                OutlinedTextField(
                    value = keywords,
                    onValueChange = { if (it.text.length <= Rule.MAX_TEXT_LENGTH) keywords = it },
                    label = { Text(stringResource(R.string.editor_keywords)) },
                    isError = expressionProblem != null,
                    supportingText = expressionProblem?.let { { Text(stringResource(it.messageRes())) } },
                    modifier = Modifier.fillMaxWidth(),
                )
                // Insert operators at the cursor, so nobody has to type && || ! on a phone keyboard.
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OperatorButton(stringResource(R.string.editor_op_and), Modifier.weight(1f)) { keywords = keywords.insert(" && ") }
                    OperatorButton(stringResource(R.string.editor_op_or), Modifier.weight(1f)) { keywords = keywords.insert(" || ") }
                    OperatorButton(stringResource(R.string.editor_op_not), Modifier.weight(1f)) { keywords = keywords.insert(" !") }
                    OperatorButton(stringResource(R.string.editor_op_open), Modifier.weight(1f)) { keywords = keywords.insert("(") }
                    OperatorButton(stringResource(R.string.editor_op_close), Modifier.weight(1f)) { keywords = keywords.insert(")") }
                }
                HintText(stringResource(R.string.editor_keywords_hint))
                OutlinedTextField(
                    value = exclusions,
                    onValueChange = { exclusions = it.take(Rule.MAX_TEXT_LENGTH) },
                    label = { Text(stringResource(R.string.editor_exceptions)) },
                    supportingText = if (exclusions.isNotBlank()) {
                        { Text(stringResource(R.string.editor_exceptions_hint)) }
                    } else null,
                    modifier = Modifier.fillMaxWidth(),
                )
                CheckRow(stringResource(R.string.editor_whole_word), wholeWord) { wholeWord = it }
                HintText(stringResource(if (wholeWord) R.string.editor_whole_word_on else R.string.editor_whole_word_off))
                SettingSwitch(
                    stringResource(R.string.editor_watch_mqtt),
                    watchMqtt,
                    { watchMqtt = it },
                    supportingText = stringResource(R.string.editor_watch_mqtt_hint),
                )
                if (watchMqtt) {
                    OutlinedTextField(
                        value = mqttCommand,
                        onValueChange = { mqttCommand = it.take(Rule.MAX_TEXT_LENGTH) },
                        label = { Text(stringResource(R.string.editor_mqtt_command)) },
                        singleLine = true,
                        isError = commandMissing,
                        supportingText = {
                            Text(stringResource(if (commandMissing) R.string.editor_error_command else R.string.editor_mqtt_command_hint))
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SettingsButton(SettingsKind.MQTT_LISTEN, connections, onOpenSettings)
                    if (noListenTopic) HintText(stringResource(R.string.editor_warning_no_topic), color = MaterialTheme.colorScheme.error)
                }

                SectionHeading(stringResource(R.string.editor_then))
                SettingSwitch(stringResource(R.string.editor_ring_alarm), ringAlarm, { ringAlarm = it })
                if (ringAlarm) {
                    OutlinedButton(onClick = { pickSound(soundUri) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.editor_sound, soundName(soundUri)))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { soundUri = "" }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.editor_sound_default)) }
                        TextButton(onClick = { soundUri = Rule.SOUND_NONE }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.editor_sound_none)) }
                    }
                    if (soundUri == Rule.SOUND_NONE) HintText(stringResource(R.string.editor_sound_none_hint))
                    HintText(stringResource(R.string.editor_duration))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        NumberField(minutes, { minutes = it }, 3, stringResource(R.string.minutes_short), Modifier.weight(1f))
                        NumberField(seconds, { seconds = it }, 2, stringResource(R.string.seconds_short), Modifier.weight(1f))
                    }
                    HintText(
                        if (durationSeconds == 0) stringResource(R.string.editor_duration_default)
                        else stringResource(R.string.editor_duration_value, durationSeconds / 60, durationSeconds % 60)
                    )
                }

                SettingSwitch(stringResource(R.string.editor_publish_mqtt), publishMqtt, { publishMqtt = it })
                if (publishMqtt) {
                    OutlinedTextField(
                        value = publishTopic,
                        onValueChange = { publishTopic = it.take(Rule.MAX_TEXT_LENGTH) },
                        label = { Text(stringResource(R.string.editor_publish_topic)) },
                        singleLine = true,
                        isError = topicInvalid,
                        supportingText = {
                            Text(
                                stringResource(
                                    when {
                                        publishTopicWildcard -> R.string.editor_error_topic_wildcard
                                        publishTopicMissing -> R.string.editor_error_topic
                                        else -> R.string.editor_publish_topic_hint
                                    }
                                )
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = publishMessage,
                        onValueChange = { publishMessage = it.take(Rule.MAX_TEXT_LENGTH) },
                        label = { Text(stringResource(R.string.editor_publish_message)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SettingsButton(SettingsKind.MQTT_SEND, connections, onOpenSettings)
                    HintText(stringResource(R.string.editor_publish_hint))
                }

                SettingSwitch(stringResource(R.string.editor_send_telegram), sendTelegram, { sendTelegram = it })
                if (sendTelegram) {
                    OutlinedTextField(
                        value = telegramMessage,
                        onValueChange = { telegramMessage = it.take(Rule.MAX_TEXT_LENGTH) },
                        label = { Text(stringResource(R.string.editor_telegram_message)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SettingsButton(SettingsKind.TELEGRAM_SEND, connections, onOpenSettings)
                    if (sendChats.any { it.isEmpty() }) {
                        HintText(stringResource(R.string.editor_send_to_none), color = MaterialTheme.colorScheme.error)
                    } else {
                        HintText(stringResource(R.string.editor_send_to, sendChats.flatten().distinct().joinToString(", ")))
                    }
                }
                if (publishMqtt || sendTelegram) HintText(stringResource(R.string.editor_placeholders))

                if (neverFires) HintText(stringResource(R.string.editor_warning_no_trigger), color = MaterialTheme.colorScheme.error)
                if (doesNothing) HintText(stringResource(R.string.editor_warning_no_action), color = MaterialTheme.colorScheme.error)
                if (noBroker) HintText(stringResource(R.string.editor_warning_no_broker), color = MaterialTheme.colorScheme.error)
                if (noToken) HintText(stringResource(R.string.editor_warning_no_token), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = !topicInvalid, onClick = { onSave(currentRule()) }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            Row {
                if (!editor.isNew) {
                    TextButton(onClick = onDelete) { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) }
                    TextButton(
                        onClick = {
                            val shown = currentRule()
                            onDuplicate(shown.copy(name = resources.getString(R.string.rule_copy_name, shown.name).take(Rule.MAX_NAME_LENGTH)))
                        },
                        enabled = !topicInvalid,
                    ) { Text(stringResource(R.string.action_duplicate)) }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
            }
        },
    )

    // Composed after the editor, so these windows open on top of it (also after a rotation).
    editor.draft?.let { draft ->
        ConnectionSettingsDialog(
            draft = draft,
            connections = connections,
            context = SettingsContext(mainMqtt, mainTelegram, editor.mainSecretsSet, publishTopic.trim()),
            mqttTests = editor.mqttTests,
            telegramTests = editor.telegramTests,
            onChange = onDraftChange,
            onTestMqtt = onTestMqtt,
            onTestTelegram = onTestTelegram,
            onDone = onDraftDone,
            onDismiss = onDraftDismiss,
        )
    }
    if (showAppPicker) {
        AppPickerDialog(
            selected = appSet,
            onDismiss = { showAppPicker = false },
            onConfirm = { apps = it.sorted().joinToString("\n"); showAppPicker = false },
        )
    }
}

/** Opens one of the rule's settings lists; below the title, what it holds ("Main settings", "Own: broker, topic", "3 settings"). */
@Composable
private fun SettingsButton(kind: SettingsKind, connections: RuleConnections, onOpen: (SettingsKind) -> Unit) {
    val summary = if (kind.isMqtt) {
        val settings = connections.mqtt(kind)
        when (settings.size) {
            0 -> stringResource(R.string.editor_uses_main)
            1 -> ownFieldsText(mqttOwnFields(settings[0], connections.secrets[settings[0].id]))
            else -> pluralStringResource(R.plurals.settings_count, settings.size, settings.size)
        }
    } else {
        val settings = connections.telegram(kind)
        when (settings.size) {
            0 -> stringResource(R.string.editor_uses_main)
            1 -> ownFieldsText(
                buildList {
                    if (connections.secrets[settings[0].id]?.telegramToken.orEmpty().isNotBlank()) add(R.string.field_bot)
                    if (settings[0].chats.isNotEmpty()) add(if (kind.isListen) R.string.field_allowed_chats else R.string.field_send_chat)
                }
            )
            else -> pluralStringResource(R.plurals.settings_count, settings.size, settings.size)
        }
    }
    OutlinedButton(onClick = { onOpen(kind) }, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth()) {
            Text(stringResource(kind.titleRes()), fontWeight = FontWeight.SemiBold)
            Text(summary, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun mqttOwnFields(setting: RuleMqtt, secrets: ConnectionSecrets?): List<Int> = buildList {
    if (setting.broker.isNotBlank()) add(R.string.field_broker)
    if (setting.port != RuleMqtt.AUTOMATIC_PORT) add(R.string.field_port)
    if (setting.scheme.isNotEmpty()) add(R.string.field_type)
    if (setting.topic.isNotBlank()) add(R.string.field_topic)
    if (setting.user.isNotBlank()) add(R.string.field_username)
    if (secrets?.mqttPassword.orEmpty().isNotEmpty()) add(R.string.field_password)
    if (secrets?.mqttSharedSecret.orEmpty().isNotEmpty()) add(R.string.field_shared_secret)
}

@Composable
private fun ownFieldsText(fields: List<Int>): String =
    if (fields.isEmpty()) stringResource(R.string.editor_uses_main)
    else stringResource(R.string.editor_uses_own, fields.map { stringResource(it) }.joinToString(", "))

private fun KeywordExpression.Problem.messageRes(): Int = when (this) {
    KeywordExpression.Problem.UNCLOSED_PARENTHESIS -> R.string.editor_problem_unclosed
    KeywordExpression.Problem.UNOPENED_PARENTHESIS -> R.string.editor_problem_unopened
    KeywordExpression.Problem.MISSING_KEYWORD -> R.string.editor_problem_missing_keyword
    KeywordExpression.Problem.MISSING_OPERATOR -> R.string.editor_problem_missing_operator
}

/** Inserts [text] at the cursor (replacing a selection) and puts the cursor after it. */
private fun TextFieldValue.insert(text: String): TextFieldValue {
    val start = selection.min.coerceIn(0, this.text.length)
    val end = selection.max.coerceIn(0, this.text.length)
    val updated = this.text.substring(0, start) + text + this.text.substring(end)
    if (updated.length > Rule.MAX_TEXT_LENGTH) return this
    return TextFieldValue(updated, selection = TextRange(start + text.length))
}

@Composable
private fun SectionHeading(text: String) {
    Column(Modifier.padding(top = 8.dp)) {
        HorizontalDivider()
        Text(
            text,
            Modifier.padding(top = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun OperatorButton(label: String, modifier: Modifier, onClick: () -> Unit) {
    // No horizontal padding, so five buttons fit in one row on a narrow phone.
    OutlinedButton(onClick = onClick, modifier = modifier, contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp)) {
        Text(label, maxLines = 1)
    }
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val haptics = rememberHaptics()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = checked, role = Role.Checkbox) { on ->
            haptics.toggle(on)
            onChange(on)
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(label, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
    }
}
