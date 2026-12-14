package com.example.notifwatch.system

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.notification.NotificationListenerService
import com.example.notifwatch.NotifListener

/**
 * Binds or unbinds NotifWatch's notification listener while notification access stays granted.
 * Android keeps an approved listener bound and binds it again after a force stop. An unbound
 * ("snoozed") listener is not bound again until the app asks with [rebind] or the phone restarts.
 * OFF therefore calls [unbind]; at the next phone restart the listener connects once, sees OFF and
 * unbinds itself again.
 */
object ListenerBinding {

    fun rebind(context: Context) {
        // Fails quietly when notification access is not granted; the screen shows that separately.
        runCatching {
            NotificationListenerService.requestRebind(ComponentName(context, NotifListener::class.java))
        }
    }

    fun unbind(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // Android 14+: works even when the listener is not connected in this process.
            runCatching {
                NotificationListenerService.requestUnbind(ComponentName(context, NotifListener::class.java))
            }
        } else {
            NotifListener.connected?.unbindSelf()
        }
    }
}
