package com.mg4.control.cloudsync

import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.net.URLEncoder

/** Existing DiPlay receiver on the same head unit. Never forward server credentials. */
internal object DiPlayDestination {
    enum class Result { OK, NOT_READY, FAILED }

    fun send(mapUrl: String): Result {
        val conn = URL("http://127.0.0.1:8765/abrp-target").openConnection(Proxy.NO_PROXY) as HttpURLConnection
        return try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 1500
            conn.readTimeout = 15000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            val body = ("url=" + URLEncoder.encode(mapUrl, "UTF-8")).toByteArray()
            conn.setFixedLengthStreamingMode(body.size)
            conn.outputStream.use { it.write(body) }
            if (conn.responseCode == 200 && conn.inputStream.bufferedReader().use { it.readLine() }?.startsWith("OK ") == true) {
                Result.OK
            } else Result.FAILED
        } catch (_: ConnectException) {
            Result.NOT_READY
        } catch (_: IOException) {
            Result.FAILED
        } finally {
            conn.disconnect()
        }
    }
}
