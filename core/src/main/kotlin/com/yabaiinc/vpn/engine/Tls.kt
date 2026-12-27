package com.yabaiinc.vpn.engine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult.HandshakeStatus
import javax.net.ssl.SSLEngineResult.Status
import javax.net.ssl.SSLException
import javax.net.ssl.TrustManagerFactory

/** TLS without a socket: encrypted bytes are given to [feed] and collected from [outgoing]. */
class Tls(private val engine: SSLEngine) {
    private var incoming = ByteBuffer.allocate(engine.session.packetBufferSize * 2).apply { flip() }
    private var plain = ByteBuffer.allocate(engine.session.applicationBufferSize)
    private val sealed = ByteArrayOutputStream()

    /** The other side has said that nothing more follows. */
    var ended = false
        private set

    init {
        engine.useClientMode = true
        engine.beginHandshake()
    }

    fun feed(data: ByteArray) {
        incoming.compact()
        if (incoming.remaining() < data.size) {
            incoming.flip()
            incoming = ByteBuffer.allocate((incoming.remaining() + data.size) * 2).put(incoming)
        }
        incoming.put(data).flip()
    }

    fun outgoing(): ByteArray = sealed.toByteArray().also { sealed.reset() }

    /** Goes on as far as possible. True once both sides trust each other. */
    fun handshake(): Boolean {
        while (true) when (engine.handshakeStatus) {
            HandshakeStatus.NEED_TASK -> engine.delegatedTask?.run()
            HandshakeStatus.NEED_WRAP -> wrap(EMPTY)
            HandshakeStatus.NEED_UNWRAP -> {
                val before = incoming.remaining()
                val status = unwrap(ByteArrayOutputStream())
                if (status == Status.CLOSED) throw SSLException("closed during the handshake")
                if (status == Status.BUFFER_UNDERFLOW || before == 0) return false
            }
            else -> return true
        }
    }

    fun write(data: ByteArray) {
        val source = ByteBuffer.wrap(data)
        do wrap(source) while (source.hasRemaining())
    }

    /** What has arrived so far, perhaps nothing. */
    fun read(): ByteArray {
        val found = ByteArrayOutputStream()
        while (incoming.hasRemaining() && !ended) {
            val status = unwrap(found)
            if (status == Status.BUFFER_UNDERFLOW) break
            if (status == Status.CLOSED) ended = true
            // TLS 1.3 may renew its keys at any time.
            while (!ended) when (engine.handshakeStatus) {
                HandshakeStatus.NEED_TASK -> engine.delegatedTask?.run()
                HandshakeStatus.NEED_WRAP -> wrap(EMPTY)
                else -> break
            }
        }
        return found.toByteArray()
    }

    val certificateNames: Set<String>
        get() = (engine.session.peerCertificates.firstOrNull() as? X509Certificate)
            ?.subjectX500Principal?.getName("RFC2253")?.let { Regex("(?:^|,)CN=([^,+]+)").findAll(it) }
            ?.map { it.groupValues[1] }?.toSet().orEmpty()

    private fun wrap(source: ByteBuffer) {
        var target = ByteBuffer.allocate(engine.session.packetBufferSize)
        while (true) {
            val result = engine.wrap(source, target)
            if (result.status != Status.BUFFER_OVERFLOW) break
            target = ByteBuffer.allocate(target.capacity() * 2)
        }
        sealed.write(target.array(), 0, target.position())
    }

    private fun unwrap(found: ByteArrayOutputStream): Status {
        while (true) {
            val status = engine.unwrap(incoming, plain).status
            if (status == Status.BUFFER_OVERFLOW) {
                plain = ByteBuffer.allocate(plain.capacity() * 2)
                continue
            }
            found.write(plain.array(), 0, plain.position())
            plain.clear()
            return status
        }
    }

    companion object {
        private val EMPTY: ByteBuffer = ByteBuffer.allocate(0)
        private val contexts = ConcurrentHashMap<String, SSLContext>()

        /** For a VPN server, which must be known to the authority named in its profile. */
        fun toServer(profile: Profile): Tls {
            // OpenVPN checks the issuer, and not whether the name fits the address.
            val own = if (profile.negotiate) profile.cert + profile.key else ""
            val context = contexts.getOrPut(profile.ca + own) { context(profile, own.isNotEmpty()) }
            return Tls(context.createSSLEngine().apply { useClientMode = true })
        }

        /** For a website, whose certificate is fully checked. */
        fun toWebsite(host: String): Tls {
            val engine = SSLContext.getDefault().createSSLEngine(host, 443)
            engine.useClientMode = true
            engine.sslParameters = engine.sslParameters.apply {
                endpointIdentificationAlgorithm = "HTTPS"
                serverNames = listOf(SNIHostName(host))
            }
            return Tls(engine)
        }

        private fun context(profile: Profile, own: Boolean): SSLContext = try {
            val trusted = store()
            certificates(profile.ca).forEachIndexed { number, it -> trusted.setCertificateEntry("ca$number", it) }
            val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trusted) }
            val keys = if (!own || profile.cert.isEmpty()) null else {
                val mine = store()
                mine.setKeyEntry("own", privateKey(profile.key), CharArray(0), certificates(profile.cert).toTypedArray())
                KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(mine, CharArray(0)) }
            }
            SSLContext.getInstance("TLS").apply { init(keys?.keyManagers, trust.trustManagers, null) }
        } catch (error: java.security.GeneralSecurityException) {
            throw TunnelError("The server's security certificate is not valid.", error)
        }

        private fun store() = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null) }

        private fun certificates(pem: String): List<X509Certificate> =
            CertificateFactory.getInstance("X.509").generateCertificates(ByteArrayInputStream(pem.toByteArray()))
                .map { it as X509Certificate }

        private fun privateKey(pem: String): PrivateKey {
            var der = Base64.getMimeDecoder().decode(pem.lines().filter { !it.startsWith("-") }.joinToString(""))
            if ("BEGIN RSA PRIVATE KEY" in pem) der = pkcs8(der)
            for (kind in listOf("RSA", "EC")) {
                try {
                    return KeyFactory.getInstance(kind).generatePrivate(PKCS8EncodedKeySpec(der))
                } catch (_: java.security.spec.InvalidKeySpecException) {
                }
            }
            throw TunnelError("The server's security certificate is not valid.")
        }

        /** Java only reads keys that say what kind they are. */
        private fun pkcs8(rsa: ByteArray): ByteArray {
            fun part(tag: Int, body: ByteArray): ByteArray {
                val size = when {
                    body.size < 128 -> byteArrayOf(body.size.toByte())
                    body.size < 256 -> byteArrayOf(0x81.toByte(), body.size.toByte())
                    else -> byteArrayOf(0x82.toByte(), (body.size shr 8).toByte(), body.size.toByte())
                }
                return byteArrayOf(tag.toByte()) + size + body
            }
            val kind = "300d06092a864886f70d0101010500".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            return part(0x30, byteArrayOf(2, 1, 0) + kind + part(4, rsa))
        }
    }
}
