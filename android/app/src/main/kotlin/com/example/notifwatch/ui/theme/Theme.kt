package com.example.notifwatch.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Status colours, used the same way on every screen: green = monitoring or OK, amber = recording or
 * attention, red = off, missing or failed, grey = idle. White text on each meets 4.5:1 contrast.
 */
object StatusColors {
    val Monitoring = Color(0xFF2E7D32)
    val Recording = Color(0xFFB45309)
    val Problem = Color(0xFFC62828)
    val Idle = Color(0xFF616161)
}

@Composable
fun NotifWatchTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkTheme) darkColorScheme() else lightColorScheme(),
        content = content,
    )
}
