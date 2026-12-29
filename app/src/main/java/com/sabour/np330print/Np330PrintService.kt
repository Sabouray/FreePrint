package com.sabour.np330print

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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

class Np330PrintService : PrintService() {

    private val scope = CoroutineScope(Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        AppLog.install(this)
    }

    override fun onConnected() {
        AppLog.add(this, "Print: الخدمة اتوصلت")
    }

    override fun onDisconnected() {
        AppLog.add(this, "Print: الخدمة اتفصلت")
    }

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
        AppLog.add(this, "Print: استلام أمر طباعة")
        val document = printJob.document
        val data = document.data ?: run {
            AppLog.add(this, "Print: لا توجد بيانات")
            printJob.fail("لا توجد بيانات في ملف الطباعة")
            return
        }

        val ip = PrinterPrefs.getIp(this)
        val port = PrinterPrefs.getPort(this)
        val copies = printJob.info.copies.coerceAtLeast(1)

        printJob.start()

        scope.launch {
            val tempFile = File(cacheDir, "job_${System.currentTimeMillis()}.pdf")
            var error: String? = null
            try {
                FileInputStream(data.fileDescriptor).use { input ->
                    FileOutputStream(tempFile).use { output ->
                        input.copyTo(output)
                    }
                }

                // تجهيز ملف PCLm كاملاً قبل فتح الاتصال بالطابعة
                val pclm = ByteArrayOutputStream()
                ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        val pages = PdfPages(renderer, copies)
                        AppLog.add(this@Np330PrintService, "Print: ${pages.size} ورقة")
                        PclmEncoder.writeBitmapsAsPclm(pages, 600, pclm)
                        pages.release()
                    }
                }

                val result = RawTcpSender.sendData(ip, port) { out ->
                    pclm.writeTo(out)
                }
                if (result.isFailure) {
                    error = "فشل الإرسال: ${result.exceptionOrNull()?.message}"
                }
            } catch (e: Throwable) {
                error = "خطأ: ${e.javaClass.simpleName}: ${e.message}"
            } finally {
                if (tempFile.exists()) tempFile.delete()
            }

            mainHandler.post {
                val message = error
                AppLog.add(this@Np330PrintService, message ?: "Print: تم الإرسال بنجاح")
                if (message == null) printJob.complete() else printJob.fail(message)
            }
        }
    }
}
