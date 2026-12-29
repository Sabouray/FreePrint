package com.sabour.np330print

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/** تحديث التطبيق من آخر Release على GitHub */
object Updater {
    private const val REPO = "https://github.com/Sabouray/FreePrint"
    private var downloading = false

    fun check(activity: AppCompatActivity, silent: Boolean, log: (String) -> Unit) {
        activity.lifecycleScope.launch {
            try {
                val latest = withContext(Dispatchers.IO) { latestBuild() }
                val current = activity.packageManager
                    .getPackageInfo(activity.packageName, 0)
                    .versionName?.substringAfterLast('.')?.toIntOrNull() ?: 0

                if (latest <= current) {
                    if (!silent) log("التطبيق محدث (1.0.$current).")
                } else if (!activity.isFinishing) {
                    AlertDialog.Builder(activity)
                        .setTitle("فيه تحديث جديد")
                        .setMessage("النسخة 1.0.$latest متاحة، وعندك 1.0.$current.")
                        .setPositiveButton("تحديث") { _, _ -> download(activity, latest, log) }
                        .setNegativeButton("بعدين", null)
                        .show()
                }
            } catch (e: Exception) {
                if (!silent) log("تعذر البحث عن تحديث: ${e.message}")
            }
        }
    }

    // صفحة latest بتحول على رقم آخر نسخة، من غير حدود الـ API
    private fun latestBuild(): Int {
        val connection = URL("$REPO/releases/latest").openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8000
            connection.readTimeout = 8000
            val location = connection.getHeaderField("Location")
            return location?.substringAfterLast("/v1.0.", "")?.toIntOrNull()
                ?: throw IllegalStateException("مفيش رد صحيح من GitHub")
        } finally {
            connection.disconnect()
        }
    }

    private fun download(activity: AppCompatActivity, build: Int, log: (String) -> Unit) {
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            log("فعّل \"السماح من هذا المصدر\"، وارجع اضغط (تحديث التطبيق) تاني.")
            activity.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${activity.packageName}")
                )
            )
            return
        }
        if (downloading) return
        downloading = true

        activity.lifecycleScope.launch {
            try {
                val manager = activity.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                val name = "FreePrint-v1.0.$build.apk"
                val request = DownloadManager.Request(Uri.parse("$REPO/releases/download/v1.0.$build/$name"))
                    .setTitle(name)
                    .setMimeType("application/vnd.android.package-archive")
                    .setDestinationInExternalFilesDir(activity, Environment.DIRECTORY_DOWNLOADS, name)
                val id = manager.enqueue(request)
                log("جاري تنزيل التحديث، خليك في التطبيق...")

                var status = 0
                var seconds = 0
                while (status != DownloadManager.STATUS_SUCCESSFUL &&
                    status != DownloadManager.STATUS_FAILED && seconds < 180
                ) {
                    delay(1000)
                    seconds++
                    manager.query(DownloadManager.Query().setFilterById(id)).use { c ->
                        status = if (c.moveToFirst()) {
                            c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                        } else DownloadManager.STATUS_FAILED
                    }
                }

                val apk = if (status == DownloadManager.STATUS_SUCCESSFUL) {
                    manager.getUriForDownloadedFile(id)
                } else null
                if (apk == null) {
                    manager.remove(id)
                    log("فشل تنزيل التحديث. راجع النت وجرب تاني.")
                } else {
                    activity.startActivity(
                        Intent(Intent.ACTION_VIEW)
                            .setDataAndType(apk, "application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    )
                }
            } catch (e: Exception) {
                log("خطأ في التحديث: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                downloading = false
            }
        }
    }
}
