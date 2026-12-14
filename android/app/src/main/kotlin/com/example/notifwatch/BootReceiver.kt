package com.example.notifwatch

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Resumes the chosen mode after a phone restart or an app update.
 * Exported because the system sends these broadcasts; any app could send it an Intent too, so the
 * action is checked first and the receiver can only resume the chosen mode, never change it.
 * Android lets these two broadcasts start a foreground service of type specialUse.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED,
            ACTION_QUICKBOOT_POWERON,
            Intent.ACTION_MY_PACKAGE_REPLACED -> context.appGraph.monitor.resumeAfterRestart()
            else -> return
        }
    }

    private companion object {
        /** Sent instead of BOOT_COMPLETED by some phone makers. */
        const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
    }
}
