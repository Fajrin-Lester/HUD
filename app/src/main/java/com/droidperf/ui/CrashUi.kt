package com.droidperf.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Plain-code error screen (no XML, no AppCompat theme, no app resources) so it still renders when
 * the real UI is the thing that failed. Shows the stack trace in selectable text with a Copy button.
 */
object CrashUi {
    fun build(context: Context, title: String, trace: String): View {
        val d = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val match = LinearLayout.LayoutParams.MATCH_PARENT
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF05080D.toInt())
            setPadding(dp(16), dp(44), dp(16), dp(28))
        }
        root.addView(TextView(context).apply {
            text = title
            setTextColor(0xFFFF6B6B.toInt())
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        })
        root.addView(TextView(context).apply {
            text = "Salin teks di bawah ini dan kirimkan agar penyebabnya bisa diperbaiki."
            setTextColor(0xFF9FB0C0.toInt())
            textSize = 12f
            setPadding(0, dp(4), 0, dp(10))
        })
        val scroll = ScrollView(context)
        scroll.addView(TextView(context).apply {
            text = trace
            setTextColor(0xFFD7E3F0.toInt())
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        })
        root.addView(scroll, LinearLayout.LayoutParams(match, 0, 1f))

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }
        row.addView(Button(context).apply {
            text = "Salin"
            setOnClickListener {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("HudDroid error", trace))
                Toast.makeText(context, "Tersalin", Toast.LENGTH_SHORT).show()
            }
        }, LinearLayout.LayoutParams(0, wrap, 1f))
        row.addView(Button(context).apply {
            text = "Tutup"
            setOnClickListener { (context as? Activity)?.finishAffinity() }
        }, LinearLayout.LayoutParams(0, wrap, 1f))
        root.addView(row, LinearLayout.LayoutParams(match, wrap))
        return root
    }
}
