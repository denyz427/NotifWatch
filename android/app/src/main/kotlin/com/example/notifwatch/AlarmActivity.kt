package com.example.notifwatch

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.lifecycleScope
import com.example.notifwatch.alarm.AlarmRequest
import com.example.notifwatch.ui.alarm.AlarmScreen
import com.example.notifwatch.ui.theme.NotifWatchTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The full-screen alarm shown over the lock screen. Not exported: only the app's own alarm notification
 * opens it. Opened by the fallback notification it also starts the alarm, because a visible screen may
 * start the service when the background could not. Closes itself when the live status says the alarm ended.
 */
class AlarmActivity : ComponentActivity() {

    private val ruleName = mutableStateOf("")
    private val label = mutableStateOf("")
    private var pendingRing: AlarmRequest? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showOverLockScreen()
        enableEdgeToEdge()
        // After a recreation the alarm was already started; do not start it twice.
        read(intent, startRing = savedInstanceState == null)
        setContent {
            NotifWatchTheme {
                AlarmScreen(ruleName.value, label.value, onStop = ::stopAlarm)
            }
        }
        closeWhenAlarmEnds()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        read(intent, startRing = true)
    }

    override fun onResume() {
        super.onResume()
        pendingRing?.let { request ->
            pendingRing = null
            AlarmService.ringFromForeground(this, request)
        }
    }

    private fun read(intent: Intent, startRing: Boolean) {
        ruleName.value = intent.getStringExtra(EXTRA_RULE).orEmpty()
        label.value = intent.getStringExtra(EXTRA_LABEL).orEmpty()
        if (startRing && intent.getBooleanExtra(EXTRA_START_RING, false)) {
            pendingRing = AlarmRequest(
                ruleName = ruleName.value,
                label = label.value,
                soundUri = intent.getStringExtra(EXTRA_SOUND).orEmpty(),
                ruleSeconds = intent.getIntExtra(EXTRA_SECONDS, 0).coerceAtLeast(0),
            )
        }
    }

    /**
     * Finishes when a ringing alarm stops. A screen opened to START an alarm waits until it rang;
     * a screen opened for an alarm that already ended closes at once.
     */
    private fun closeWhenAlarmEnds() {
        val ringing = appGraph.status.live.map { it.alarmRinging }.distinctUntilChanged()
        lifecycleScope.launch {
            var hasRung = false
            ringing.collect { isRinging ->
                if (isRinging) {
                    hasRung = true
                } else if (hasRung || (pendingRing == null && !intent.getBooleanExtra(EXTRA_START_RING, false))) {
                    finish()
                }
            }
        }
    }

    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION") // Android 8.0 only; replaced by the two calls above from 8.1.
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun stopAlarm() {
        AlarmService.stopAlarm(this)
        finish()
    }

    companion object {
        private const val EXTRA_RULE = "rule"
        private const val EXTRA_LABEL = "label"
        private const val EXTRA_SOUND = "sound"
        private const val EXTRA_SECONDS = "seconds"
        private const val EXTRA_START_RING = "start_ring"

        fun intent(context: Context, request: AlarmRequest, startRing: Boolean): Intent =
            Intent(context, AlarmActivity::class.java)
                .putExtra(EXTRA_RULE, request.ruleName)
                .putExtra(EXTRA_LABEL, request.label)
                .putExtra(EXTRA_SOUND, request.soundUri)
                .putExtra(EXTRA_SECONDS, request.ruleSeconds)
                .putExtra(EXTRA_START_RING, startRing)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    }
}
