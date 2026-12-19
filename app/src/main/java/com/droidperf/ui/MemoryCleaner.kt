package com.droidperf.ui

import android.app.ActivityManager
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.provider.Settings
import com.droidperf.di.ServiceLocator
import com.droidperf.domain.valueOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/**
 * "Bersihkan Memori": asks the system to stop the *cached/background* processes of user-installed
 * apps via ActivityManager.killBackgroundProcesses (normal permission, no root, no shell).
 *
 * What makes it safe and honest:
 *  - Never touched: HudDroid itself, the app in front, the launcher, the keyboard, accessibility
 *    services, notification listeners (smartwatch / media controllers), the live wallpaper,
 *    Google Play services, and everything the user put on the whitelist.
 *  - Apps that are already stopped have no process, so they are skipped and not counted.
 *  - The freed amount is the best *measured* gain in available RAM over ~2 s (Android restarts
 *    some services right after a kill, so the number is a net result, never an estimate).
 *
 * Limits that cannot be removed without root: Android only lets an app stop *background*
 * processes of other apps, and the system may legitimately restart some of them.
 */
object MemoryCleaner {

    data class Result(
        /** Apps the system was asked to stop. */
        val targetedApps: Int,
        /** Apps deliberately left alone (whitelist, launcher, keyboard, foreground...). */
        val protectedApps: Int,
        /** Net increase of available RAM that was actually measured. */
        val freedBytes: Long,
        val availableBefore: Long,
        val availableAfter: Long,
    )

    data class AppEntry(val packageName: String, val label: String)

    private val lock = Mutex()

    /** Package prefixes that must never be stopped even though they are "updated system apps". */
    private val NEVER_KILL_PREFIXES = listOf(
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.google.android.webview",
        "com.android.",
        "android",
    )

    private fun available(am: ActivityManager): Long {
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return info.availMem
    }

    /** @return null when a cleaning run is already in progress. */
    suspend fun clean(context: Context): Result? {
        if (!lock.tryLock()) return null
        try {
            return withContext(Dispatchers.Default) { cleanLocked(context.applicationContext) }
        } finally {
            lock.unlock()
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun cleanLocked(context: Context): Result {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val protectedPkgs = protectedPackages(context)

        val apps = runCatching { context.packageManager.getInstalledApplications(0) }
            .getOrDefault(emptyList())

        var targeted = 0
        var protectedCount = 0
        val toKill = ArrayList<String>(apps.size)
        for (app in apps) {
            if (!app.enabled) continue
            // Stopped apps have no running process: nothing to free, nothing to count.
            if (app.flags and ApplicationInfo.FLAG_STOPPED != 0) continue
            val isSystem = app.flags and ApplicationInfo.FLAG_SYSTEM != 0
            val isUpdatedSystem = app.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0
            if (isSystem && !isUpdatedSystem) continue
            val pkg = app.packageName
            if (pkg in protectedPkgs || NEVER_KILL_PREFIXES.any { pkg.startsWith(it) }) {
                protectedCount++
                continue
            }
            toKill += pkg
        }

        val before = available(am)
        for ((i, pkg) in toKill.withIndex()) {
            val ok = runCatching { am.killBackgroundProcesses(pkg) }.isSuccess
            if (ok) targeted++
            if (i % 25 == 24) yield()
        }

        // Memory is returned asynchronously by the kernel. Poll for up to ~2 s and keep the best
        // reading, stopping early once it has been stable for three polls.
        var best = before
        var stable = 0
        for (poll in 0 until 8) {
            delay(250)
            val now = available(am)
            if (now > best) { best = now; stable = 0 } else stable++
            if (poll >= 3 && stable >= 3) break
        }
        val freed = (best - before).coerceAtLeast(0L)
        return Result(targeted, protectedCount, freed, before, best)
    }

    /** Everything that must keep running for the phone to behave normally. */
    private fun protectedPackages(context: Context): Set<String> {
        val out = HashSet<String>()
        out += context.packageName
        out += ServiceLocator.settings.cleanWhitelist()

        // The app currently in front (the game being measured), if the overlay knows it.
        ServiceLocator.metrics.snapshot.value.foregroundPackage.valueOrNull()?.let { out += it }

        runCatching {
            // Launcher(s)
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            context.packageManager.queryIntentActivities(home, 0)
                .forEach { out += it.activityInfo.packageName }
        }
        val cr = context.contentResolver
        runCatching {
            // Current keyboard
            Settings.Secure.getString(cr, Settings.Secure.DEFAULT_INPUT_METHOD)
                ?.let { ComponentName.unflattenFromString(it)?.packageName }
                ?.let { out += it }
        }
        runCatching {
            // Enabled accessibility services
            Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                ?.split(':')
                ?.mapNotNull { ComponentName.unflattenFromString(it)?.packageName }
                ?.let { out += it }
        }
        runCatching {
            // Notification listeners: smartwatch companions, media-notification controllers
            Settings.Secure.getString(cr, "enabled_notification_listeners")
                ?.split(':')
                ?.mapNotNull { ComponentName.unflattenFromString(it)?.packageName }
                ?.let { out += it }
        }
        runCatching {
            // Live wallpaper
            WallpaperManager.getInstance(context).wallpaperInfo?.packageName?.let { out += it }
        }
        return out
    }

    /** User-facing apps (those with a launcher icon) for the whitelist picker. */
    @Suppress("DEPRECATION")
    suspend fun listUserApps(context: Context): List<AppEntry> = withContext(Dispatchers.Default) {
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = runCatching { pm.queryIntentActivities(launcher, 0) }.getOrDefault(emptyList())
        val seen = HashSet<String>()
        val out = ArrayList<AppEntry>(resolved.size)
        for (ri in resolved) {
            val pkg = ri.activityInfo.packageName
            if (pkg == context.packageName || !seen.add(pkg)) continue
            val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
            out += AppEntry(pkg, label)
        }
        out.sortedBy { it.label.lowercase() }
    }
}
