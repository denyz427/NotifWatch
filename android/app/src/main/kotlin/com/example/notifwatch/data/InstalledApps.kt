package com.example.notifwatch.data

import android.content.Context
import android.content.Intent

data class InstalledApp(val packageName: String, val label: String)

/** Apps with a launcher icon, sorted by name. Visible thanks to the manifest's `<queries>` block. */
object InstalledApps {

    /** Slow (asks the package manager for every app's label): call from a background thread. */
    fun launchable(context: Context): List<InstalledApp> {
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcher, 0)
            .asSequence()
            .map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }          // one label lookup per app
            .map { InstalledApp(it.packageName, it.loadLabel(pm).toString()) }
            .sortedBy { it.label.lowercase() }
            .toList()
    }
}
