package com.example.notifwatch.alarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.example.notifwatch.AlarmActivity
import com.example.notifwatch.AlarmService
import com.example.notifwatch.MainActivity
import com.example.notifwatch.R
import com.example.notifwatch.system.SystemAccess

/**
 * Notification channels and the notifications NotifWatch posts. Channel ids are stored on phones
 * (users' per-channel settings hang on them): never rename them.
 */
object AppNotifications {

    /** Low-importance "monitoring is on" notification of the foreground service. */
    const val CHANNEL_MONITORING = "watch"
    /** The ringing alarm; silent channel, because the app plays sound and vibration itself. */
    const val CHANNEL_ALARM = "alarm"
    /** Things to know, such as "monitoring stopped". */
    const val CHANNEL_NOTICES = "notices"

    const val ID_MONITORING = 1
    const val ID_ALARM = 2
    const val ID_NOTICE = 3

    private const val REQUEST_OPEN_APP = 0
    private const val REQUEST_STOP_ALARM = 1
    private const val REQUEST_ALARM_SCREEN = 3
    private const val REQUEST_TURN_OFF = 4

    /** Creating an existing channel only updates its name; safe to call on every start. */
    fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_MONITORING,
                context.getString(R.string.channel_monitoring),
                NotificationManager.IMPORTANCE_LOW,
            )
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ALARM, context.getString(R.string.channel_alarm), NotificationManager.IMPORTANCE_HIGH)
                .apply {
                    setSound(null, null)
                    enableVibration(false)
                }
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_NOTICES,
                context.getString(R.string.channel_notices),
                NotificationManager.IMPORTANCE_DEFAULT,
            )
        )
    }

    /** The foreground service notification, with a "Turn off" action. */
    fun monitoring(context: Context, sources: String): Notification =
        NotificationCompat.Builder(context, CHANNEL_MONITORING)
            .setSmallIcon(R.drawable.ic_stat_notifwatch)
            .setContentTitle(context.getString(R.string.notification_monitoring_title))
            .setContentText(sources)
            .setOngoing(true)
            .setShowWhen(false)
            .setContentIntent(openApp(context))
            .addAction(0, context.getString(R.string.action_turn_off), serviceIntent(context, AlarmService.ACTION_TURN_OFF, REQUEST_TURN_OFF))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    /**
     * The ringing alarm. Opens the red alarm screen over the lock screen (full-screen intent) when the
     * user allows it. The lock screen shows only the rule name unless the user's lock-screen settings
     * allow notification contents.
     */
    fun alarm(
        context: Context,
        request: AlarmRequest,
        silent: Boolean,
        fullScreen: Boolean,
        startRingFromScreen: Boolean = false,
    ): Notification {
        val screen = PendingIntent.getActivity(
            context,
            REQUEST_ALARM_SCREEN,
            AlarmActivity.intent(context, request, startRingFromScreen),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val title = context.getString(
            if (silent) R.string.notification_alarm_title_silent else R.string.notification_alarm_title,
            request.ruleName,
        )
        val publicVersion = NotificationCompat.Builder(context, CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_stat_notifwatch)
            .setContentTitle(title)
            .build()
        val builder = NotificationCompat.Builder(context, CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_stat_notifwatch)
            .setContentTitle(title)
            .setContentText(request.label)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setOngoing(true)
            .setContentIntent(screen)
            .addAction(0, context.getString(R.string.action_stop_alarm), serviceIntent(context, AlarmService.ACTION_STOP_ALARM, REQUEST_STOP_ALARM))
        if (fullScreen && SystemAccess.canUseFullScreen(context)) builder.setFullScreenIntent(screen, true)
        return builder.build()
    }

    /**
     * For a rule that fired while Android did not let the app start its service from the background.
     * The full-screen intent (or a tap) opens the alarm screen, which may start the service and ring.
     */
    fun postAlarmFallback(context: Context, request: AlarmRequest) {
        if (!SystemAccess.canPostNotifications(context)) return
        createChannels(context)
        val notification = alarm(context, request, silent = false, fullScreen = true, startRingFromScreen = true)
        context.getSystemService(NotificationManager::class.java)?.notify(ID_ALARM, notification)
    }

    /** Something the user should know while the app is in the background. Tapping opens the app. */
    fun postNotice(context: Context, title: String, text: String) {
        if (!SystemAccess.canPostNotifications(context)) return
        createChannels(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_NOTICES)
            .setSmallIcon(R.drawable.ic_stat_notifwatch)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openApp(context))
            .build()
        context.getSystemService(NotificationManager::class.java)?.notify(ID_NOTICE, notification)
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_OPEN_APP,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun serviceIntent(context: Context, action: String, requestCode: Int): PendingIntent = PendingIntent.getService(
        context,
        requestCode,
        Intent(context, AlarmService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}
