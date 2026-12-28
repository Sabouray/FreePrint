package com.sabour.np330print

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

object RawTcpSender {
    suspend fun testConnection(ip: String, port: Int): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(ip, port), 3000)
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun sendData(ip: String, port: Int, writer: (OutputStream) -> Unit): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(ip, port), 5000)
                    socket.soTimeout = 15000
                    socket.getOutputStream().use { out ->
                        writer(out)
                        out.flush()
                    }
                }
                Result.success(Unit)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
}
