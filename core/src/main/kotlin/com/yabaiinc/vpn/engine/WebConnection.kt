package com.yabaiinc.vpn.engine

import java.util.zip.DataFormatException
import javax.net.ssl.SSLException

/** What a website answered. */
class Page(val status: Int, val headers: Map<String, String>, val body: ByteArray, /** Those it set just now. */ val cookies: Map<String, String> = emptyMap()) {
    val text: String get() = String(body)

    /** Where the visitor was sent, if anywhere. */
    val place: String get() = headers["location"].orEmpty()
}

/** HTTPS over a tunnel. The website's certificate is fully checked. */
class WebConnection internal constructor(private val stream: Stream, private val host: String) {
    private val tls = Tls.toWebsite(host)
    var reusable = true
        private set

    fun close() = stream.close()

    internal suspend fun handshake() {
        try {
            while (true) {
                val done = tls.handshake()
                stream.send(tls.outgoing())
                if (done) return
                if (!feed()) throw TunnelError("The website closed the connection.")
            }
        } catch (error: SSLException) {
            // Someone on the way may be pretending to be the website.
            throw TunnelError("The website's identity could not be confirmed.", error)
        }
    }

    private suspend fun feed(): Boolean {
        val data = stream.read()
        tls.feed(data)
        return data.isNotEmpty()
    }

    /** More of the answer, or nothing at the end. */
    private suspend fun read(): ByteArray {
        try {
            while (true) {
                val data = tls.read()
                if (data.isNotEmpty()) return data
                if (tls.ended || !feed()) return data
            }
        } catch (error: SSLException) {
            throw TunnelError("The website ended the connection.", error)
        }
    }

    /** Fetch a page, or send [data] if there is any. Reading stops early once [enough] is true. */
    suspend fun get(
        path: String, headers: Map<String, String> = emptyMap(), data: ByteArray? = null,
        enough: ((Bytes) -> Boolean)? = null,
    ): Page {
        val lines = linkedMapOf("Host" to host, "Accept" to "*/*", "Accept-Encoding" to "gzip") + headers +
            if (data != null) mapOf("Content-Length" to "${data.size}") else emptyMap()
        val request = "${if (data == null) "GET" else "POST"} $path HTTP/1.1\r\n" +
            lines.entries.joinToString("") { "${it.key}: ${it.value}\r\n" } + "\r\n"
        tls.write(request.toByteArray() + (data ?: ByteArray(0)))
        stream.send(tls.outgoing())
        reusable = false // Until the whole answer has been read.

        val raw = Bytes()
        while (raw.headEnd() < 0) {
            val more = read()
            if (more.isEmpty() || raw.size > 200_000) throw TunnelError("The website sent no answer.")
            raw += more
        }
        val head = raw.latin(raw.headEnd()).split("\r\n")
        raw.drop(raw.headEnd() + 4)
        val status = head[0].split(' ').getOrNull(1)?.toIntOrNull() ?: throw TunnelError("The website's answer made no sense.")
        val fields = head.drop(1).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':', "").trim() }
        val chunked = "chunked" in fields["transfer-encoding"].orEmpty().lowercase()
        var left = if (status == 204 || status == 304) 0L else if (chunked) null else fields["content-length"]?.toLongOrNull()
        val gunzip = if (fields["content-encoding"] == "gzip") Gunzip() else null
        val body = Bytes()
        while (true) {
            var done = false
            val piece: ByteArray
            if (chunked) {
                val found = takeChunks(raw)
                piece = found.first
                done = found.second
            } else {
                piece = raw.take(minOf(raw.size.toLong(), left ?: Long.MAX_VALUE).toInt())
                left?.let { left = it - piece.size; done = it - piece.size <= 0 }
            }
            if (piece.isNotEmpty()) try {
                gunzip?.unpack(piece, body) ?: (body.add(piece, piece.size))
            } catch (error: DataFormatException) {
                throw TunnelError("The website's answer was damaged.", error)
            }
            if (done) {
                reusable = fields["connection"].orEmpty().lowercase() != "close"
                break
            }
            if (piece.isNotEmpty() && enough != null && enough(body) || body.size > 20_000_000) break
            val more = read()
            if (more.isEmpty()) {
                if (chunked || (left ?: 0) > 0) throw TunnelError("The website's answer was cut short.")
                break
            }
            raw += more
        }
        return Page(status, fields, body.toByteArray())
    }

    /** Remove the complete HTTP chunks from [raw]; true after the last one. */
    private fun takeChunks(raw: Bytes): Pair<ByteArray, Boolean> {
        val pieces = Bytes()
        while (true) {
            val end = raw.lineEnd()
            if (end < 0) break
            val size = raw.latin(end).substringBefore(';').trim().toIntOrNull(16)?.takeIf { it >= 0 }
                ?: throw TunnelError("The website's answer was damaged.")
            if (raw.size < end + size + 4) break
            raw.drop(end + 2)
            pieces += raw.take(size)
            raw.drop(2)
            if (size == 0) return pieces.toByteArray() to true
        }
        return pieces.toByteArray() to false
    }
}
