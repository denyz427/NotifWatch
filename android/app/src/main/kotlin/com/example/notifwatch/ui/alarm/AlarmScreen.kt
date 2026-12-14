package com.example.notifwatch.ui.alarm

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.notifwatch.R
import com.example.notifwatch.ui.theme.NotifWatchTheme

private val AlarmRed = Color(0xFFB71C1C)

/**
 * The red alarm screen over the lock screen: recognisable as an alarm from across the room, with
 * one huge button that cannot be missed when just woken up.
 */
@Composable
fun AlarmScreen(ruleName: String, label: String, onStop: () -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier.fillMaxSize(), color = AlarmRed, contentColor = Color.White) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.alarm_heading), style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            Text(ruleName, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Text(label, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = Color.White.copy(alpha = 0.9f))
            Button(
                onClick = onStop,
                modifier = Modifier.fillMaxWidth().height(120.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = AlarmRed),
            ) {
                Text(stringResource(R.string.action_stop_alarm), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun AlarmScreenPreview() {
    NotifWatchTheme { AlarmScreen("Price alert", "Markets — GOLD", onStop = {}) }
}
