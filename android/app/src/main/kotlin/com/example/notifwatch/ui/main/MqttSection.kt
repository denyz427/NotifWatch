package com.example.notifwatch.ui.main

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.notifwatch.R
import com.example.notifwatch.data.LinkStatus
import com.example.notifwatch.mqtt.MqttEndpoint
import com.example.notifwatch.ui.components.ChoiceButton
import com.example.notifwatch.ui.components.HintText
import com.example.notifwatch.ui.components.LinkStatusLines
import com.example.notifwatch.ui.components.MqttTestState
import com.example.notifwatch.ui.components.SecretInput
import com.example.notifwatch.ui.components.SectionCard
import com.example.notifwatch.ui.components.TestReport
import com.example.notifwatch.ui.components.TextInput
import com.example.notifwatch.ui.theme.StatusColors

/** The main MQTT settings, used by every rule for the fields its own MQTT settings leave empty. */
@Composable
fun MqttSection(
    form: MqttForm,
    test: MqttTestState,
    connections: List<LinkStatus>,
    onEvent: (MainEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    fun edit(changed: MqttForm) = onEvent(MainEvent.EditMqtt(changed))

    SectionCard(
        title = stringResource(R.string.mqtt_title),
        modifier = modifier,
        badge = if (form.broker.isNotBlank()) stringResource(R.string.common_on) to StatusColors.Monitoring else null,
    ) {
        HintText(stringResource(R.string.mqtt_intro))
        TextInput(form.broker, { edit(form.copy(broker = it.take(253))) }, stringResource(R.string.mqtt_broker), keyboardType = KeyboardType.Uri)
        TextInput(
            form.port,
            { edit(form.copy(port = it.filter(Char::isDigit).take(5))) },
            stringResource(R.string.mqtt_port, MqttEndpoint.defaultPort(form.scheme)),
            keyboardType = KeyboardType.Number,
        )
        Text(stringResource(R.string.mqtt_scheme), style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (scheme in MqttEndpoint.SCHEMES) {
                ChoiceButton(scheme, form.scheme == scheme, MaterialTheme.colorScheme.primary) {
                    // The port follows the type only while it still is the old type's default.
                    val keepPort = form.port.isNotBlank() && form.port.toIntOrNull() != MqttEndpoint.defaultPort(form.scheme)
                    edit(form.copy(scheme = scheme, port = if (keepPort) form.port else MqttEndpoint.defaultPort(scheme).toString()))
                }
            }
        }
        HintText(stringResource(R.string.mqtt_scheme_hint))
        TextInput(form.topic, { edit(form.copy(topic = it.take(200))) }, stringResource(R.string.mqtt_topic))
        TextInput(form.user, { edit(form.copy(user = it.take(200))) }, stringResource(R.string.mqtt_user))
        SecretInput(form.password, { edit(form.copy(password = it.take(500))) }, stringResource(R.string.mqtt_password))
        SecretInput(form.sharedSecret, { edit(form.copy(sharedSecret = it.take(500))) }, stringResource(R.string.mqtt_secret))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onEvent(MainEvent.SaveMqtt) }, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.action_save), maxLines = 1)
            }
            // Tests the values on screen, saved or not, and needs no MONITOR.
            OutlinedButton(onClick = { onEvent(MainEvent.TestMqtt) }, enabled = !test.running, modifier = Modifier.weight(1f)) {
                Text(stringResource(if (test.running) R.string.mqtt_testing else R.string.mqtt_test), maxLines = 1)
            }
        }
        TestReport(test.report)
        val fix = test.workingEndpoint
        if (fix != null && test.differsFromSettings) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onEvent(MainEvent.ApplyMqttFix) }, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.mqtt_apply), maxLines = 1)
                }
                OutlinedButton(onClick = { copyToClipboard(context, fix.host) }, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.mqtt_copy_host), maxLines = 1)
                }
            }
        }

        LinkStatusLines(connections, idleText = stringResource(R.string.mqtt_status_idle))
        HintText(stringResource(R.string.mqtt_security_note))
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("broker host", text))
    // Android 13+ shows its own confirmation.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, context.getString(R.string.mqtt_copied, text), Toast.LENGTH_SHORT).show()
    }
}
