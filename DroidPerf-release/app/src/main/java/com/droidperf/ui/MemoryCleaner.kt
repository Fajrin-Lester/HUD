package com.droidperf.ui

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ApplicationInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * "Bersihkan Memori": asks the system to stop the background processes of user-installed
 * apps via ActivityManager.killBackgroundProcesses (normal permission, no root required).
 * Foreground apps and this app are never touched, and no shell command is involved.
 */
object MemoryCleaner {

    data class Result(val processedApps: Int, val freedBytes: Long)

    private fun available(am: ActivityManager): Long {
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return info.availMem
    }

    @Suppress("DEPRECATION")
    suspend fun clean(context: Context): Result = withContext(Dispatchers.Default) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val before = available(am)
        var processed = 0
        val apps = runCatching { context.packageManager.getInstalledApplications(0) }
            .getOrDefault(emptyList())
        for (app in apps) {
            if (app.packageName == context.packageName || !app.enabled) continue
            val isSystem = app.flags and ApplicationInfo.FLAG_SYSTEM != 0
            val isUpdatedSystem = app.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0
            if (isSystem && !isUpdatedSystem) continue
            runCatching {
                am.killBackgroundProcesses(app.packageName)
                processed++
            }
        }
        delay(1000)
        val after = available(am)
        Result(processed, (after - before).coerceAtLeast(0L))
    }
}
