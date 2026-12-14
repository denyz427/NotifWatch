package com.example.notifwatch.ui.main

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.example.notifwatch.R
import com.example.notifwatch.mqtt.MqttEndpoint
import com.example.notifwatch.system.PermissionState
import com.example.notifwatch.system.SystemAccess
import com.example.notifwatch.ui.components.HintText
import com.example.notifwatch.ui.components.PermissionRow
import com.example.notifwatch.ui.components.SectionCard

/**
 * Each permission with a live ✓/✗ and an "Enable" button while missing. Only notifications and the
 * local network have a quick dialog; the others are switched in system settings by design of Android.
 */
@Composable
fun PermissionsSection(
    permissions: PermissionState,
    /** The main broker and the rules' own brokers, as typed. */
    brokerHosts: List<String>,
    onRequestNotificationPermission: () -> Unit,
    onRequestLocalNetworkPermission: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    SectionCard(title = stringResource(R.string.permissions_title), modifier = modifier) {
        PermissionRow(stringResource(R.string.permission_notification_access), permissions.notificationAccess, {
            SystemAccess.openNotificationAccessSettings(context)
        })
        if (permissions.asksPostNotifications) {
            PermissionRow(stringResource(R.string.permission_post_notifications), permissions.postNotifications, onRequestNotificationPermission)
        }
        PermissionRow(stringResource(R.string.permission_battery), permissions.batteryUnrestricted, {
            SystemAccess.requestIgnoreBatteryOptimizations(context)
        })
        if (permissions.asksFullScreen) {
            PermissionRow(stringResource(R.string.permission_full_screen), permissions.fullScreen, {
                SystemAccess.openFullScreenSettings(context)
            })
        }
        // Shown only while missing: it is normally granted at install.
        if (permissions.isAndroid17 && !permissions.alarmAudioWaiver) {
            PermissionRow(stringResource(R.string.permission_alarm_audio), granted = false, onGrant = {
                SystemAccess.openExactAlarmSettings(context)
            })
        }
        // Only home-network brokers need the local network permission.
        val anyLocalBroker = brokerHosts.any { raw ->
            val host = MqttEndpoint.parse(raw, 0, "").host
            host.isNotBlank() && MqttEndpoint.looksLocal(host)
        }
        if (permissions.isAndroid17 && anyLocalBroker) {
            PermissionRow(stringResource(R.string.permission_local_network), permissions.localNetwork, onRequestLocalNetworkPermission)
        }
        if (!permissions.notificationAccess) {
            HintText(stringResource(R.string.permission_notification_access_missing), color = MaterialTheme.colorScheme.error)
        }
        HintText(stringResource(R.string.permissions_vendor_hint))
        OutlinedButton(onClick = { SystemAccess.openAppDetails(context) }) {
            Text(stringResource(R.string.permission_open_app_info))
        }
    }
}
