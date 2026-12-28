package com.sabour.np330print

import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.io.OutputStream

object PclmEncoder {

    fun writeBitmapsAsPclm(bitmaps: List<Bitmap>, dpi: Int, out: OutputStream) {
        val objects = mutableListOf<ByteArray>()
        val pageObjNums = mutableListOf<Int>()

        // Object 1: Catalog
        objects.add(ByteArray(0))
        // Object 2: Pages
        objects.add(ByteArray(0))

        for (bitmap in bitmaps) {
            val width = bitmap.width
            val height = bitmap.height
            val widthPt = (width * 72f / dpi).toInt()
            val heightPt = (height * 72f / dpi).toInt()

            val stripHeight = 128
            val stripCount = (height + stripHeight - 1) / stripHeight
            val imageObjNums = mutableListOf<Int>()
            val contentBuilder = StringBuilder()

            for (s in 0 until stripCount) {
                val yStart = s * stripHeight
                val h = minOf(stripHeight, height - yStart)
                val strip = Bitmap.createBitmap(bitmap, 0, yStart, width, h)

                val jpgOut = ByteArrayOutputStream()
                strip.compress(Bitmap.CompressFormat.JPEG, 85, jpgOut)
                strip.recycle()
                val jpgBytes = jpgOut.toByteArray()

                val imgObjNum = objects.size + 1
                imageObjNums.add(imgObjNum)

                val imgHeader = buildString {
                    append("<< /Type /XObject /Subtype /Image ")
                    append("/Width $width /Height $h ")
                    append("/ColorSpace /DeviceRGB /BitsPerComponent 8 ")
                    append("/Filter /DCTDecode /Length ${jpgBytes.size} >>\nstream\n")
                }.toByteArray(Charsets.US_ASCII)

                val imgStream = ByteArrayOutputStream()
                imgStream.write(imgHeader)
                imgStream.write(jpgBytes)
                imgStream.write("\nendstream".toByteArray(Charsets.US_ASCII))
                objects.add(imgStream.toByteArray())

                val yPt = ((height - yStart - h) * 72f / dpi)
                val hPt = (h * 72f / dpi)
                contentBuilder.append("q $widthPt 0 0 $hPt 0 $yPt cm /Im$s Do Q\n")
            }

            val contentBytes = contentBuilder.toString().toByteArray(Charsets.US_ASCII)
            val contentObjNum = objects.size + 1
            val contentStream = ByteArrayOutputStream()
            contentStream.write("<< /Length ${contentBytes.size} >>\nstream\n".toByteArray(Charsets.US_ASCII))
            contentStream.write(contentBytes)
            contentStream.write("\nendstream".toByteArray(Charsets.US_ASCII))
            objects.add(contentStream.toByteArray())

            val xObjDict = imageObjNums.mapIndexed { idx, num -> "/Im$idx $num 0 R" }.joinToString(" ")
            val pageObjNum = objects.size + 1
            pageObjNums.add(pageObjNum)

            val pageDict = buildString {
                append("<< /Type /Page /Parent 2 0 R ")
                append("/MediaBox [0 0 $widthPt $heightPt] ")
                append("/Resources << /XObject << $xObjDict >> >> ")
                append("/Contents $contentObjNum 0 R >>")
            }.toByteArray(Charsets.US_ASCII)
            objects.add(pageDict)
        }

        objects[0] = "<< /Type /Catalog /Pages 2 0 R >>".toByteArray(Charsets.US_ASCII)
        val kids = pageObjNums.joinToString(" ") { "$it 0 R" }
        objects[1] = "<< /Type /Pages /Kids [ $kids ] /Count ${pageObjNums.size} >>".toByteArray(Charsets.US_ASCII)

        // كتابة هيدر PJL + PCLm
        val pjlStart = "\u001B%-12345X@PJL\r\n@PJL JOB NAME=\"FreePrint\"\r\n@PJL ENTER LANGUAGE=PCLm\r\n"
        out.write(pjlStart.toByteArray(Charsets.US_ASCII))

        val pdfOut = ByteArrayOutputStream()
        pdfOut.write("%PDF-1.7\n%PCLm 1.0\n".toByteArray(Charsets.US_ASCII))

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
            pdfOut.write(String.format("%010d 00000 n \n", offsets[i]).toByteArray(Charsets.US_ASCII))
        }

        pdfOut.write("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\n".toByteArray(Charsets.US_ASCII))
        pdfOut.write("startxref\n$xrefOffset\n%%EOF\n".toByteArray(Charsets.US_ASCII))

        out.write(pdfOut.toByteArray())
        out.write("\u001B%-12345X@PJL EOJ\r\n\u001B%-12345X".toByteArray(Charsets.US_ASCII))
        out.flush()
    }
}
