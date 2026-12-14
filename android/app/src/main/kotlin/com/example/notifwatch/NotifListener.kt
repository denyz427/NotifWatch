package com.example.notifwatch

import android.app.Notification
import android.content.ComponentName
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.example.notifwatch.data.Mode
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Receives every notification posted on the phone (once notification access is granted) and hands
 * it to the RuleEngine. Nothing is stored or sent from here; the engine decides (log in RECORD mode,
 * rules in MONITOR mode).
 * Callbacks run on the main thread: they only filter and hand the work to one background thread,
 * which also owns the de-duplication map. When the app is OFF the listener unbinds itself.
 * Never rename this class: the granted notification access is stored under its name.
 */
class NotifListener : NotificationListenerService() {

    private val graph by lazy { appGraph }
    private lateinit var worker: ExecutorService

    // Confined to [worker]. Bounded: the least recently seen key is dropped beyond MAX_TRACKED.
    private val lastSeen = object : LinkedHashMap<String, Seen>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Seen>?): Boolean = size > MAX_TRACKED
    }
    private val appNames = object : LinkedHashMap<String, String>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > MAX_APP_NAMES
    }

    private class Seen(val contentHash: Int, val atMs: Long)

    override fun onCreate() {
        super.onCreate()
        worker = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "notifwatch-listener").apply { isDaemon = true }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = this
        graph.status.setListenerConnected(true)
        graph.monitor.expireRecordingIfDue()
        if (graph.settings.current.mode == Mode.OFF) {
            unbindSelf()
            return
        }
        graph.monitor.onListenerConnected()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (connected === this) connected = null
        graph.status.setListenerConnected(false)
        // Disconnected although the app is on (for example after an update): ask to be bound again.
        if (graph.settings.current.mode != Mode.OFF) {
            requestRebind(ComponentName(this, NotifListener::class.java))
        }
    }

    override fun onDestroy() {
        if (connected === this) connected = null
        graph.status.setListenerConnected(false)
        worker.shutdown()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val mode = graph.settings.current.mode
        if (mode == Mode.OFF) return
        if (sbn.packageName == packageName) return                      // our own alarm and status
        val notification = sbn.notification ?: return
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        execute { process(sbn, notification) }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        val key = sbn.key
        execute { lastSeen.remove(key) }
    }

    /** Unbinds this listener (OFF). Android binds it again only on request or after a restart. */
    fun unbindSelf() {
        runCatching { requestUnbind() }
    }

    private fun process(sbn: StatusBarNotification, notification: Notification) {
        // Recording time may have run out since the last notification.
        if (graph.monitor.expireRecordingIfDue()) return

        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return

        // Updated notifications (download progress, media players) repeat within milliseconds; the same
        // content after a pause is a new event and may ring again.
        val now = System.currentTimeMillis()
        val hash = 31 * title.hashCode() + text.hashCode()
        val previous = lastSeen[sbn.key]
        if (previous != null && previous.contentHash == hash && now - previous.atMs < REPEAT_WINDOW_MS) return
        lastSeen[sbn.key] = Seen(hash, now)

        graph.engine.onNotification(
            packageName = sbn.packageName,
            appName = appName(sbn.packageName),
            title = title,
            text = text,
            contentHidden = notification.visibility == Notification.VISIBILITY_SECRET,
        )
    }

    private fun appName(packageName: String): String = appNames.getOrPut(packageName) {
        try {
            val info = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            packageName
        }
    }

    private fun execute(task: () -> Unit) {
        try {
            worker.execute(task)
        } catch (e: RejectedExecutionException) {
            // The listener is being destroyed.
        }
    }

    companion object {
        /** The same content again within this time is treated as a repeat by the system and ignored. */
        private const val REPEAT_WINDOW_MS = 2_000L
        private const val MAX_TRACKED = 500
        private const val MAX_APP_NAMES = 64

        /** The connected listener of this process, for unbinding on Android 13 and older. */
        @Volatile var connected: NotifListener? = null
            private set
    }
}
