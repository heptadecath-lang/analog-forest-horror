package dev.analogforest

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import kotlin.system.exitProcess

/**
 * Writes any uncaught exception (UI or GL thread) to files/crash.txt; the next launch shows it
 * on screen with a copy button, so a crash can be reported without adb (issue #5).
 */
object CrashLog {
    private fun file(ctx: Context) = File(ctx.filesDir, "crash.txt")

    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                val info = app.packageManager.getPackageInfo(app.packageName, 0)
                file(app).writeText(
                    "analog-forest ${info.versionName} | Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) | " +
                        "${Build.MANUFACTURER} ${Build.MODEL}\nthread: ${t.name}\n\n$sw"
                )
            } catch (_: Throwable) {}
            if (prev != null) prev.uncaughtException(t, e) else exitProcess(2)
        }
    }

    /** If the previous run crashed, shows the report and returns true (caller should not start the game). */
    fun showIfAny(a: Activity, onContinue: () -> Unit): Boolean {
        val f = file(a)
        if (!f.exists()) return false
        val text = f.readText()
        f.delete()
        val tv = TextView(a).apply {
            setText(text); setTextColor(Color.rgb(220, 220, 220)); textSize = 11f
            typeface = Typeface.MONOSPACE; setTextIsSelectable(true); setPadding(24, 24, 24, 24)
        }
        val copy = Button(a).apply {
            setText("Скопировать отчёт")
            setOnClickListener {
                (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("crash", text))
                setText("Скопировано")
            }
        }
        val go = Button(a).apply { setText("Запустить снова"); setOnClickListener { onContinue() } }
        val col = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK)
            addView(TextView(a).apply {
                setText("Прошлый запуск завершился сбоем"); setTextColor(Color.WHITE); textSize = 16f; setPadding(24, 24, 24, 8)
            })
            addView(LinearLayout(a).apply { addView(copy); addView(go) })
            addView(ScrollView(a).apply { addView(tv) })
        }
        a.setContentView(col)
        return true
    }
}
