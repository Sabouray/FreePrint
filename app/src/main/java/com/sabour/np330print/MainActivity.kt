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
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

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

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return

        val mimeType = intent.type.orEmpty()
        @Suppress("DEPRECATION")
        val uri: Uri? = intent.getParcelableExtra(Intent.EXTRA_STREAM)

        if (uri != null) {
            when {
                mimeType.startsWith("image/") -> printImageUri(uri)
                mimeType == "application/pdf" || uri.toString().lowercase().endsWith(".pdf") -> printPdfUri(uri)
                else -> {
                    // محاولة قراءته كـ PDF أو صورة تلقائياً
                    if (mimeType.contains("pdf")) printPdfUri(uri) else printImageUri(uri)
                }
            }
        } else if (mimeType == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            if (sharedText.isNotEmpty()) {
                tvStatus.text = "تم استلام نص/رابط:\n$sharedText\n\n(للطباعة من كروم: القائمة ← Share ← Print)"
            }
        }
    }

    private fun printImageUri(uri: Uri) {
        val ip = PrinterPrefs.getIp(this)
        val port = PrinterPrefs.getPort(this)
        tvStatus.text = "جاري تحضير الصورة للطباعة..."

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val original = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                if (original == null) {
                    withContext(Dispatchers.Main) { tvStatus.text = "تعذر قراءة الصورة." }
                    return@launch
                }

                val targetWidth = 1240
                val targetHeight = (original.height * (targetWidth.toFloat() / original.width)).toInt()
                val scaled = Bitmap.createScaledBitmap(original, targetWidth, targetHeight, true)
                if (scaled != original) original.recycle()

                withContext(Dispatchers.Main) { tvStatus.text = "جاري الإرسال إلى $ip:$port ..." }

                val result = RawTcpSender.sendData(ip, port) { rawOut ->
                    val out = BufferedOutputStream(rawOut, 65536)
                    out.write("\u001B%-12345X@PJL JOB\r\n@PJL ENTER LANGUAGE=PCL\r\n".toByteArray())
                    writeBitmapAsPclRaster(scaled, out)
                    out.write("\u001B%-12345X@PJL EOJ\r\n\u001B%-12345X".toByteArray())
                    out.flush()
                }
                scaled.recycle()

                withContext(Dispatchers.Main) {
                    tvStatus.text = if (result.isSuccess) {
                        "تم إرسال الصورة للطابعة بنجاح!"
                    } else {
                        "فشل الإرسال: ${result.exceptionOrNull()?.message}"
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    tvStatus.text = "خطأ أثناء طباعة الصورة: ${e.message}"
                }
            }
        }
    }

    private fun printPdfUri(uri: Uri) {
        val ip = PrinterPrefs.getIp(this)
        val port = PrinterPrefs.getPort(this)
        tvStatus.text = "جاري نسخ ملف الـ PDF وتحضيره..."

        lifecycleScope.launch(Dispatchers.IO) {
            val tempFile = File(cacheDir, "shared_${System.currentTimeMillis()}.pdf")
            try {
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tempFile).use { output ->
                        input.copyTo(output)
                    }
                } ?: run {
                    withContext(Dispatchers.Main) { tvStatus.text = "تعذر فتح ملف الـ PDF." }
                    return@launch
                }

                withContext(Dispatchers.Main) { tvStatus.text = "جاري الإرسال إلى $ip:$port ..." }

                val result = RawTcpSender.sendData(ip, port) { rawOut ->
                    val out = BufferedOutputStream(rawOut, 65536)
                    ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                        PdfRenderer(pfd).use { renderer ->
                            out.write("\u001B%-12345X@PJL JOB\r\n@PJL ENTER LANGUAGE=PCL\r\n".toByteArray())
                            for (i in 0 until renderer.pageCount) {
                                renderer.openPage(i).use { page ->
                                    val width = 1240
                                    val height = (page.height * (width.toFloat() / page.width)).toInt()
                                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                                    bitmap.eraseColor(Color.WHITE)
                                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                                    writeBitmapAsPclRaster(bitmap, out)
                                    bitmap.recycle()
                                }
                            }
                            out.write("\u001B%-12345X@PJL EOJ\r\n\u001B%-12345X".toByteArray())
                            out.flush()
                        }
                    }
                }

                withContext(Dispatchers.Main) {
                    tvStatus.text = if (result.isSuccess) {
                        "تم إرسال ملف الـ PDF للطابعة بنجاح!"
                    } else {
                        "فشل الإرسال: ${result.exceptionOrNull()?.message}"
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    tvStatus.text = "خطأ أثناء طباعة الـ PDF: ${e.message}"
                }
            } finally {
                if (tempFile.exists()) tempFile.delete()
            }
        }
    }

    private fun writeBitmapAsPclRaster(bitmap: Bitmap, out: OutputStream) {
        val width = bitmap.width
        val height = bitmap.height
        val rowBytes = (width + 7) / 8
        val pixels = IntArray(width)
        val rowBuffer = ByteArray(rowBytes)

        out.write("\u001BE\u001B*t150R\u001B*r${width}S\u001B*r1A".toByteArray())

        for (y in 0 until height) {
            bitmap.getPixels(pixels, 0, width, 0, y, width, 1)
            rowBuffer.fill(0)
            for (x in 0 until width) {
                val c = pixels[x]
                val gray = (Color.red(c) * 0.299 + Color.green(c) * 0.587 + Color.blue(c) * 0.114)
                if (gray < 128) {
                    rowBuffer[x / 8] = (rowBuffer[x / 8].toInt() or (1 shl (7 - (x % 8)))).toByte()
                }
            }
            out.write("\u001B*b${rowBytes}W".toByteArray())
            out.write(rowBuffer)
        }
        out.write("\u001B*rB\u000C".toByteArray())
    }
}
