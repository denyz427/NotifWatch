package com.example.notifwatch.ui.main

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.example.notifwatch.R
import com.example.notifwatch.ui.components.HintText
import com.example.notifwatch.ui.components.OutputCardColors
import com.example.notifwatch.ui.components.SectionCard
import java.util.Locale

/** The recording log: newest entries on request, cleared or shared as a file. */
@Composable
fun LogSection(log: LogState, onEvent: (MainEvent) -> Unit, onShare: () -> Unit, modifier: Modifier = Modifier) {
    SectionCard(title = stringResource(R.string.log_title, megabytes(log.sizeBytes)), modifier = modifier) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onEvent(MainEvent.LoadLog) }, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.log_load), maxLines = 1)
            }
            OutlinedButton(
                onClick = { onEvent(MainEvent.ClearLog) },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.action_clear), maxLines = 1) }
            OutlinedButton(onClick = onShare, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.log_share), maxLines = 1)
            }
        }
        if (log.text.isEmpty()) {
            HintText(stringResource(R.string.log_empty_hint))
        } else {
            Card(Modifier.fillMaxWidth(), colors = OutputCardColors) {
                SelectionContainer {
                    Text(log.text, Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

private fun megabytes(bytes: Long): String = String.format(Locale.getDefault(), "%.2f MB", bytes / 1_048_576.0)
