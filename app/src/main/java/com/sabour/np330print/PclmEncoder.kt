package com.sabour.np330print

import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.Deflater

object PclmEncoder {

    fun writeBitmapsAsPclm(bitmaps: List<Bitmap>, dpi: Int, out: OutputStream) {
        val objects = mutableListOf<ByteArray>()
        val pageObjNums = mutableListOf<Int>()

        // Object 1: Catalog
        objects.add(ByteArray(0))
        // Object 2: Pages
        objects.add(ByteArray(0))

        val stripHeight = 128
        val scale = 72.0 / dpi

        for (bitmap in bitmaps) {
            val width = bitmap.width
            val height = bitmap.height
            val widthPt = Math.round(width * scale).toInt()
            val heightPt = Math.round(height * scale).toInt()

            val stripCount = (height + stripHeight - 1) / stripHeight
            val imageObjNums = mutableListOf<Int>()
            val contentBuilder = StringBuilder()

            // نفس الـ transformation matrix بتاع ويندوز (72 / dpi)
            contentBuilder.append(String.format(Locale.US, "%.6f 0 0 %.6f 0 0 cm\n", scale, scale))

            for (s in 0 until stripCount) {
                val yStart = s * stripHeight
                val h = minOf(stripHeight, height - yStart)

                val pixels = IntArray(width * h)
                bitmap.getPixels(pixels, 0, width, 0, yStart, width, h)
                val grayBytes = ByteArray(width * h)
                for (i in pixels.indices) {
                    val c = pixels[i]
                    val gray = (Color.red(c) * 0.299 + Color.green(c) * 0.587 + Color.blue(c) * 0.114).toInt()
                    grayBytes[i] = gray.coerceIn(0, 255).toByte()
                }

                val compressed = compressFlate(grayBytes)

                val imgObjNum = objects.size + 1
                imageObjNums.add(imgObjNum)

                val imgHeader = buildString {
                    append("<<\n")
                    append("/Width $width\n")
                    append("/ColorSpace /DeviceGray\n")
                    append("/Height $h\n")
                    append("/Filter /FlateDecode\n")
                    append("/Subtype /Image\n")
                    append("/Length ${compressed.size}\n")
                    append("/Type /XObject\n")
                    append("/BitsPerComponent 8\n")
                    append(">>\nstream\n")
                }.toByteArray(Charsets.US_ASCII)

                val imgStream = ByteArrayOutputStream()
                imgStream.write(imgHeader)
                imgStream.write(compressed)
                imgStream.write("\nendstream".toByteArray(Charsets.US_ASCII))
                objects.add(imgStream.toByteArray())

                val yAnchor = height - yStart - h
                contentBuilder.append("/P <</MCID 0>> BDC q\n")
                contentBuilder.append("$width 0 0 $h 0 $yAnchor cm\n")
                contentBuilder.append("/Image$s Do Q\n")
            }

            val contentBytes = contentBuilder.toString().toByteArray(Charsets.US_ASCII)
            val contentObjNum = objects.size + 1
            val contentStream = ByteArrayOutputStream()
            contentStream.write("<<\n/Length ${contentBytes.size}\n>>\nstream\n".toByteArray(Charsets.US_ASCII))
            contentStream.write(contentBytes)
            contentStream.write("\nendstream".toByteArray(Charsets.US_ASCII))
            objects.add(contentStream.toByteArray())

            val xObjDict = buildString {
                for (idx in imageObjNums.indices) {
                    append("/Image$idx ${imageObjNums[idx]} 0 R\n")
                }
            }
            val pageObjNum = objects.size + 1
            pageObjNums.add(pageObjNum)

            val pageDict = buildString {
                append("<<\n")
                append("/Type /Page\n")
                append("/Parent 2 0 R\n")
                append("/Resources <<\n/XObject <<\n$xObjDict>>\n>>\n")
                append("/MediaBox [0 0 $widthPt $heightPt]\n")
                append("/Contents $contentObjNum 0 R\n")
                append(">>")
            }.toByteArray(Charsets.US_ASCII)
            objects.add(pageDict)
        }

        objects[0] = "<<\n/Type /Catalog\n/Pages 2 0 R\n>>".toByteArray(Charsets.US_ASCII)
        val kids = pageObjNums.joinToString(" ") { "$it 0 R" }
        objects[1] = "<<\n/Type /Pages\n/Kids [ $kids ]\n/Count ${pageObjNums.size}\n>>".toByteArray(Charsets.US_ASCII)

        val timeStr = SimpleDateFormat("yyyy-MM-dd,H:mm:ss.0,'+3:0'", Locale.US).format(Date())
        val jobTicket = buildString {
            append("%PDF-1.7\n")
            append("%PCLm 1.0\n")
            append("%  genPCLm (Ver: 0.930000)\n")
            append("%============= Job Ticket =============\n")
            append("%  PCLmS-Job-Ticket\n")
            append("%      job-ticket-version: 0.1\n")
            append("%      epcl-version: 1.01\n")
            append("%    JobSection\n")
            append("%      job-id: 1\n")
            append("%      job-start-time: $timeStr\n")
            append("%    MediaHandlingSection\n")
            append("%      media-size-name: iso_a4_210x297mm\n")
            append("%      media-type: auto\n")
            append("%      media-source: tray_1\n")
            append("%      sides: one-sided\n")
            append("%      output-bin: top_output\n")
            append("%    RenderingSection\n")
            append("%      pclm-compression-method: FLATE\n")
            append("%      strip-height: $stripHeight\n")
            append("%      print-color-mode: process-monochrome\n")
            append("%      print-rendering-intent: none\n")
            append("%      print-quality: 1\n")
            append("%      printer-resolution: $dpi\n")
            append("%      orientation-requested: portrait\n")
            append("%      copies: 1\n")
            append("%      pclm-raster-back-side: Manual-tumble\n")
            append("%      margins-pre-applied: TRUE\n")
            append("%  PCLmS-Job-Ticket-End\n")
        }

        val pdfOut = ByteArrayOutputStream()
        pdfOut.write(jobTicket.toByteArray(Charsets.US_ASCII))

        val offsets = IntArray(objects.size + 1)
        for (i in objects.indices) {
            offsets[i + 1] = pdfOut.size()
            pdfOut.write("${i + 1} 0 obj\n".toByteArray(Charsets.US_ASCII))
            pdfOut.write(objects[i])
            pdfOut.write("\nendobj\n".toByteArray(Charsets.US_ASCII))
        }

        val xrefOffset = pdfOut.size()
        pdfOut.write("xref\n0 ${objects.size + 1}\n".toByteArray(Charsets.US_ASCII))
        pdfOut.write("0000000000 65535 f \n".toByteArray(Charsets.US_ASCII))
        for (i in 1..objects.size) {
            pdfOut.write(String.format(Locale.US, "%010d 00000 n \n", offsets[i]).toByteArray(Charsets.US_ASCII))
        }

        pdfOut.write("trailer\n<<\n/Size ${objects.size + 1}\n/Root 1 0 R\n>>\n".toByteArray(Charsets.US_ASCII))
        pdfOut.write("startxref\n$xrefOffset\n%%EOF\n".toByteArray(Charsets.US_ASCII))

        out.write(pdfOut.toByteArray())
        out.flush()
    }

    private fun compressFlate(data: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        deflater.setInput(data)
        deflater.finish()
        val output = ByteArrayOutputStream(data.size)
        val buffer = ByteArray(8192)
        while (!deflater.finished()) {
            val count = deflater.deflate(buffer)
            output.write(buffer, 0, count)
        }
        deflater.end()
        return output.toByteArray()
    }
}
