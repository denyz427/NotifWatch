package com.example.notifwatch.alarm

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.net.toUri
import com.example.notifwatch.data.AlarmSettings
import com.example.notifwatch.rules.Rule

/** What to ring. [soundUri] "" uses the default sound; [Rule.SOUND_NONE] vibrates only. */
data class AlarmRequest(
    val ruleName: String,
    val label: String,
    val soundUri: String,
    /** Seconds to ring; 0 uses the default duration from the settings. */
    val ruleSeconds: Int,
)

/**
 * Plays one alarm: looping alarm sound, repeated vibration, maximum alarm volume (restored afterwards)
 * and a wake lock so it keeps going with the screen off.
 * Everything runs on its own looper thread, so preparing a sound file never blocks the main thread.
 * A watchdog every [TICK_MS] restarts sound or vibration the system interrupted (screen off, another
 * app taking audio) and ends the alarm after its time limit. Create with [create], end with [release].
 */
class AlarmPlayer private constructor(
    private val context: Context,
    private val thread: HandlerThread,
    private val onFinished: () -> Unit,
) {
    private val handler = Handler(thread.looper)

    // Confined to [thread].
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var previousVolume = -1
    private var startedAtMs = 0L
    private var limitMs = 0L

    @Volatile var isRinging: Boolean = false
        private set

    /** True when the current alarm is silent (vibration only). */
    @Volatile var isSilent: Boolean = false
        private set

    private val watchdog = object : Runnable {
        override fun run() {
            if (!isRinging) return
            if (limitMs > 0 && System.currentTimeMillis() - startedAtMs >= limitMs) {
                stopNow(notify = true)
                return
            }
            player?.let { p -> if (runCatching { !p.isPlaying }.getOrDefault(false)) runCatching { p.start() } }
            // The vibration pattern lasts exactly one tick, so sending it again each tick joins up
            // seamlessly and recovers within one tick if the system cancelled it.
            vibrator?.let { vibrateOnce(it) }
            handler.postDelayed(this, TICK_MS)
        }
    }

    /** Starts ringing unless an alarm already rings. [onStarted] receives false when nothing could play. */
    fun start(request: AlarmRequest, settings: AlarmSettings, onStarted: (Boolean) -> Unit) {
        handler.post { onStarted(startNow(request, settings)) }
    }

    fun stop() {
        handler.post { stopNow(notify = false) }
    }

    /** Stops any alarm and ends the thread. */
    fun release() {
        handler.post {
            stopNow(notify = false)
            thread.quitSafely()
        }
    }

    private fun startNow(request: AlarmRequest, settings: AlarmSettings): Boolean {
        if (isRinging) return true

        val silent = settings.vibrateOnly || request.soundUri == Rule.SOUND_NONE
        val seconds = if (request.ruleSeconds > 0) request.ruleSeconds else settings.defaultAlarmSeconds
        limitMs = seconds * 1000L

        // The wake lock must outlast the alarm (plus a margin), or the CPU may sleep mid-alarm.
        // Without a limit, 60 minutes is the cap; the watchdog keeps the alarm going until stopped.
        val wakeMs = if (limitMs > 0) limitMs + 60_000L else 60 * 60_000L
        wakeLock = context.getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
            ?.apply { acquire(wakeMs) }

        if (silent) {
            // Vibration is forced on here, or a silent alarm would be neither heard nor felt.
            startVibration()
        } else {
            if (settings.forceMaxVolume) raiseAlarmVolume()
            player = soundCandidates(request.soundUri, settings.defaultSoundUri).firstNotNullOfOrNull(::createPlayer)
            if (settings.vibrate) startVibration()
        }

        if (player == null && vibrator == null) {
            releaseResources()
            return false
        }
        isSilent = silent
        isRinging = true
        startedAtMs = System.currentTimeMillis()
        handler.postDelayed(watchdog, TICK_MS)
        return true
    }

    private fun stopNow(notify: Boolean) {
        val wasRinging = isRinging
        isRinging = false
        handler.removeCallbacks(watchdog)
        releaseResources()
        if (wasRinging && notify) onFinished()
    }

    private fun releaseResources() {
        player?.let { p ->
            runCatching { if (p.isPlaying) p.stop() }
            p.release()
        }
        player = null
        runCatching { vibrator?.cancel() }
        vibrator = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        restoreAlarmVolume()
    }

    /** The rule's sound, then the default sound, then the phone's alarm tone, then its notification tone. */
    private fun soundCandidates(ruleSound: String, defaultSound: String): List<Uri> = buildList {
        ruleSound.ifEmpty { defaultSound }.takeIf { it.isNotEmpty() && it != Rule.SOUND_NONE }
            ?.let { add(it.toUri()) }
        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)?.let { add(it) }
        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)?.let { add(it) }
    }

    /** A looping, started player for [uri], or null when it cannot be played. */
    private fun createPlayer(uri: Uri): MediaPlayer? {
        val mp = MediaPlayer()
        return try {
            // USAGE_ALARM plays on the alarm stream, audible even when the ringer is silent.
            mp.setAudioAttributes(ALARM_AUDIO)
            // Keeps the CPU awake for playback with the screen off (WAKE_LOCK permission).
            mp.setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK)
            mp.setDataSource(context, uri)
            mp.isLooping = true
            mp.prepare()
            mp.start()
            mp
        } catch (e: Exception) {
            mp.release()
            null
        }
    }

    private fun startVibration() {
        val v = defaultVibrator() ?: return
        if (!v.hasVibrator()) return
        if (vibrateOnce(v)) vibrator = v
    }

    /**
     * One finite pattern (5 x 600 ms on / 400 ms off = one watchdog tick), sent again by the watchdog.
     * Finite on purpose: if the app dies, vibration stops by itself instead of running forever.
     */
    private fun vibrateOnce(v: Vibrator): Boolean = runCatching {
        val effect = VibrationEffect.createWaveform(VIBRATION_PATTERN, -1)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION") // The AudioAttributes overload is the only one before Android 13.
            v.vibrate(effect, ALARM_AUDIO)
        }
    }.isSuccess

    private fun defaultVibrator(): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            context.getSystemService(Vibrator::class.java)     // VibratorManager exists from Android 12
        }

    private fun raiseAlarmVolume() {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        runCatching {
            // Remembered so the user's own alarm volume is restored afterwards.
            previousVolume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
            audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        }
    }

    private fun restoreAlarmVolume() {
        if (previousVolume < 0) return
        val audio = context.getSystemService(AudioManager::class.java)
        runCatching { audio?.setStreamVolume(AudioManager.STREAM_ALARM, previousVolume, 0) }
        previousVolume = -1
    }

    companion object {
        private const val TICK_MS = 5_000L
        private const val WAKE_LOCK_TAG = "notifwatch:alarm"
        private val VIBRATION_PATTERN = longArrayOf(0, 600, 400, 600, 400, 600, 400, 600, 400, 600, 400)
        private val ALARM_AUDIO: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        /** [onFinished] runs on the alarm thread when an alarm ends by its time limit. */
        fun create(context: Context, onFinished: () -> Unit): AlarmPlayer {
            val thread = HandlerThread("notifwatch-alarm").apply { start() }
            return AlarmPlayer(context.applicationContext, thread, onFinished)
        }
    }
}
