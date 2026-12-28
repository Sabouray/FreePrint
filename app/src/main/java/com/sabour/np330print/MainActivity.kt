package com.sabour.np330print

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val etIp = findViewById<TextInputEditText>(R.id.etIp)
        val etPort = findViewById<TextInputEditText>(R.id.etPort)
        val etName = findViewById<TextInputEditText>(R.id.etName)
        val btnSave = findViewById<Button>(R.id.btnSave)
        val btnTest = findViewById<Button>(R.id.btnTest)
        tvStatus = findViewById(R.id.tvStatus)

        etIp.setText(PrinterPrefs.getIp(this))
        etPort.setText(PrinterPrefs.getPort(this).toString())
        etName.setText(PrinterPrefs.getName(this))

        btnSave.setOnClickListener {
            val ip = etIp.text?.toString().orEmpty()
            val port = etPort.text?.toString()?.toIntOrNull() ?: 9100
            val name = etName.text?.toString().orEmpty()
            PrinterPrefs.save(this, ip, port, name)
            tvStatus.text = "تم الحفظ بنجاح: $name ($ip:$port)"
        }

        btnTest.setOnClickListener {
            val ip = etIp.text?.toString().orEmpty().trim()
            val port = etPort.text?.toString()?.toIntOrNull() ?: 9100
            tvStatus.text = "جاري فحص الاتصال بـ $ip:$port ..."
            lifecycleScope.launch {
                val res = RawTcpSender.testConnection(ip, port)
                tvStatus.text = if (res.isSuccess) {
                    "الاتصال ناجح! البورت $port مفتوح وجاهز."
                } else {
                    "فشل الاتصال: ${res.exceptionOrNull()?.message}"
                }
            }
        }

        handleShareIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    private fun appendLog(msg: String) {
        tvStatus.text = "${tvStatus.text}\n$msg"
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return

        val mimeType = intent.type.orEmpty()
        @Suppress("DEPRECATION")
        val uri: Uri? = intent.getParcelableExtra(Intent.EXTRA_STREAM)

        tvStatus.text = "استلام مشاركة ($mimeType)"

        if (uri != null) {
            when {
                mimeType.startsWith("image/") -> printImageUri(uri)
                mimeType == "application/pdf" || uri.toString().lowercase().endsWith(".pdf") -> printPdfUri(uri)
                else -> {
                    if (mimeType.contains("pdf")) printPdfUri(uri) else printImageUri(uri)
                }
            }
        } else if (mimeType == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            if (sharedText.isNotEmpty()) {
                tvStatus.text = "تم استلام نص/رابط:\n$sharedText\n\n(للطباعة من كروم: القائمة ← Share ← Print)"
            }
        } else {
            appendLog("خطأ: لم يتم استلام أي ملف أو رابط.")
        }
    }

    private fun printImageUri(uri: Uri) {
        val ip = PrinterPrefs.getIp(this)
        val port = PrinterPrefs.getPort(this)
        appendLog("جاري قراءة الصورة...")

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val original = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                if (original == null) {
                    withContext(Dispatchers.Main) { appendLog("خطأ: تعذر فك تشفير الصورة.") }
                    return@launch
                }

                val dpi = 150
                val targetWidth = 1240
                val targetHeight = (original.height * (targetWidth.toFloat() / original.width)).toInt()
                val scaled = Bitmap.createScaledBitmap(original, targetWidth, targetHeight, true)
                if (scaled != original) original.recycle()

                withContext(Dispatchers.Main) { appendLog("جاري التحويل إلى PCLm (${targetWidth}x${targetHeight})...") }

                val pclmBuffer = ByteArrayOutputStream()
                PclmEncoder.writeBitmapsAsPclm(listOf(scaled), dpi, pclmBuffer)
                scaled.recycle()
                val pclmBytes = pclmBuffer.toByteArray()

                withContext(Dispatchers.Main) { appendLog("الحجم: ${pclmBytes.size / 1024} KB — جاري الإرسال لـ $ip:$port ...") }

                val result = RawTcpSender.sendData(ip, port) { rawOut ->
                    val out = BufferedOutputStream(rawOut, 65536)
                    out.write(pclmBytes)
                    out.flush()
                }

                withContext(Dispatchers.Main) {
                    if (result.isSuccess) {
                        appendLog("تم الإرسال بنجاح (PCLm).")
                    } else {
                        val err = result.exceptionOrNull()
                        appendLog("فشل الإرسال: ${err?.javaClass?.simpleName}: ${err?.message}")
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    appendLog("خطأ غير متوقع:\n${e.javaClass.simpleName}: ${e.message}")
                }
            }
        }
    }

    private fun printPdfUri(uri: Uri) {
        val ip = PrinterPrefs.getIp(this)
        val port = PrinterPrefs.getPort(this)
        appendLog("جاري نسخ ملف الـ PDF...")

        lifecycleScope.launch(Dispatchers.IO) {
            val tempFile = File(cacheDir, "shared_${System.currentTimeMillis()}.pdf")
            try {
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tempFile).use { output ->
                        input.copyTo(output)
                    }
                } ?: run {
                    withContext(Dispatchers.Main) { appendLog("خطأ: تعذر فتح ملف الـ PDF.") }
                    return@launch
                }

                val bitmaps = mutableListOf<Bitmap>()
                val dpi = 150

                ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        val count = renderer.pageCount
                        withContext(Dispatchers.Main) { appendLog("عدد الصفحات: $count — جاري التحويل إلى PCLm...") }

                        for (i in 0 until count) {
                            renderer.openPage(i).use { page ->
                                val width = 1240
                                val height = (page.height * (width.toFloat() / page.width)).toInt()
                                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                                bitmap.eraseColor(Color.WHITE)
                                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                                bitmaps.add(bitmap)
                            }
                        }
                    }
                }

                val pclmBuffer = ByteArrayOutputStream()
                PclmEncoder.writeBitmapsAsPclm(bitmaps, dpi, pclmBuffer)
                bitmaps.forEach { it.recycle() }
                val pclmBytes = pclmBuffer.toByteArray()

                withContext(Dispatchers.Main) { appendLog("الحجم: ${pclmBytes.size / 1024} KB — جاري الإرسال لـ $ip:$port ...") }

                val result = RawTcpSender.sendData(ip, port) { rawOut ->
                    val out = BufferedOutputStream(rawOut, 65536)
                    out.write(pclmBytes)
                    out.flush()
                }

                withContext(Dispatchers.Main) {
                    if (result.isSuccess) {
                        appendLog("تم الإرسال بنجاح (PCLm).")
                    } else {
                        val err = result.exceptionOrNull()
                        appendLog("فشل الإرسال: ${err?.javaClass?.simpleName}: ${err?.message}")
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    appendLog("خطأ:\n${e.javaClass.simpleName}: ${e.message}")
                }
            } finally {
                if (tempFile.exists()) tempFile.delete()
            }
        }
    }
}
