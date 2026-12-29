package com.sabour.np330print

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.Deflater

/** يكتب ملف PCLm بنفس بنية ملف ويندوز (test.prn) الذي يطبع على M102a */
object PclmEncoder {

    private const val DPI = 600
    private const val PAGE_W = 5100   // Letter 8.5in
    private const val PAGE_H = 6600   // Letter 11in
    private const val STRIP = 128
    private const val MARK = "%============= PCLm: "

    fun writeBitmapsAsPclm(bitmaps: List<Bitmap>, dpi: Int, out: OutputStream) {
        val pdf = ByteArrayOutputStream()
        val offsets = sortedMapOf<Int, Int>()

        fun text(s: String) = pdf.write(s.toByteArray(Charsets.US_ASCII))
        fun begin(num: Int) {
            offsets[num] = pdf.size()
            text("$num 0 obj\n")
        }
        fun stream(num: Int, dict: String, data: ByteArray) {
            begin(num)
            text("<<\n$dict>>\nstream\n")
            pdf.write(data)
        }

        text(jobTicket())

        val stripCount = (PAGE_H + STRIP - 1) / STRIP
        val pageNums = mutableListOf<Int>()
        var next = 3 // 1 = Catalog و 2 = Pages ويُكتبان في آخر الملف

        for (bitmap in bitmaps) {
            val pageNum = next++
            val contentNum = next++
            val firstImage = next
            next += stripCount * 2 // لكل شريحة: صورة + object تحويل
            pageNums.add(pageNum)

            text("${MARK}FileBody: Object $pageNum - page object\n")
            begin(pageNum)
            text("<<\n/Type /Page\n/Parent 2 0 R\n/Resources <<\n/XObject <<\n")
            for (s in 0 until stripCount) text("/Image$s ${firstImage + s * 2} 0 R\n")
            text(">>\n>>\n/MediaBox [ 0 0 612 792 ]\n/Contents [ $contentNum 0 R ]\n>>\nendobj\n")

            val matrixNote = "%Image Transformation Matrix: width, skewX, skewY, height, xAnchor, yAnchor\n"
            val content = StringBuilder("0.120000 0 0 0.120000 0 0 cm\n")
            for (s in 0 until stripCount) {
                val h = minOf(STRIP, PAGE_H - s * STRIP)
                val y = PAGE_H - s * STRIP - h
                content.append("/P <</MCID 0>> BDC q\n").append(matrixNote)
                    .append("$PAGE_W 0 0 $h 0 $y cm\n/Image$s Do Q\n")
            }
            val contentBytes = content.toString().toByteArray(Charsets.US_ASCII)
            text(matrixNote)
            text("${MARK}FileBody: Page Content Stream object\n")
            stream(contentNum, "/Length ${contentBytes.size}\n", contentBytes)
            text("endstream\nendobj\n")

            // تصغير/تكبير المحتوى ليناسب الصفحة مع توسيطه وهامش صغير
            val margin = if (bitmap.width == PAGE_W && bitmap.height == PAGE_H) 0 else 150
            val fit = minOf(
                (PAGE_W - 2 * margin).toFloat() / bitmap.width,
                (PAGE_H - 2 * margin).toFloat() / bitmap.height
            )
            val dx = (PAGE_W - bitmap.width * fit) / 2f
            val dy = (PAGE_H - bitmap.height * fit) / 2f
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)

            for (s in 0 until stripCount) {
                val yStart = s * STRIP
                val h = minOf(STRIP, PAGE_H - yStart)

                // رسم شريحة واحدة في المرة عشان الذاكرة
                val strip = Bitmap.createBitmap(PAGE_W, h, Bitmap.Config.ARGB_8888)
                strip.eraseColor(Color.WHITE)
                val matrix = Matrix()
                matrix.setScale(fit, fit)
                matrix.postTranslate(dx, dy - yStart)
                Canvas(strip).drawBitmap(bitmap, matrix, paint)
                val pixels = IntArray(PAGE_W * h)
                strip.getPixels(pixels, 0, PAGE_W, 0, 0, PAGE_W, h)
                strip.recycle()

                var white = true
                val gray = ByteArray(pixels.size)
                for (i in pixels.indices) {
                    val c = pixels[i]
                    val g = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114 + 500) / 1000
                    if (g != 255) white = false
                    gray[i] = g.toByte()
                }
                val compressed = compressFlate(gray)

                val imageNum = firstImage + s * 2
                text("${MARK}FileBody: Strip Stream: zlib Image \n")
                stream(
                    imageNum,
                    "/Width $PAGE_W\n/ColorSpace /DeviceGray\n/Height $h\n/Filter /FlateDecode\n" +
                        "/Subtype /Image\n/Length ${compressed.size}\n/Type /XObject\n" +
                        "/BitsPerComponent 8\n/Name /${if (white) "WhiteStrip" else "ColorStrip"}\n",
                    compressed
                )
                text("\nendstream\nendobj\n")

                val transform = "q /image Do Q\n".toByteArray(Charsets.US_ASCII)
                text("${MARK}Object - Image Transformation \n")
                stream(imageNum + 1, "/Length ${transform.size}\n", transform)
                text("endstream\nendobj\n")
            }
        }

        text("${MARK}FileBody: Object 1 - Catalog\n")
        begin(1)
        text("<<\n/Type /Catalog\n/Pages 2 0 R\n>>\nendobj\n")
        text("${MARK}FileBody: Object 2 - page tree \n")
        begin(2)
        val kids = pageNums.joinToString("") { "$it 0 R " }
        text("<<\n/Count ${pageNums.size}\n/Kids [ $kids]\n/Type /Pages\n>>\nendobj\n")

        text("${MARK}cross-reference section: object 0, 6 entries\n")
        val xref = pdf.size()
        fun entry(num: Int) = String.format(Locale.US, "%010d 00000 n\n", offsets.getValue(num))
        text("xref\n0 1\n0000000000 65535 f\n3 ${next - 3}\n")
        for (n in 3 until next) text(entry(n))
        text("1 2\n" + entry(1) + entry(2))
        text("${MARK}File Trailer\n")
        text("trailer\n<<\n/Size $next\n/Root 1 0 R\n>>\nstartxref\n$xref\n%%EOF\n")

        out.write(pdf.toByteArray())
        out.flush()
    }

    private fun jobTicket(): String {
        val time = SimpleDateFormat("yyyy-MM-dd,H:mm:ss.0,'+3:0'", Locale.US).format(Date())
        return listOf(
            "%PDF-1.7",
            "%PCLm 1.0",
            "%  genPCLm (Ver: 0.930000)",
            "%============= Job Ticket =============",
            "%  PCLmS-Job-Ticket",
            "%      job-ticket-version: 0.1",
            "%      epcl-version: 1.01",
            "%    JobSection",
            "%      job-id: 3",
            "%      job-start-time: $time",
            "%    MediaHandlingSection",
            "%      media-size-name: na_letter_8.5x11in",
            "%      media-type: auto",
            "%      media-source: tray_1",
            "%      sides: one-sided",
            "%      output-bin: top_output",
            "%    RenderingSection",
            "%      pclm-compression-method: FLATE",
            "%      strip-height: $STRIP",
            "%      print-color-mode: process-monochrome",
            "%      print-rendering-intent: none",
            "%      print-quality: 1",
            "%      printer-resolution: $DPI",
            "%      orientation-requested: portrait",
            "%      copies: 1",
            "%      pclm-raster-back-side: Manual-tumble",
            "%      margins-pre-applied: TRUE",
            "%  PCLmS-Job-Ticket-End"
        ).joinToString("") { it + "\n" }
    }

    private fun compressFlate(data: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        deflater.setInput(data)
        deflater.finish()
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (!deflater.finished()) {
            val count = deflater.deflate(buffer)
            output.write(buffer, 0, count)
        }
        deflater.end()
        return output.toByteArray()
    }
}
