package com.example.notifwatch.ui.main

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.notifwatch.R
import com.example.notifwatch.data.Mode
import com.example.notifwatch.ui.components.ChoiceButton
import com.example.notifwatch.ui.components.HintText
import com.example.notifwatch.ui.theme.StatusColors

/** Top card: one glance tells the state (green monitoring, amber recording, grey off) and any problem. */
@Composable
fun StatusSection(state: MainUiState, onEvent: (MainEvent) -> Unit, modifier: Modifier = Modifier) {
    val mode = state.settings.mode
    val color by animateColorAsState(
        when (mode) {
            Mode.MONITORING -> StatusColors.Monitoring
            Mode.RECORDING -> StatusColors.Recording
            Mode.OFF -> StatusColors.Idle
        },
        label = "statusColor",
    )
    Card(modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = color, contentColor = Color.White)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                stringResource(
                    when (mode) {
                        Mode.MONITORING -> R.string.status_monitoring
                        Mode.RECORDING -> R.string.status_recording
                        Mode.OFF -> R.string.status_off
                    }
                ),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                stringResource(
                    when (mode) {
                        Mode.MONITORING ->
                            if (state.settings.alarm.vibrateOnly) R.string.status_monitoring_detail_vibrate_only
                            else R.string.status_monitoring_detail
                        Mode.RECORDING -> R.string.status_recording_detail
                        Mode.OFF -> R.string.status_off_detail
                    }
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            val warnings = buildList {
                if (mode != Mode.OFF && !state.permissions.notificationAccess) add(R.string.warning_no_notification_access)
                if (mode == Mode.MONITORING && !state.permissions.postNotifications) add(R.string.warning_notifications_blocked)
                if (mode == Mode.MONITORING && !state.live.serviceRunning) add(R.string.warning_service_not_running)
            }
            for (warning in warnings) Text("⚠ " + stringResource(warning), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
            if (state.settings.stoppedByForceStop) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.notice_force_stopped), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { onEvent(MainEvent.DismissForceStopNotice) }) {
                        Text(stringResource(R.string.action_dismiss), color = Color.White)
                    }
                }
            }
        }
    }
}

/** MONITOR and OFF; the active mode is filled. OFF also silences a ringing alarm at once. */
@Composable
fun ModeButtons(mode: Mode, onEvent: (MainEvent) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceButton(stringResource(R.string.mode_monitor), mode == Mode.MONITORING, StatusColors.Monitoring) {
                onEvent(MainEvent.SetMode(Mode.MONITORING))
            }
            ChoiceButton(stringResource(R.string.mode_off), mode == Mode.OFF, StatusColors.Problem) {
                onEvent(MainEvent.SetMode(Mode.OFF))
            }
        }
        HintText(stringResource(R.string.mode_off_hint))
    }
}
