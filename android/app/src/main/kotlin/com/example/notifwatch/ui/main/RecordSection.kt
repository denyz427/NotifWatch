package com.example.notifwatch.ui.main

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.notifwatch.R
import com.example.notifwatch.data.Mode
import com.example.notifwatch.data.Settings
import com.example.notifwatch.ui.components.ChoiceButton
import com.example.notifwatch.ui.components.SectionCard
import com.example.notifwatch.ui.rules.AppPickerDialog
import com.example.notifwatch.ui.theme.StatusColors
import java.util.Date

/** RECORD mode: log notifications for a while, to see their real text before writing rules. */
@Composable
fun RecordSection(settings: Settings, onEvent: (MainEvent) -> Unit, modifier: Modifier = Modifier) {
    var showAppPicker by rememberSaveable { mutableStateOf(false) }
    val recording = settings.mode == Mode.RECORDING

    SectionCard(
        title = stringResource(R.string.record_title),
        modifier = modifier,
        badge = if (recording) stringResource(R.string.badge_active) to StatusColors.Recording else null,
    ) {
        OutlinedButton(onClick = { showAppPicker = true }, modifier = Modifier.fillMaxWidth()) {
            Text(
                if (settings.recordPackages.isEmpty()) stringResource(R.string.record_source_all)
                else pluralStringResource(R.plurals.record_source_apps, settings.recordPackages.size, settings.recordPackages.size)
            )
        }
        Text(stringResource(R.string.record_for), style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((label, minutes) in DURATIONS) {
                ChoiceButton(stringResource(label), recording && settings.recordMinutes == minutes, StatusColors.Recording) {
                    onEvent(MainEvent.SetMode(Mode.RECORDING, minutes))
                }
            }
        }
        if (recording) {
            Text(
                if (settings.recordUntilMs == 0L) stringResource(R.string.record_no_limit)
                else stringResource(R.string.record_stops_at, clockTime(LocalContext.current, settings.recordUntilMs)),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = StatusColors.Recording,
            )
        }
    }

    if (showAppPicker) {
        AppPickerDialog(
            selected = settings.recordPackages,
            onDismiss = { showAppPicker = false },
            onConfirm = {
                onEvent(MainEvent.SetRecordPackages(it))
                showAppPicker = false
            },
        )
    }
}

/** Button label and recording length in minutes; 0 records until switched off. */
private val DURATIONS = listOf(
    R.string.record_5m to 5,
    R.string.record_15m to 15,
    R.string.record_60m to 60,
    R.string.record_unlimited to 0,
)

/** The time of day as the phone shows it: its language and its 12 or 24 hour setting. */
private fun clockTime(context: Context, epochMs: Long): String =
    DateFormat.getTimeFormat(context).format(Date(epochMs))
