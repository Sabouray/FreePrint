package com.sabour.np330print

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.print.PrintAttributes
import android.print.PrinterCapabilitiesInfo
import android.print.PrinterId
import android.print.PrinterInfo
import android.printservice.PrintJob
import android.printservice.PrintService
import android.printservice.PrinterDiscoverySession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream

class Np330PrintService : PrintService() {

    private val scope = CoroutineScope(Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreatePrinterDiscoverySession(): PrinterDiscoverySession {
        return object : PrinterDiscoverySession() {
            override fun onStartPrinterDiscovery(priorityList: MutableList<PrinterId>) {
                val printerId = generatePrinterId("np330_m102a")
                val capabilities = PrinterCapabilitiesInfo.Builder(printerId)
                    .addMediaSize(PrintAttributes.MediaSize.ISO_A4, true)
                    .addMediaSize(PrintAttributes.MediaSize.NA_LETTER, false)
                    .addResolution(PrintAttributes.Resolution("300dpi", "300 DPI", 300, 300), true)
                    .setColorModes(
                        PrintAttributes.COLOR_MODE_MONOCHROME,
                        PrintAttributes.COLOR_MODE_MONOCHROME
                    )
                    .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                    .build()

                val printer = PrinterInfo.Builder(
                    printerId,
                    PrinterPrefs.getName(this@Np330PrintService),
                    PrinterInfo.STATUS_IDLE
                )
                    .setCapabilities(capabilities)
                    .build()

                addPrinters(listOf(printer))
            }

            override fun onStopPrinterDiscovery() {}
            override fun onValidatePrinters(printerIds: MutableList<PrinterId>) {}
            override fun onStartPrinterStateTracking(printerId: PrinterId) {}
            override fun onStopPrinterStateTracking(printerId: PrinterId) {}
            override fun onDestroy() {}
        }
    }

    override fun onRequestCancelPrintJob(printJob: PrintJob) {
        printJob.cancel()
    }

    override fun onPrintJobQueued(printJob: PrintJob) {
        val document = printJob.document
        val data = document.data ?: run {
            printJob.fail("لا توجد بيانات في ملف الطباعة")
            return
        }

        val ip = PrinterPrefs.getIp(this)
        val port = PrinterPrefs.getPort(this)
        val copies = printJob.info.copies.coerceAtLeast(1)

        printJob.start()

        scope.launch {
            val tempFile = File(cacheDir, "job_${System.currentTimeMillis()}.pdf")
            try {
                FileInputStream(data.fileDescriptor).use { input ->
                    FileOutputStream(tempFile).use { output ->
                        input.copyTo(output)
                    }
                }

                val result = RawTcpSender.sendData(ip, port) { rawOut ->
                    val out = BufferedOutputStream(rawOut, 65536)
                    ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                        PdfRenderer(pfd).use { renderer ->
                            repeat(copies) {
                                out.write("\u001B%-12345X@PJL JOB\r\n@PJL ENTER LANGUAGE=PCL\r\n".toByteArray())
                                for (i in 0 until renderer.pageCount) {
                                    renderer.openPage(i).use { page ->
                                        // 150 DPI مؤقتاً للسرعة في الاختبار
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
                }

                mainHandler.post {
                    if (result.isSuccess) {
                        printJob.complete()
                    } else {
                        printJob.fail("فشل الإرسال: ${result.exceptionOrNull()?.message}")
                    }
                }
            } catch (e: Exception) {
                mainHandler.post {
                    printJob.fail("خطأ: ${e.message}")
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

        // إعداد PCL 3 Raster @ 150 DPI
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
        // إنهاء الصفحة وإخراجها
        out.write("\u001B*rB\u000C".toByteArray())
    }
}
