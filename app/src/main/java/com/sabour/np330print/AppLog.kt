package com.sabour.np330print

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** سجل محفوظ على الموبايل، يتبعت بضغطة من داخل التطبيق */
object AppLog {
    private var installed = false

    private fun file(context: Context) = File(context.filesDir, "freeprint_log.txt")

    @Synchronized
    fun add(context: Context, message: String) {
        try {
            val f = file(context)
            val time = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
            val old = if (f.exists()) f.readText() else ""
            f.writeText((old + "$time  $message\n").takeLast(30000))
        } catch (e: Exception) {
            Log.w("FreePrint", "log failed", e)
        }
    }

    fun read(context: Context): String {
        val body = try { file(context).readText() } catch (e: Exception) { "السجل فاضي" }
        val app = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        } catch (e: Exception) { "?" }
        return "FreePrint $app | Android ${Build.VERSION.RELEASE} | ${Build.MANUFACTURER} ${Build.MODEL}\n" +
            "الطابعة: ${PrinterPrefs.getIp(context)}:${PrinterPrefs.getPort(context)}\n\n$body"
    }

    /** يسجل أي انهيار مفاجئ للتطبيق */
    @Synchronized
    fun install(context: Context) {
        if (installed) return
        installed = true
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            add(appContext, "انهيار: ${Log.getStackTraceString(error).take(3000)}")
            previous?.uncaughtException(thread, error)
        }
    }
}
