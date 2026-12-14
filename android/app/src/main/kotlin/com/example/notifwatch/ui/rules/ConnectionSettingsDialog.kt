package com.example.notifwatch.ui.rules

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.notifwatch.R
import com.example.notifwatch.data.ConnectionSecrets
import com.example.notifwatch.data.MqttSettings
import com.example.notifwatch.data.TelegramSettings
import com.example.notifwatch.engine.ConnectionResolver
import com.example.notifwatch.mqtt.MqttEndpoint
import com.example.notifwatch.mqtt.MqttTopic
import com.example.notifwatch.rules.RuleMqtt
import com.example.notifwatch.rules.RuleTelegram
import com.example.notifwatch.ui.components.ChatRow
import com.example.notifwatch.ui.components.ChoiceButton
import com.example.notifwatch.ui.components.HintText
import com.example.notifwatch.ui.components.MqttTestState
import com.example.notifwatch.ui.components.SecretInput
import com.example.notifwatch.ui.components.TelegramTestState
import com.example.notifwatch.ui.components.TestReport
import com.example.notifwatch.ui.components.TextInput

/** The data the settings panels show besides the draft itself. */
data class SettingsContext(
    val mainMqtt: MqttSettings,
    val mainTelegram: TelegramSettings,
    val mainSecretsSet: MainSecretsSet,
    /** The rule's publish topic: the default topic of MQTT send settings. */
    val rulePublishTopic: String,
)

/**
 * One of a rule's four settings lists (MQTT or Telegram, listen or send). A field left empty uses the
 * main settings. Done stores the list in the rule editor, merging identical settings. The draft lives
 * in the ViewModel, so rotation loses nothing typed and secrets never enter the saved instance state.
 */
@Composable
fun ConnectionSettingsDialog(
    draft: SettingsDraft,
    connections: RuleConnections,
    context: SettingsContext,
    mqttTests: Map<Int, MqttTestState>,
    telegramTests: Map<Int, TelegramTestState>,
    onChange: (SettingsDraft) -> Unit,
    onTestMqtt: (MqttSettingForm) -> Unit,
    onTestTelegram: (TelegramSettingForm) -> Unit,
    onDone: () -> Unit,
    onDismiss: () -> Unit,
) {
    val kind = draft.kind
    val count = if (kind.isMqtt) draft.mqtt.size else draft.telegram.size

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(kind.titleRes())) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                HintText(stringResource(R.string.settings_intro))
                if (kind.isMqtt) {
                    draft.mqtt.forEachIndexed { index, form ->
                        key(form.id) {
                            SettingCard(index + 1, onRemove = if (count > 1) ({ onChange(draft.remove(form.id)) }) else null) {
                                MqttSettingFields(
                                    form = form,
                                    listen = kind.isListen,
                                    context = context,
                                    test = mqttTests[form.id] ?: MqttTestState(),
                                    onChange = { onChange(draft.withMqtt(it)) },
                                    onTest = { onTestMqtt(form) },
                                )
                            }
                        }
                    }
                } else {
                    draft.telegram.forEachIndexed { index, form ->
                        key(form.id) {
                            SettingCard(index + 1, onRemove = if (count > 1) ({ onChange(draft.remove(form.id)) }) else null) {
                                TelegramSettingFields(
                                    form = form,
                                    listen = kind.isListen,
                                    context = context,
                                    test = telegramTests[form.id] ?: TelegramTestState(),
                                    onChange = { onChange(draft.withTelegram(it)) },
                                    onTest = { onTestTelegram(form) },
                                )
                            }
                        }
                    }
                }
                OutlinedButton(onClick = { onChange(draft.add(connections.nextId(draft))) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.settings_add))
                }
                OutlinedButton(onClick = { onChange(connections.copyInto(draft)) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.settings_copy_from, stringResource(kind.counterpart.titleRes())))
                }
                HintText(stringResource(if (kind.isMqtt || !kind.isListen) R.string.settings_copy_hint else R.string.settings_copy_hint_telegram_listen))
            }
        },
        confirmButton = {
            TextButton(onClick = onDone, enabled = draft.isValid) { Text(stringResource(R.string.action_done)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

fun SettingsKind.titleRes(): Int = when (this) {
    SettingsKind.MQTT_LISTEN -> R.string.settings_mqtt_listen
    SettingsKind.MQTT_SEND -> R.string.settings_mqtt_send
    SettingsKind.TELEGRAM_LISTEN -> R.string.settings_telegram_listen
    SettingsKind.TELEGRAM_SEND -> R.string.settings_telegram_send
}

@Composable
private fun SettingCard(number: Int, onRemove: (() -> Unit)?, content: @Composable () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.settings_number, number),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                if (onRemove != null) {
                    TextButton(onClick = onRemove) { Text(stringResource(R.string.settings_remove), color = MaterialTheme.colorScheme.error) }
                }
            }
            content()
        }
    }
}

/** One MQTT setting: what it really connects to, its fields (main values below), and its test. */
@Composable
private fun MqttSettingFields(
    form: MqttSettingForm,
    listen: Boolean,
    context: SettingsContext,
    test: MqttTestState,
    onChange: (MqttSettingForm) -> Unit,
    onTest: () -> Unit,
) {
    val main = context.mainMqtt
    val set = stringResource(R.string.main_set)
    val none = stringResource(R.string.main_none)
    val effective = effectiveMqtt(form.toSetting(), listen, context)
    val automaticPort = effectiveMqtt(form.toSetting().copy(port = RuleMqtt.AUTOMATIC_PORT), listen, context)?.link?.endpoint?.port
    val onMainBroker = effective != null && ConnectionResolver.isMainBroker(effective.link.endpoint, main)
    val loginHint = if (onMainBroker || effective == null) null else stringResource(R.string.rule_mqtt_own_broker_login)

    if (effective == null) {
        HintText(stringResource(R.string.rule_mqtt_no_broker), color = MaterialTheme.colorScheme.error)
    } else {
        Text(stringResource(R.string.rule_mqtt_connects_to, effective.link.endpoint.uri), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        HintText(
            when {
                effective.topic.isEmpty() && listen -> stringResource(R.string.rule_mqtt_listens_nothing)
                effective.topic.isEmpty() -> stringResource(R.string.rule_mqtt_publishes_nothing)
                listen -> stringResource(R.string.rule_mqtt_listens_on, effective.topic)
                else -> stringResource(R.string.rule_mqtt_publishes_to, effective.topic)
            },
            color = if (effective.topic.isEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    TextInput(
        form.broker, { onChange(form.copy(broker = it.take(253))) }, stringResource(R.string.rule_mqtt_broker),
        keyboardType = KeyboardType.Uri,
        supportingText = stringResource(R.string.main_value, main.broker.ifBlank { none }),
    )
    TextInput(
        form.port, { onChange(form.copy(port = it.filter(Char::isDigit).take(5))) }, stringResource(R.string.rule_mqtt_port),
        keyboardType = KeyboardType.Number,
        isError = form.portInvalid,
        supportingText = when {
            form.portInvalid -> stringResource(R.string.rule_mqtt_port_invalid)
            automaticPort != null -> stringResource(R.string.rule_mqtt_port_automatic, automaticPort)
            else -> null
        },
    )
    Text(stringResource(R.string.mqtt_scheme), style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        ChoiceButton(stringResource(R.string.rule_scheme_main), form.scheme.isEmpty(), MaterialTheme.colorScheme.primary) { onChange(form.copy(scheme = "")) }
        for (option in MqttEndpoint.SCHEMES) {
            ChoiceButton(option, form.scheme == option, MaterialTheme.colorScheme.primary) { onChange(form.copy(scheme = option)) }
        }
    }
    HintText(stringResource(R.string.main_value, main.scheme))
    val topicInvalid = form.topicInvalid(listen)
    TextInput(
        form.topic, { onChange(form.copy(topic = it.take(MqttTopic.MAX_LENGTH))) },
        stringResource(if (listen) R.string.rule_mqtt_topic else R.string.rule_mqtt_publish_topic),
        isError = topicInvalid,
        supportingText = when {
            topicInvalid && listen -> stringResource(R.string.rule_mqtt_topic_invalid)
            topicInvalid -> stringResource(R.string.editor_error_topic_wildcard)
            listen -> stringResource(R.string.main_value, main.topic.ifBlank { none })
            else -> stringResource(R.string.rule_mqtt_publish_topic_default, context.rulePublishTopic.ifBlank { none })
        },
    )
    TextInput(
        form.user, { onChange(form.copy(user = it.take(200))) }, stringResource(R.string.rule_mqtt_user),
        supportingText = loginHint ?: stringResource(R.string.main_value, main.user.ifBlank { none }),
    )
    SecretInput(
        form.password, { onChange(form.copy(password = it.take(500))) }, stringResource(R.string.rule_mqtt_password),
        supportingText = loginHint ?: stringResource(R.string.main_value, if (context.mainSecretsSet.mqttPassword) set else none),
    )
    SecretInput(
        form.sharedSecret, { onChange(form.copy(sharedSecret = it.take(500))) }, stringResource(R.string.rule_mqtt_secret),
        supportingText = stringResource(R.string.main_value, if (context.mainSecretsSet.mqttSharedSecret) set else none),
    )
    OutlinedButton(
        onClick = onTest,
        enabled = !test.running && form.isValid(listen) && effective != null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(stringResource(if (test.running) R.string.mqtt_testing else R.string.mqtt_test))
    }
    TestReport(test.report)
    val fix = test.workingEndpoint
    if (fix != null && test.differsFromSettings) {
        OutlinedButton(onClick = { onChange(form.copy(scheme = fix.scheme, port = fix.port.toString())) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.rule_mqtt_use_working, fix.scheme, fix.port))
        }
    }
}

/** What MONITOR would use for [setting]; the main secrets are stand-ins (only "set or not" is shown). */
private fun effectiveMqtt(setting: RuleMqtt, listen: Boolean, context: SettingsContext) = run {
    val mainStandIn = ConnectionSecrets(mqttPassword = if (context.mainSecretsSet.mqttPassword) "*" else "")
    if (listen) ConnectionResolver.mqttListen(setting, ConnectionSecrets(), context.mainMqtt, mainStandIn)
    else ConnectionResolver.mqttSend(setting, ConnectionSecrets(), context.rulePublishTopic, context.mainMqtt, mainStandIn)
}

/** One Telegram setting: bot and chats (main values below), and its test. */
@Composable
private fun TelegramSettingFields(
    form: TelegramSettingForm,
    listen: Boolean,
    context: SettingsContext,
    test: TelegramTestState,
    onChange: (TelegramSettingForm) -> Unit,
    onTest: () -> Unit,
) {
    val main = context.mainTelegram
    val none = stringResource(R.string.main_none)
    val chatsInvalid = form.chatsInvalid(listen)
    SecretInput(
        form.token, { onChange(form.copy(token = it.take(100))) }, stringResource(R.string.rule_telegram_token),
        isError = form.tokenInvalid,
        supportingText = when {
            form.tokenInvalid -> stringResource(R.string.telegram_token_invalid)
            context.mainSecretsSet.telegramToken -> stringResource(R.string.rule_telegram_token_main)
            else -> stringResource(R.string.main_value, none)
        },
    )
    if (listen) {
        TextInput(
            form.chats, { onChange(form.copy(chats = it.take(500))) }, stringResource(R.string.telegram_allowed_chats),
            isError = chatsInvalid,
            supportingText = if (chatsInvalid) stringResource(R.string.telegram_allowed_chats_invalid)
            else stringResource(R.string.main_value, main.allowedChatIds.joinToString(", ").ifEmpty { none }),
        )
    } else {
        val fallback = ConnectionResolver.sendChats(RuleTelegram(form.id), main)
        TextInput(
            form.chats, { onChange(form.copy(chats = it.take(500))) }, stringResource(R.string.rule_telegram_send_chats),
            isError = chatsInvalid,
            supportingText = when {
                chatsInvalid -> stringResource(R.string.editor_error_chat)
                fallback.isEmpty() -> stringResource(R.string.rule_telegram_send_chat_none)
                else -> stringResource(R.string.rule_telegram_send_chat_empty, fallback.joinToString(", "))
            },
        )
    }
    OutlinedButton(
        onClick = onTest,
        enabled = !test.running && form.isValid(listen) && (form.token.isNotBlank() || context.mainSecretsSet.telegramToken),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(stringResource(if (test.running) R.string.telegram_testing else R.string.telegram_test))
    }
    TestReport(test.report)
    for (chat in test.chats) {
        ChatRow(chat, onAllow = {
            val current = form.chatEntries()
            if (listen && current.isEmpty()) {
                // An empty list means "the main chats": allowing one more keeps those too.
                onChange(form.copy(chats = (main.allowedChatIds.map { it.toString() } + chat.id.toString()).distinct().joinToString(", ")))
            } else {
                onChange(form.copy(chats = (current + chat.id.toString()).distinct().joinToString(", ")))
            }
        })
    }
    if (!listen && test.chats.isNotEmpty()) HintText(stringResource(R.string.settings_send_allow_hint))
}
