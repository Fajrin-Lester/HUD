package com.droidperf

import android.app.Application
import com.droidperf.ui.CrashActivity
import java.io.File
import android.util.Log
import android.os.Build
import android.content.Intent
import com.droidperf.di.ServiceLocator
import com.droidperf.system.shell.RootShell
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class DroidPerfApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // The ":crash" process only shows the error screen; it must not start any monitoring.
        if (isCrashProcess()) return
        installCrashReporter()
        ServiceLocator.init(this)
        runCatching {
            Shell.setDefaultBuilder(
                Shell.Builder.create()
                    .setFlags(Shell.FLAG_REDIRECT_STDERR)
                    .setTimeout(10)
            )
        }
        runCatching { ServiceLocator.shizuku.bindIfPermitted() }
        if (RootShell.hasSuBinary()) {
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { ServiceLocator.metrics.rootShell().isAvailable() }
            }
        }
    }

    private fun isCrashProcess(): Boolean {
        val name = if (Build.VERSION.SDK_INT >= 28) Application.getProcessName()
        else runCatching { File("/proc/self/cmdline").readText().trim('\u0000') }.getOrDefault("")
        return name.endsWith(":crash")
    }

    /**
     * Any uncaught exception opens a readable error screen (own process) with the stack trace
     * instead of leaving a black screen / silent close. The default handler still runs afterwards.
     */
    private fun installCrashReporter() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val trace = ("Thread: ${thread.name}\n" +
                    "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) " +
                    "${Build.MANUFACTURER} ${Build.MODEL}\n\n" +
                    Log.getStackTraceString(throwable)).take(16_000)
                runCatching { File(filesDir, "last_crash.txt").writeText(trace) }
                startActivity(
                    Intent(this, CrashActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        .putExtra(CrashActivity.EXTRA_TRACE, trace)
                )
            }
            previous?.uncaughtException(thread, throwable)
        }
    }
}
