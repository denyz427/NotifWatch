package com.example.notifwatch.ui.sound

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import com.example.notifwatch.R
import com.example.notifwatch.rules.Rule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Remembers a launcher for the system sound picker. [onPicked] receives the chosen sound URI, or ""
 * when the user picked "Default". Cancelling changes nothing.
 */
@Composable
fun rememberSoundPicker(onPicked: (String) -> Unit): (current: String) -> Unit {
    val title = stringResource(R.string.sound_picker_title)
    val latestOnPicked by rememberUpdatedState(onPicked)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val picked = pickedUri(result)
        latestOnPicked(if (picked == null || picked == DEFAULT_ITEM_URI) "" else picked.toString())
    }
    return { current -> launcher.launch(pickerIntent(title, current)) }
}

/** The title of a sound, looked up off the main thread (it queries the media provider). */
@Composable
fun soundName(uri: String): String {
    val context = LocalContext.current
    val defaultName = stringResource(R.string.sound_name_default)
    val noneName = stringResource(R.string.sound_name_none)
    val unknownName = stringResource(R.string.sound_name_unknown)
    val name by produceState(initialValue = "…", uri) {
        value = when (uri) {
            "" -> defaultName
            Rule.SOUND_NONE -> noneName
            else -> withContext(Dispatchers.IO) { soundTitle(context, uri) } ?: unknownName
        }
    }
    return name
}

private fun soundTitle(context: Context, uri: String): String? =
    runCatching { RingtoneManager.getRingtone(context, uri.toUri())?.getTitle(context) }.getOrNull()

/**
 * What the picker returns for its "Default" row, mapped back to "". Without it the row returns the
 * phone's ringtone setting for TYPE_ALL, a sound of its own rather than the app's default.
 */
private val DEFAULT_ITEM_URI: Uri = Settings.System.DEFAULT_ALARM_ALERT_URI

private fun pickerIntent(title: String, current: String): Intent =
    Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
        .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALL)
        .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, title)
        .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
        .putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, DEFAULT_ITEM_URI)
        .apply {
            when {
                current.isEmpty() -> putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, DEFAULT_ITEM_URI)
                current != Rule.SOUND_NONE -> putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, current.toUri())
            }
        }

private fun pickedUri(result: ActivityResult): Uri? {
    val data = result.data ?: return null
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
    } else {
        @Suppress("DEPRECATION") // The typed overload exists from Android 13.
        data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
    }
}
