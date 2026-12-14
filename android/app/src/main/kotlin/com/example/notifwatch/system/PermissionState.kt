package com.example.notifwatch.system

import android.content.Context
import android.os.Build

/** The permissions and special access the app depends on, read fresh whenever the screen resumes. */
data class PermissionState(
    val notificationAccess: Boolean = true,
    val postNotifications: Boolean = true,
    val batteryUnrestricted: Boolean = true,
    val fullScreen: Boolean = true,
    val alarmAudioWaiver: Boolean = true,
    val localNetwork: Boolean = true,
    /** Android 13+: the notification permission row is shown. */
    val asksPostNotifications: Boolean = false,
    /** Android 14+: the full-screen row is shown. */
    val asksFullScreen: Boolean = false,
    /** Android 17+: alarm-audio and local-network rows can be shown. */
    val isAndroid17: Boolean = false,
) {
    companion object {
        fun read(context: Context): PermissionState = PermissionState(
            notificationAccess = SystemAccess.hasNotificationAccess(context),
            postNotifications = SystemAccess.canPostNotifications(context),
            batteryUnrestricted = SystemAccess.isIgnoringBatteryOptimizations(context),
            fullScreen = SystemAccess.canUseFullScreen(context),
            alarmAudioWaiver = SystemAccess.hasAlarmAudioWaiver(context),
            localNetwork = SystemAccess.hasLocalNetworkAccess(context),
            asksPostNotifications = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
            asksFullScreen = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            isAndroid17 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN,
        )
    }
}
