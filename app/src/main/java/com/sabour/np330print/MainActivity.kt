    private fun printPdfUri(uri: Uri) {
        val ip = PrinterPrefs.getIp(this)
        val port = PrinterPrefs.getPort(this)
        tvStatus.text = "جاري إرسال ملف الـ PDF خام للتجربة..."

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val pdfBytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (pdfBytes == null || pdfBytes.isEmpty()) {
                    withContext(Dispatchers.Main) { tvStatus.text = "تعذر قراءة ملف الـ PDF." }
                    return@launch
                }

                withContext(Dispatchers.Main) { tvStatus.text = "جاري الإرسال المباشر إلى $ip:$port ..." }

                val result = RawTcpSender.sendData(ip, port) { rawOut ->
                    val out = BufferedOutputStream(rawOut, 65536)
                    out.write(pdfBytes)
                    out.flush()
                }

                withContext(Dispatchers.Main) {
                    tvStatus.text = if (result.isSuccess) {
                        "تم إرسال PDF خام (${pdfBytes.size} بايت) بنجاح!"
                    } else {
                        "فشل الإرسال: ${result.exceptionOrNull()?.message}"
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    tvStatus.text = "خطأ: ${e.message}"
                }
            }
        }
    }
