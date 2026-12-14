package com.example.notifwatch.ui.main

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.notifwatch.R
import com.example.notifwatch.data.AlarmSettings
import com.example.notifwatch.ui.components.HintText
import com.example.notifwatch.ui.components.NumberField
import com.example.notifwatch.ui.components.SectionCard
import com.example.notifwatch.ui.components.SettingSwitch
import com.example.notifwatch.ui.sound.rememberSoundPicker
import com.example.notifwatch.ui.sound.soundName
import com.example.notifwatch.ui.theme.StatusColors

@Composable
fun SoundSection(alarm: AlarmSettings, onEvent: (MainEvent) -> Unit, modifier: Modifier = Modifier) {
    fun update(changed: AlarmSettings) = onEvent(MainEvent.SetAlarm(changed))
    val pickSound = rememberSoundPicker { update(alarm.copy(defaultSoundUri = it)) }
    var minutes by rememberSaveable { mutableStateOf((alarm.defaultAlarmSeconds / 60).toString()) }
    var seconds by rememberSaveable { mutableStateOf((alarm.defaultAlarmSeconds % 60).toString()) }
    fun saveDuration() = update(alarm.copy(defaultAlarmSeconds = (minutes.toIntOrNull() ?: 0) * 60 + (seconds.toIntOrNull() ?: 0)))

    SectionCard(
        title = stringResource(R.string.sound_title),
        modifier = modifier,
        badge = if (alarm.vibrateOnly) stringResource(R.string.badge_vibrate_only) to StatusColors.Recording else null,
    ) {
        OutlinedButton(onClick = { pickSound(alarm.defaultSoundUri) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.sound_default, soundName(alarm.defaultSoundUri)))
        }
        SettingSwitch(stringResource(R.string.sound_vibrate), alarm.vibrate, { update(alarm.copy(vibrate = it)) })
        SettingSwitch(
            stringResource(R.string.sound_vibrate_only),
            alarm.vibrateOnly,
            { update(alarm.copy(vibrateOnly = it)) },
            supportingText = stringResource(if (alarm.vibrateOnly) R.string.sound_vibrate_only_on else R.string.sound_vibrate_only_off),
        )
        SettingSwitch(
            stringResource(R.string.sound_force_volume),
            alarm.forceMaxVolume,
            { update(alarm.copy(forceMaxVolume = it)) },
            supportingText = stringResource(R.string.sound_force_volume_hint),
        )
        SettingSwitch(stringResource(R.string.sound_full_screen), alarm.fullScreen, { update(alarm.copy(fullScreen = it)) })
        HintText(stringResource(R.string.sound_default_duration))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            NumberField(minutes, { minutes = it; saveDuration() }, 3, stringResource(R.string.minutes_short), Modifier.weight(1f))
            NumberField(seconds, { seconds = it; saveDuration() }, 2, stringResource(R.string.seconds_short), Modifier.weight(1f))
        }
        OutlinedButton(onClick = { onEvent(MainEvent.TestAlarm) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.sound_test))
        }
    }
}
