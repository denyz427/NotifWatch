package com.example.notifwatch.ui.components

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.core.view.HapticFeedbackConstantsCompat
import androidx.core.view.ViewCompat

/**
 * Short touch vibrations, the same kinds Android's own switches and lists use. Played through the
 * View, not Compose's LocalHapticFeedback: in Compose UI 1.10 that one stays silent on phones whose
 * vibrator lacks "premium" effects. The View follows the phone's touch-feedback setting (off = no
 * vibration); AndroidX picks a similar effect on Android versions that lack the newer ones.
 */
class Haptics(private val view: View) {
    fun toggle(on: Boolean) = perform(if (on) HapticFeedbackConstantsCompat.TOGGLE_ON else HapticFeedbackConstantsCompat.TOGGLE_OFF)

    fun longPress() = perform(HapticFeedbackConstantsCompat.LONG_PRESS)

    /** A dragged item moved one place. */
    fun tick() = perform(HapticFeedbackConstantsCompat.SEGMENT_TICK)

    private fun perform(constant: Int) {
        ViewCompat.performHapticFeedback(view, constant)
    }
}

@Composable
fun rememberHaptics(): Haptics {
    val view = LocalView.current
    return remember(view) { Haptics(view) }
}
