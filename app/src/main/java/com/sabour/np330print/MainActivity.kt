package com.sabour.np330print

import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val etIp = findViewById<TextInputEditText>(R.id.etIp)
        val etPort = findViewById<TextInputEditText>(R.id.etPort)
        val etName = findViewById<TextInputEditText>(R.id.etName)
        val btnSave = findViewById<Button>(R.id.btnSave)
        val btnTest = findViewById<Button>(R.id.btnTest)
        val tvStatus = findViewById<TextView>(R.id.tvStatus)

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
    }
}
