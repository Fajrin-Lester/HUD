package com.droidperf.ui

import android.app.Activity
import android.os.Bundle

/**
 * Shown by the uncaught-exception handler. Runs in its own ":crash" process so it works even when
 * the main process is dying or its startup is what crashed.
 */
class CrashActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val trace = intent?.getStringExtra(EXTRA_TRACE) ?: "(tidak ada detail error)"
        setContentView(CrashUi.build(this, "HudDroid berhenti karena error", trace))
    }

    companion object {
        const val EXTRA_TRACE = "trace"
    }
}
