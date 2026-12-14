package com.example.notifwatch

import android.content.Context
import com.example.notifwatch.data.AppStateStore
import com.example.notifwatch.data.LogStore
import com.example.notifwatch.data.RuntimeStatus
import com.example.notifwatch.data.SecretStore
import com.example.notifwatch.data.SettingsRepository
import com.example.notifwatch.engine.MonitorControl
import com.example.notifwatch.engine.OutboundGuard
import com.example.notifwatch.engine.RuleEngine

/**
 * The app's long-lived objects, created once per process by [NotifWatchApp] and passed to the
 * components that need them (manual dependency injection: small app, no framework).
 */
class AppGraph(context: Context) {
    /** The application context: lives as long as the process, so holding it leaks nothing. */
    val appContext: Context = context.applicationContext

    val settings = SettingsRepository(appContext)
    val secrets = SecretStore(appContext, settings.legacyPrefs)
    val appState = AppStateStore(appContext)
    val log = LogStore(appContext)
    val status = RuntimeStatus()
    val guard = OutboundGuard()
    val engine = RuleEngine(appContext, settings, log, status, guard)
    val monitor = MonitorControl(appContext, settings, appState, status)
}

val Context.appGraph: AppGraph
    get() = (applicationContext as NotifWatchApp).graph
