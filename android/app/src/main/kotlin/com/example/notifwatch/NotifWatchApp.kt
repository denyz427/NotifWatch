package com.example.notifwatch

import android.app.Application

/** Creates the [AppGraph] and, before anything else runs, honours a force stop (see MonitorControl). */
class NotifWatchApp : Application() {

    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        graph.monitor.onProcessStart()
    }
}
