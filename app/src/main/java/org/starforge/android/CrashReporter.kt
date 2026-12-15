package org.starforge.android

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.util.Log
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Captures Java/Kotlin exceptions and, on Android 11+, the OS reason for a
 * previous process death. Launch stage is persisted so native crashes can be
 * narrowed down on the next launch without ADB.
 */
object CrashReporter {
    private const val REPORT_FILE = "starforge_last_crash.txt"
    private const val PREFS = "starforge_launch_diagnostics"
    private const val KEY_LAUNCHING = "launching"
    private const val KEY_LAUNCH_TIME = "launch_started_at"
    private const val KEY_STAGE = "launch_stage"
    private const val MAX_REPORT_CHARS = 12000

    fun install(app: Application) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val report = buildString {
                    appendLine("STARFORGE Java/Kotlin uncaught exception")
                    appendLine("Time: " + timestamp(System.currentTimeMillis()))
                    appendLine(deviceLine())
                    appendLine("Launch stage: " + stage(app))
                    appendLine("Thread: ${thread.name}")
                    appendLine()
                    append(Log.getStackTraceString(error))
                }.take(MAX_REPORT_CHARS)
                File(app.filesDir, REPORT_FILE).writeText(report)
            } catch (_: Throwable) {
                // Never replace or swallow the original process failure.
            }
            if (previous != null) previous.uncaughtException(thread, error)
            else android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    fun markLaunchStarted(context: Context, launchStage: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_LAUNCHING, true)
            .putLong(KEY_LAUNCH_TIME, System.currentTimeMillis())
            .putString(KEY_STAGE, launchStage)
            .commit()
    }

    fun setStage(context: Context, launchStage: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_STAGE, launchStage).commit()
    }

    fun markLaunchFinished(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_LAUNCHING, false).commit()
    }

    fun pendingReport(context: Context): String? {
        val file = File(context.filesDir, REPORT_FILE)
        if (file.isFile) {
            val saved = try { file.readText() } catch (_: Throwable) { null }
            if (!saved.isNullOrBlank()) return saved.take(MAX_REPORT_CHARS)
        }

        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_LAUNCHING, false)) return null

        val launchTime = prefs.getLong(KEY_LAUNCH_TIME, 0L)
        val lastStage = prefs.getString(KEY_STAGE, "unknown") ?: "unknown"
        val osReport = readExitInfo(context, launchTime)
        return buildString {
            appendLine("STARFORGE process stopped before startup completed")
            appendLine("Last startup stage: $lastStage")
            appendLine("Launch started: ${timestamp(launchTime)}")
            appendLine()
            if (osReport != null) append(osReport)
            else appendLine("Android tidak menyediakan catatan alasan keluar yang cocok dengan sesi ini.")
            appendLine()
            appendLine(deviceLine())
        }.take(MAX_REPORT_CHARS)
    }

    fun clearReport(context: Context) {
        try { File(context.filesDir, REPORT_FILE).delete() } catch (_: Throwable) { }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_LAUNCHING, false)
            .remove(KEY_LAUNCH_TIME)
            .remove(KEY_STAGE)
            .commit()
    }

    private fun readExitInfo(context: Context, launchTime: Long): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return "Android < 11: riwayat ApplicationExitInfo tidak tersedia. Laporan exception Java tetap dapat disimpan."
        }
        return try {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val exits = manager.getHistoricalProcessExitReasons(context.packageName, 0, 10)
            val matching = exits.firstOrNull { it.timestamp >= launchTime - 5000L }
                ?: return "Tidak ditemukan catatan process exit yang waktunya cocok dengan peluncuran terakhir."
            val reason = when (matching.reason) {
                ApplicationExitInfo.REASON_CRASH -> "CRASH (Java/Kotlin)"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE (native C/C++/Rust)"
                ApplicationExitInfo.REASON_ANR -> "ANR"
                ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
                ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
                ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
                else -> "OTHER (${matching.reason})"
            }
            buildString {
                appendLine("Android exit reason: $reason")
                appendLine("Timestamp: ${timestamp(matching.timestamp)}")
                appendLine("Status: ${matching.status}")
                appendLine("Description: ${matching.description ?: "-"}")
                appendLine("RSS: ${matching.rss / 1024} KB; PSS: ${matching.pss / 1024} KB")
                appendLine("Process: ${matching.processName}")
                appendLine("Importance: ${matching.importance}")
            }
        } catch (error: Throwable) {
            "Gagal membaca ApplicationExitInfo: ${error.javaClass.simpleName}: ${error.message}"
        }
    }

    private fun timestamp(value: Long): String =
        if (value <= 0L) "unknown"
        else SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(value))

    private fun stage(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_STAGE, "unknown") ?: "unknown"

    private fun deviceLine(): String =
        "Device: " + Build.MANUFACTURER + " " + Build.MODEL + "; Android " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + "); ABI " + Build.SUPPORTED_ABIS.joinToString()

    fun showReportScreen(activity: Activity, report: String, onContinue: () -> Unit) {
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(8, 11, 16))
            setPadding(dp(16), dp(24), dp(16), dp(16))
        }
        root.addView(TextView(activity).apply {
            text = "STARFORGE crash report"
            setTextColor(Color.WHITE)
            textSize = 19f
            typeface = Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(activity).apply {
            text = "Laporan sesi sebelumnya. Salin dan kirim seluruh teks ini agar penyebab force close dapat ditentukan."
            setTextColor(Color.rgb(176, 182, 193))
            textSize = 12f
            setPadding(0, dp(7), 0, dp(10))
        })
        val reportView = TextView(activity).apply {
            text = report
            setTextColor(Color.rgb(220, 224, 232))
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        root.addView(ScrollView(activity).apply { addView(reportView) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val buttons = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(Button(activity).apply {
            text = "SALIN LAPORAN"
            setOnClickListener {
                val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("STARFORGE crash report", report))
                text = "TERSALIN"
            }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        buttons.addView(Button(activity).apply {
            text = "LANJUTKAN"
            setOnClickListener { onContinue() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(buttons)
        activity.setContentView(root)
    }
}
