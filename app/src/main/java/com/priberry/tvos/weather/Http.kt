package com.priberry.tvos.weather

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * A small HTTPS reader for the two public services the home asks: the weather and the town search.
 * Times out quickly (a TV on bad Wi-Fi shouldn't hang a screen) and never reads more than 2 MB.
 */
class Http(private val timeoutMs: Int = 10_000) {

    @Throws(IOException::class)
    fun getString(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("User-Agent", "PriberryTVOS")
        try {
            val status = conn.responseCode
            if (status !in 200..299) throw IOException("The server answered $status")
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    out.write(chunk, 0, n)
                    if (out.size() > MAX_BYTES) throw IOException("The answer was too large")
                }
                return out.toString("UTF-8")
            }
        } finally {
            conn.disconnect()
        }
    }

    private companion object {
        const val MAX_BYTES = 2 * 1024 * 1024
    }
}
