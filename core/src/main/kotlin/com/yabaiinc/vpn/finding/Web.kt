package com.yabaiinc.vpn.finding

import com.yabaiinc.vpn.engine.Bytes
import com.yabaiinc.vpn.engine.Page
import com.yabaiinc.vpn.engine.Tunnel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

/** Fetches pages over the phone's own connection, which is the VPN's once connected. */
object Web {
    private const val LIMIT = 50_000_000
    private val background = CoroutineScope(SupervisorJob() + Tunnel.SOCKETS)

    suspend fun get(
        url: String, headers: Map<String, String> = emptyMap(), data: ByteArray? = null, seconds: Int = 15,
        follow: Boolean = true, enough: ((Bytes) -> Boolean)? = null,
    ): Page {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        // Looking up a name can take half a minute, and cannot be interrupted. So this is not waited
        // for if the caller has given up.
        val work = background.async { fetch(connection, headers, data, seconds, follow, enough) }
        try {
            return work.await()
        } finally {
            if (!work.isCompleted) background.launch { connection.disconnect() }
        }
    }

    private fun fetch(
        connection: HttpURLConnection, headers: Map<String, String>, data: ByteArray?, seconds: Int,
        follow: Boolean, enough: ((Bytes) -> Boolean)?,
    ): Page {
        connection.connectTimeout = seconds * 1000
        connection.readTimeout = seconds * 1000
        connection.instanceFollowRedirects = follow
        connection.useCaches = false
        connection.setRequestProperty("User-Agent", "YABAI-INC-VPN")
        // A connection kept from before would go around the VPN, and show the wrong address.
        connection.setRequestProperty("Connection", "close")
        headers.forEach(connection::setRequestProperty)
        try {
            if (data != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(data.size)
                connection.outputStream.use { it.write(data) }
            }
            val status = connection.responseCode
            if (status < 0) throw IOException("no answer")
            val body = Bytes()
            (if (status < 400) connection.inputStream else connection.errorStream)?.let { stream ->
                val buffer = ByteArray(1 shl 16)
                while (body.size < LIMIT) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    body.add(buffer, count)
                    if (enough != null && enough(body)) break
                }
            }
            val place = if (follow) connection.url.toString() else connection.getHeaderField("Location").orEmpty()
            val cookies = connection.headerFields.entries.filter { it.key.equals("Set-Cookie", ignoreCase = true) }.flatMap { it.value }
                .map { it.substringBefore(';') }.filter { '=' in it }.associate { it.substringBefore('=').trim() to it.substringAfter('=') }
            return Page(status, mapOf("location" to place), body.toByteArray(), cookies)
        } catch (error: RuntimeException) { // Android's own code throws these for some broken answers.
            throw IOException(error)
        } finally {
            connection.disconnect()
        }
    }

    suspend fun text(url: String, headers: Map<String, String> = emptyMap(), seconds: Int = 15): String {
        val page = get(url, headers, seconds = seconds)
        if (page.status != 200) throw IOException("$url answered ${page.status}")
        return page.text
    }
}

/** The address and country that websites see. */
data class PublicAddress(val ip: String, val country: String) {
    companion object {
        const val HOST = "www.cloudflare.com"
        const val PATH = "/cdn-cgi/trace"

        fun parse(text: String): PublicAddress? {
            val fields = text.lines().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
            return fields["ip"]?.takeIf(String::isNotEmpty)?.let { PublicAddress(it, fields["loc"].orEmpty()) }
        }

        suspend fun now(seconds: Int = 8, attempts: Int = 2): PublicAddress? {
            repeat(attempts) {
                try {
                    val page = withTimeoutOrNull(seconds * 1000L) { Web.get("https://$HOST$PATH", seconds = seconds) }
                    if (page?.status == 200) parse(page.text)?.let { return it }
                } catch (_: IOException) {
                }
            }
            return null
        }
    }
}
