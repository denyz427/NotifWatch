package com.example.notifwatch.system

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.example.notifwatch.NotifListener
import com.example.notifwatch.mqtt.MqttEndpoint

/**
 * Checks of the permissions and special access the app depends on, and the system screens that grant
 * them. Everything that differs between Android versions is kept here, with the version named.
 * Checks are cheap and repeated whenever the app returns to the screen: the user can revoke any of them.
 */
object SystemAccess {

    fun hasNotificationAccess(context: Context): Boolean =
        context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

    /** Android 13+ asks for this at run time; older versions grant it at install. */
    fun canPostNotifications(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    /** Android 14+ grants full-screen alarms by default only to phone and clock apps. */
    fun canUseFullScreen(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        return manager.canUseFullScreenIntent()
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val power = context.getSystemService(PowerManager::class.java) ?: return false
        return power.isIgnoringBatteryOptimizations(context.packageName)
    }

    /**
     * Android 17 plays alarm sound from a service started in the background (after a restart or an
     * update) only with an exact-alarm permission. USE_EXACT_ALARM is granted at install, so this is
     * normally true; it is shown only if a phone refuses it.
     */
    fun hasAlarmAudioWaiver(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return false
        return alarms.canScheduleExactAlarms()
    }

    /** Android 17 (API 37) blocks connections to the home network without this runtime permission. */
    fun hasLocalNetworkAccess(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) ==
            PackageManager.PERMISSION_GRANTED

    /** True when [brokerHost] is a home-network address and the local network permission is missing. */
    fun needsLocalNetworkPermission(context: Context, brokerHost: String): Boolean =
        brokerHost.isNotBlank() && MqttEndpoint.looksLocal(MqttEndpoint.parse(brokerHost, 0, "").host) &&
            !hasLocalNetworkAccess(context)

    /** Opens NotifWatch's own notification-access page (Android 11+), else the full list. */
    fun openNotificationAccessSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val component = ComponentName(context, NotifListener::class.java).flattenToString()
            val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component)
            // Some phone makers do not have the detail page.
            if (tryStart(context, detail)) return
        }
        tryStart(context, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    /**
     * Shows the system dialog "let the app always run in the background", which needs the
     * REQUEST_IGNORE_BATTERY_OPTIMIZATIONS permission. Falls back to the app's info page.
     */
    @SuppressLint("BatteryLife") // Background monitoring is this app's purpose; it is not on Google Play.
    fun requestIgnoreBatteryOptimizations(context: Context) {
        val dialog = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri(context))
        if (!tryStart(context, dialog)) openAppDetails(context)
    }

    fun openFullScreenSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            tryStart(context, Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, packageUri(context)))
        ) return
        openAppDetails(context)
    }

    fun openExactAlarmSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            tryStart(context, Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri(context)))
        ) return
        openAppDetails(context)
    }

    /** The app's info page: battery, permissions, notifications, "Allow restricted settings". */
    fun openAppDetails(context: Context) {
        tryStart(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri(context)))
    }

    private fun packageUri(context: Context): Uri = "package:${context.packageName}".toUri()

    private fun tryStart(context: Context, intent: Intent): Boolean = try {
        if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        false
    }
}
