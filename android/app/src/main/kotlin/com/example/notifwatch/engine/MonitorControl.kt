package com.example.notifwatch.engine

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import com.example.notifwatch.AlarmService
import com.example.notifwatch.R
import com.example.notifwatch.alarm.AppNotifications
import com.example.notifwatch.data.AppStateStore
import com.example.notifwatch.data.Mode
import com.example.notifwatch.data.RuntimeStatus
import com.example.notifwatch.data.SettingsRepository
import com.example.notifwatch.system.ListenerBinding

/**
 * Makes every mode change do exactly what it says. MONITOR: listener bound, foreground service running
 * (alarm, MQTT, Telegram). RECORD: listener bound, no service. OFF: no service and the listener
 * unbound, so nothing of the app runs and Android's Force stop stays stopped.
 * It also restores the chosen mode after a phone restart or an app update, restarts the service when
 * Android killed it, and honours a force stop by switching OFF ([onProcessStart]).
 */
class MonitorControl(
    private val context: Context,
    private val settings: SettingsRepository,
    private val state: AppStateStore,
    private val status: RuntimeStatus,
) {
    /** From the screen: the app is visible, so starting the foreground service is always allowed. */
    fun setMode(mode: Mode, recordMinutes: Int = 0) {
        settings.setMode(mode, recordMinutes)
        when (mode) {
            Mode.MONITORING -> {
                ListenerBinding.rebind(context)
                AlarmService.start(context)
            }
            Mode.RECORDING -> {
                AlarmService.stop(context)
                ListenerBinding.rebind(context)
            }
            Mode.OFF -> turnOffEverything()
        }
    }

    /** OFF from anywhere (screen, notification action, recording time up). */
    fun turnOff() {
        settings.setMode(Mode.OFF)
        turnOffEverything()
    }

    /** Ends a timed recording whose time is up. Returns true when it did. */
    fun expireRecordingIfDue(nowMs: Long = System.currentTimeMillis()): Boolean {
        val current = settings.current
        if (current.mode != Mode.RECORDING || current.recordUntilMs <= 0 || nowMs < current.recordUntilMs) return false
        turnOff()
        return true
    }

    /** After a phone restart or an app update (BootReceiver). Both allow starting the service. */
    fun resumeAfterRestart() {
        if (expireRecordingIfDue()) return
        when (settings.current.mode) {
            Mode.OFF -> return
            Mode.RECORDING -> ListenerBinding.rebind(context)
            Mode.MONITORING -> {
                ListenerBinding.rebind(context)
                startServiceFromBackground()
            }
        }
    }

    /** The listener connected, perhaps because Android restarted the process after killing it. */
    fun onListenerConnected() {
        if (settings.current.mode == Mode.MONITORING && !status.isServiceRunning) startServiceFromBackground()
    }

    /**
     * Runs first in every new process. If the previous process ended because the user pressed Force
     * stop (or "Stop" in the active-apps list), the app switches OFF instead of starting again.
     * Android 14+ only: older versions record an app update with the same reason as a force stop, so
     * installing an update would switch monitoring off.
     */
    fun onProcessStart() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val manager = context.getSystemService(ActivityManager::class.java) ?: return
        val lastExit = runCatching { manager.getHistoricalProcessExitReasons(context.packageName, 0, 1) }
            .getOrNull()?.firstOrNull() ?: return
        if (lastExit.timestamp <= state.handledExitTimestamp) return
        state.handledExitTimestamp = lastExit.timestamp
        val stoppedByUser = lastExit.reason == ApplicationExitInfo.REASON_USER_REQUESTED ||
            lastExit.reason == ApplicationExitInfo.REASON_USER_STOPPED
        // The listener connects soon after, sees OFF and unbinds itself.
        if (stoppedByUser && settings.current.mode != Mode.OFF) settings.markStoppedByForceStop()
    }

    private fun turnOffEverything() {
        AlarmService.stop(context)
        ListenerBinding.unbind(context)
        status.clearConnections()
    }

    /**
     * Allowed after a restart or update, or when the battery optimization exemption is granted.
     * Otherwise Android refuses, and a notice tells the user to open the app.
     */
    private fun startServiceFromBackground() {
        if (AlarmService.start(context)) return
        AppNotifications.postNotice(
            context,
            context.getString(R.string.notice_monitoring_stopped_title),
            context.getString(R.string.notice_monitoring_stopped_text),
        )
    }
}
