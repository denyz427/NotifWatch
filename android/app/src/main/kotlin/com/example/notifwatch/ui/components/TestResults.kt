package com.example.notifwatch.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.example.notifwatch.R
import com.example.notifwatch.mqtt.MqttEndpoint
import com.example.notifwatch.telegram.TelegramChat

/** Result of a "Test connection" (main MQTT card or a rule's MQTT settings). */
data class MqttTestState(
    val running: Boolean = false,
    val report: String = "",
    val workingEndpoint: MqttEndpoint? = null,
    /** The working endpoint uses another type or port than the tested settings: offer to use it. */
    val differsFromSettings: Boolean = false,
)

/** Result of a "Test bot" (main Telegram card or a rule's Telegram settings). */
data class TelegramTestState(
    val running: Boolean = false,
    val report: String = "",
    /** Chats that wrote to the bot recently; each can be allowed. */
    val chats: List<TelegramChat> = emptyList(),
)

/** A test report in a monospace, selectable box; nothing while [report] is empty. */
@Composable
fun TestReport(report: String, modifier: Modifier = Modifier) {
    if (report.isBlank()) return
    Card(modifier.fillMaxWidth(), colors = OutputCardColors) {
        SelectionContainer {
            Text(report, Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        }
    }
}

/** "Name (id) wrote to your bot. [Allow]" */
@Composable
fun ChatRow(chat: TelegramChat, onAllow: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.telegram_unknown_chat, chat.title, chat.id),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedButton(onClick = onAllow) { Text(stringResource(R.string.telegram_allow_chat)) }
    }
}
