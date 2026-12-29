package com.sabour.np330print

import android.content.Intent
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlinx.coroutines.delay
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
        AppLog.install(this)
        // لازم قبل إنشاء أي WebView عشان نرسم صفحة النت كاملة
        WebView.enableSlowWholeDocumentDraw()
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

        addLogButtons()

        // منع تكرار الطباعة عند تدوير الشاشة أو فتح التطبيق من قائمة الأخيرة
        val fromHistory = (intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !fromHistory) handleShareIntent(intent)

        // عند فتح التطبيق العادي بس، مش وقت المشاركة
        if (intent?.action == Intent.ACTION_MAIN) Updater.check(this, silent = true) { appendLog(it) }
    }

    private fun addLogButtons() {
        val card = tvStatus.parent as View
        val root = card.parent as LinearLayout
        fun button(label: String, action: () -> Unit) {
            val b = Button(this)
            b.text = label
            b.setOnClickListener { action() }
            root.addView(b)
        }
        button("إرسال سجل الأخطاء") {
            val send = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, AppLog.read(this))
            startActivity(Intent.createChooser(send, "إرسال السجل"))
        }
        button("تحديث التطبيق") { Updater.check(this, silent = false) { appendLog(it) } }
        button("عرض السجل") { tvStatus.text = AppLog.read(this).takeLast(4000) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    private fun appendLog(msg: String) {
        AppLog.add(this, msg)
        tvStatus.text = "${tvStatus.text}\n$msg"
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return

        val mimeType = intent.type.orEmpty()
        @Suppress("DEPRECATION")
        val uri: Uri? = intent.getParcelableExtra(Intent.EXTRA_STREAM)

        tvStatus.text = "استلام مشاركة ($mimeType)"
        AppLog.add(this, "استلام مشاركة ($mimeType)")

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
            val url = Regex("https?://\\S+").find(sharedText)?.value
            if (url != null) {
                printWebPage(url)
            } else {
                appendLog("النص المشارك مفيهوش رابط صفحة. حوّله PDF الأول.")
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
                val original = decodeImage(uri)
                if (original == null) {
                    withContext(Dispatchers.Main) { appendLog("خطأ: تعذر فك تشفير الصورة.") }
                    return@launch
                }

                val dpi = 300
                val targetWidth = 2480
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
            } catch (e: Throwable) {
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

                val dpi = 300
                val pclmBuffer = ByteArrayOutputStream()
                ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        val count = renderer.pageCount
                        withContext(Dispatchers.Main) { appendLog("عدد الصفحات: $count — جاري التحويل إلى PCLm...") }
                        val pages = PdfPages(renderer, 1)
                        PclmEncoder.writeBitmapsAsPclm(pages, dpi, pclmBuffer)
                        pages.release()
                    }
                }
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
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) {
                    appendLog("خطأ:\n${e.javaClass.simpleName}: ${e.message}")
                }
            } finally {
                if (tempFile.exists()) tempFile.delete()
            }
        }
    }

    private fun decodeImage(uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= 28) {
            val source = ImageDecoder.createSource(contentResolver, uri)
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val longest = maxOf(info.size.width, info.size.height)
                if (longest > 3500) decoder.setTargetSampleSize((longest + 3499) / 3500)
            }
        }
        return contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
    }

    private fun printWebPage(url: String) {
        appendLog("جاري فتح الصفحة: $url")
        val density = resources.displayMetrics.density
        val viewWidth = (800 * density).toInt()
        val web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true

        // الصفحة بتتحمل ورا الشاشة الأساسية
        val content = findViewById<ViewGroup>(android.R.id.content)
        content.addView(web, 0, FrameLayout.LayoutParams(viewWidth, (viewWidth * 1.3f).toInt()))

        var failed = false
        var started = false
        web.webViewClient = object : WebViewClient() {
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    failed = true
                    appendLog("خطأ في فتح الصفحة: ${error.description}")
                }
            }

            override fun onPageFinished(view: WebView, finishedUrl: String) {
                if (started) return
                started = true
                lifecycleScope.launch {
                    try {
                        delay(3000)
                        if (!failed) sendWebPage(web, viewWidth, density)
                    } catch (e: Throwable) {
                        appendLog("خطأ في طباعة الصفحة: ${e.javaClass.simpleName}: ${e.message}")
                    } finally {
                        content.removeView(web)
                        web.destroy()
                    }
                }
            }
        }
        web.loadUrl(url)
    }

    private suspend fun sendWebPage(web: WebView, viewWidth: Int, density: Float) {
        web.measure(
            View.MeasureSpec.makeMeasureSpec(viewWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val total = maxOf(web.measuredHeight, (web.contentHeight * density).toInt())
        if (total <= 0) {
            appendLog("خطأ: الصفحة فاضية.")
            return
        }
        web.layoutParams = FrameLayout.LayoutParams(viewWidth, total)
        delay(1500)

        val width = 1654
        val height = width * 6300 / 4800
        val scale = width.toFloat() / viewWidth
        val pages = mutableListOf<Bitmap>()
        var top = 0f
        while (top < total && pages.size < 10) {
            val page = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
            page.eraseColor(Color.WHITE)
            val canvas = Canvas(page)
            canvas.scale(scale, scale)
            canvas.translate(0f, -top)
            web.draw(canvas)

            var cut = height
            if (top + height / scale < total) {
                cut = blankRow(page)
                val rest = IntArray(width * (height - cut)) { Color.WHITE }
                if (rest.isNotEmpty()) page.setPixels(rest, 0, width, 0, cut, width, height - cut)
            }
            pages.add(page)
            top += cut / scale
        }
        if (top < total) appendLog("الصفحة طويلة: هيتطبع أول 10 ورقات بس.")
        appendLog("جاري طباعة ${pages.size} ورقة...")

        val ip = PrinterPrefs.getIp(this)
        val port = PrinterPrefs.getPort(this)
        val data = withContext(Dispatchers.IO) {
            val buffer = ByteArrayOutputStream()
            PclmEncoder.writeBitmapsAsPclm(pages, 200, buffer)
            buffer
        }
        pages.forEach { it.recycle() }
        val result = RawTcpSender.sendData(ip, port) { out -> data.writeTo(out) }
        if (result.isSuccess) {
            appendLog("تم الإرسال بنجاح (صفحة نت).")
        } else {
            appendLog("فشل الإرسال: ${result.exceptionOrNull()?.message}")
        }
    }

    /** يدور على سطر فاضي في آخر الصفحة عشان القص ميقطعش الكلام */
    private fun blankRow(page: Bitmap): Int {
        val row = IntArray(page.width)
        var y = page.height - 1
        while (y > page.height * 85 / 100) {
            page.getPixels(row, 0, page.width, 0, y, page.width, 1)
            if (row.all { it == row[0] }) return y
            y--
        }
        return page.height
    }
}

/** صفحات الـ PDF تُرسم واحدة واحدة عشان الذاكرة */
class PdfPages(private val renderer: PdfRenderer, copies: Int) : AbstractList<Bitmap>() {
    private var previous: Bitmap? = null
    override val size: Int = renderer.pageCount * copies

    override fun get(index: Int): Bitmap {
        release()
        val bitmap = renderer.openPage(index % renderer.pageCount).use { page ->
            val width = 2480
            val height = (page.height * (width.toFloat() / page.width)).toInt()
            val b = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            b.eraseColor(Color.WHITE)
            page.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
            b
        }
        previous = bitmap
        return bitmap
    }

    fun release() {
        previous?.recycle()
        previous = null
    }
}
