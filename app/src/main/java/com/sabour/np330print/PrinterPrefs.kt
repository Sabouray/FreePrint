package com.sabour.np330print

import android.content.Context

object PrinterPrefs {
    private const val PREF_NAME = "np330_prefs"
    private const val KEY_IP = "printer_ip"
    private const val KEY_PORT = "printer_port"
    private const val KEY_NAME = "printer_name"

    fun getIp(context: Context): String =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_IP, "192.168.3.13") ?: "192.168.3.13"

    fun getPort(context: Context): Int =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_PORT, 9100)

    fun getName(context: Context): String =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_NAME, "HP LaserJet M102a (NP330)") ?: "HP LaserJet M102a (NP330)"

    fun save(context: Context, ip: String, port: Int, name: String) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_IP, ip.trim())
            .putInt(KEY_PORT, port)
            .putString(KEY_NAME, name.trim().ifEmpty { "HP LaserJet M102a (NP330)" })
            .apply()
    }
}
