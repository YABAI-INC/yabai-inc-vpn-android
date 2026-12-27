package com.yabaiinc.vpn.engine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReferenceArray
import javax.net.ssl.SSLException

/** The server could not be used. */
open class TunnelError(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The server answered but did not let us in. */
class Refused : TunnelError("The server refused the connection. It may be full.")

/** Keeps our own connection to the server outside the VPN. */
interface Guard {
    /** Looks a server's name up, also outside. */
    fun find(host: String): InetAddress
    fun keepOutside(socket: Socket)
    fun keepOutside(socket: DatagramSocket)
}

/** A connection to a server that is in use. */
interface Line {
    /** Suspends for as long as the connection lives, and then throws why it ended. */
    suspend fun stay(): Nothing
    fun close()
}

/**
 * A small OpenVPN client.
 *
 * It is used in two ways. To test a server, web pages are loaded through it with [openWebsite], while
 * the phone's own connection stays as it is. To connect, [sink] gets the packets for Android and
 * [send] takes those from it.
 *
 * Supported: what VPN Gate, VPNBook and Riseup use, which is a TLS control channel without tls-auth,
 * AES-CBC with an HMAC or AES-GCM, a certificate or a login, and IPv4.
 *
 * Everything but the data packets of a real connection is handled on [loop], one thing at a time.
 */
class Tunnel(
    val profile: Profile,
    private val guard: Guard? = null,
    private val onAnswer: ((Double) -> Unit)? = null,
    private val renewAfter: Long = 3600, // Seconds. Servers usually ask before that.
) : Line {
    val loop = Dispatchers.Default.limitedParallelism(1)

    /** The time for one round trip to the server, in milliseconds. */
    var latency: Double? = null
        private set

    /** Ours inside the VPN. */
    var address = ""
        private set
    val resolvers = mutableListOf("8.8.8.8", "1.1.1.1")
    var mtu = 1500
        private set

    @Volatile var sink: ((ByteArray) -> Unit)? = null
    @Volatile var error: TunnelError? = null
        private set

    internal val flows = ConcurrentHashMap<Int, Flow>()
    private val names = HashMap<String, String>()
    private val scope = CoroutineScope(SupervisorJob() + loop)
    private val random = SecureRandom()
    private val session = bytes(8)
    private var remote: ByteArray? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val inbox = Channel<ByteArray>(Channel.UNLIMITED)
    private val closed = AtomicBoolean()

    private var tcp: Socket? = null
    private var udp: DatagramSocket? = null
    private val writing = Any()

    private val controls = HashMap<Int, Control>()
    private var current = Control(0)
    private var renewal: Control? = null
    private val received = AtomicReferenceArray<DataKeys>(8)
    @Volatile private var sending: DataKeys? = null
    private var cipher = profile.cipher
    private var password = profile.password
    private var peer = DataKeys.NO_PEER
    private var pingEvery = 3L
    private var pingRestart = 60L
    private var keysSince = 0L
    private var established = false
    @Volatile private var lastSent = now()
    @Volatile private var lastHeard = now()

    // -- opening and closing ------------------------------------------------

    /** Logs in. Throws [Refused] if the server is full, and [TunnelError] for anything else. */
    suspend fun open() = withContext(loop) {
        try {
            begin()
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    /** May be called from anywhere, and more than once. */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        fail(TunnelError("Closed."))
        scope.cancel()
        SOCKETS.asExecutor().execute { // Android forbids using the network where the screen is drawn.
            try {
                sending?.let { transmit(it.seal(GOODBYE)) } // So the server frees our place at once.
            } catch (_: Exception) {
            }
            hangUp()
        }
    }

    override suspend fun stay(): Nothing = withContext(loop) {
        while (true) {
            more()
            renewal?.let { next ->
                withTimeoutOrNull(RENEWAL_SECONDS * 1000) { next.agree() } ?: throw TunnelError("The server closed the connection.")
                renewal = null
                use(next)
            }
            for (message in current.messages()) {
                val word = message.substringBefore(',')
                if (word in ENDINGS) throw TunnelError("The server closed the connection.")
                if (word == "PUSH_REPLY") readOptions(message)
            }
        }
        @Suppress("UNREACHABLE_CODE") throw IllegalStateException()
    }

    private suspend fun begin() {
        try {
            connect()
        } catch (error: IOException) {
            throw TunnelError("The server did not answer.", error)
        }
        // Some networks let the connection through, but then silence the VPN.
        latency?.let { onAnswer?.invoke(it) }
        scope.launch { pump() }
        scope.launch { tick() }
        controls[0] = current
        current.start(CLIENT_RESET)
        withTimeoutOrNull(ANSWER_SECONDS * 1000) { until { remote != null } } ?: throw TunnelError("The server did not answer.")
        onAnswer?.invoke(latency!!)
        current.agree()
        if (profile.name.isNotEmpty() && profile.name !in current.tls.certificateNames) {
            throw TunnelError("The server's security certificate is not valid.")
        }
        if (!profile.negotiate) use(current)
        logIn()
        if (profile.negotiate) use(current)
        established = true
    }

    private suspend fun connect() = coroutineScope {
        var done = false
        // Closing is the only way to interrupt a socket that is still waiting.
        val watch = launch { try { awaitCancellation() } finally { if (!done) hangUp() } }
        withContext(SOCKETS) {
            val found = InetSocketAddress(guard?.find(profile.host) ?: InetAddress.getByName(profile.host), profile.port)
            if (profile.tcp) {
                val socket = Socket().also { tcp = it }
                guard?.keepOutside(socket)
                socket.tcpNoDelay = true
                val started = System.nanoTime()
                socket.connect(found, CONNECT_SECONDS * 1000)
                latency = (System.nanoTime() - started) / 1e6
            } else {
                val socket = DatagramSocket().also { udp = it }
                guard?.keepOutside(socket)
                socket.receiveBufferSize = 1 shl 20
                socket.connect(found)
            }
        }
        done = true
        watch.cancel()
        scope.launch(SOCKETS) { listen() }
    }

    private fun hangUp() {
        try { tcp?.close() } catch (_: IOException) { }
        udp?.close()
    }

    internal fun fail(reason: TunnelError) {
        if (error == null) error = reason
        wake.trySend(Unit)
        flows.values.forEach { it.signal() }
    }

    private suspend fun more() {
        error?.let { throw it }
        wake.receive()
        error?.let { throw it }
    }

    private suspend fun until(ready: () -> Boolean) {
        while (!ready()) more()
    }

    // -- the control channel ------------------------------------------------

    /** One agreement on keys. The first is made when connecting, and others replace it now and then. */
    private inner class Control(val id: Int) {
        val tls by lazy { Tls.toServer(profile) }
        val due = ArrayList<ByteArray>() // Numbers of packets that have to be acknowledged.
        val unacknowledged = TreeMap<Int, Waiting>()
        var secrets: ByteArray? = null
        private var next = 0
        private var expected = 0
        private val early = HashMap<Int, ByteArray>()
        private var plain = ByteArray(0)
        private val fed = ArrayList<ByteArray>()

        inner class Waiting(var sent: Long, val packet: ByteArray)

        fun start(opcode: Int) = post(opcode, ByteArray(0))

        fun post(opcode: Int, payload: ByteArray) {
            val number = next++
            val packet = ByteArray(14 + payload.size)
            packet[0] = (opcode shl 3 or id).toByte()
            session.copyInto(packet, 1)
            packet.putInt(10, number)
            payload.copyInto(packet, 14)
            unacknowledged[number] = Waiting(now(), packet)
            transmit(packet)
        }

        fun repeatLost(now: Long) {
            for (item in unacknowledged.values) if (now - item.sent > 700) {
                item.sent = now
                transmit(item.packet)
            }
        }

        fun receive(opcode: Int, packet: ByteArray) {
            val from = packet.copyOfRange(1, 9)
            val count = packet[9].toInt() and 0xFF
            var at = 10
            if (packet.size < at + count * 4) return
            repeat(count) {
                val item = unacknowledged.remove(packet.getInt(at))
                if (item != null && opcode == SERVER_RESET && remote == null) {
                    val answer = now() - item.sent.toDouble()
                    latency = maxOf(1.0, minOf(answer, latency ?: answer))
                }
                at += 4
            }
            if (count > 0) at += 8
            if (opcode == SERVER_RESET && remote == null) {
                remote = from
                if (latency == null) latency = 1000.0
            }
            if (opcode == ACK || !from.contentEquals(remote) || packet.size < at + 4) return
            due += packet.copyOfRange(at, at + 4)
            val number = packet.getInt(at)
            if (number >= expected && number < expected + 64) early[number] = packet.copyOfRange(at + 4, packet.size)
            while (true) {
                fed += early.remove(expected) ?: break
                expected++
            }
        }

        fun acknowledge() {
            for (part in due.chunked(8)) {
                val head = byteArrayOf((ACK shl 3 or id).toByte()) + session + part.size.toByte()
                transmit(part.fold(head) { all, number -> all + number } + remote!!)
            }
            due.clear()
        }

        private fun feed() {
            fed.forEach(tls::feed)
            fed.clear()
        }

        private fun flush() {
            val data = tls.outgoing()
            for (at in data.indices step 1200) post(CONTROL, data.copyOfRange(at, minOf(at + 1200, data.size)))
        }

        private fun read() {
            try {
                feed()
                plain += tls.read()
            } catch (error: SSLException) {
                throw TunnelError("The server closed the connection.", error)
            }
            if (tls.ended) throw TunnelError("The server closed the connection.")
        }

        fun say(text: String) {
            tls.write((text + "\u0000").toByteArray())
            flush()
        }

        /** Whole messages that have arrived. */
        fun messages(): List<String> {
            read()
            val found = ArrayList<String>()
            while (true) {
                val end = plain.indexOf(0)
                if (end < 0) return found
                found += String(plain, 0, end, Charsets.ISO_8859_1)
                plain = plain.copyOfRange(end + 1, plain.size)
            }
        }

        /** Make sure that this is the right server, and derive new keys with it. */
        suspend fun agree() {
            try {
                while (true) {
                    feed()
                    val done = tls.handshake()
                    flush()
                    if (done) break
                    more()
                }
            } catch (error: SSLException) {
                throw TunnelError("The server's security certificate is not valid.", error)
            }
            val auth = if (cipher.endsWith("CBC")) profile.auth else "[null-digest]"
            val secret = bytes(48)
            val random1 = bytes(32)
            val random2 = bytes(32)
            val options = text("V4,dev-type tun,link-mtu 1559,tun-mtu 1500,proto ${if (profile.tcp) "TCPv4_CLIENT" else "UDPv4"}," +
                "cipher $cipher,auth $auth,keysize ${Profile.CIPHERS.getValue(cipher) * 8},key-method 2,tls-client")
            // VPN Gate wants none of the last three.
            val login = if (profile.negotiate) text(profile.username) + text(password) + text(ABOUT_US) else ByteArray(6)
            tls.write(byteArrayOf(0, 0, 0, 0, 2) + secret + random1 + random2 + options + login)
            flush()
            until { read(); plain.size >= 71 && plain.size >= 71 + plain.getShort(69) }
            val server1 = plain.copyOfRange(5, 37)
            val server2 = plain.copyOfRange(37, 69)
            plain = ByteArray(0)
            val master = DataKeys.prf(secret, "OpenVPN master secret", random1 + server1, 48)
            secrets = DataKeys.prf(master, "OpenVPN key expansion", random2 + server2 + session + remote!!, 256)
        }
    }

    private fun use(control: Control) {
        val keys = DataKeys(control.secrets!!, cipher, profile.auth, control.id, peer)
        control.secrets = null
        received.set(control.id, keys) // The server may go on with the old ones for a while.
        sending = keys
        controls.values.removeAll { it !== control && it !== current }
        current = control
        keysSince = now()
    }

    private fun renew(id: Int): Control {
        val next = Control(id)
        controls[id] = next
        next.start(SOFT_RESET)
        renewal = next
        return next
    }

    private suspend fun logIn() {
        val reply = StringBuilder()
        while (true) {
            // Servers ignore this if it arrives before they have finished with the keys, so it is
            // not sent earlier, and it is soon repeated. The caller's time limit ends this.
            current.say("PUSH_REQUEST")
            val patience = maxOf(400L, (3 * (latency ?: 0.0)).toLong())
            var found = emptyList<String>()
            withTimeoutOrNull(patience) { until { found = current.messages(); found.isNotEmpty() } }
            for (message in found) {
                if (message.startsWith("AUTH_FAILED")) throw Refused()
                if (message.startsWith("PUSH_REPLY")) reply.append(message.removePrefix("PUSH_REPLY"))
            }
            // A long answer comes in several parts.
            if (reply.isNotEmpty() && !reply.endsWith("push-continuation 2")) break
        }
        readOptions(reply.toString())
        if (address.isEmpty()) throw TunnelError("The server did not respond.")
    }

    private fun readOptions(reply: String) {
        for (option in reply.split(',')) {
            val words = option.trim().split(' ').filter(String::isNotEmpty)
            val value = words.getOrNull(1) ?: continue
            when (words[0]) {
                "cipher" -> if (!established && profile.negotiate && value.uppercase() in Profile.CIPHERS) cipher = value.uppercase()
                "peer-id" -> value.toIntOrNull()?.let { peer = it and DataKeys.NO_PEER }
                "ifconfig" -> if (!established && Profile.isIpv4(value)) address = value
                "auth-token" -> password = value
                "tun-mtu" -> value.toIntOrNull()?.let { mtu = it.coerceIn(1280, 1500) }
                "ping" -> value.toLongOrNull()?.let { pingEvery = it.coerceIn(3, 60) }
                "ping-restart" -> value.toLongOrNull()?.let { if (it > 0) pingRestart = it.coerceIn(25, 300) }
                "dhcp-option" -> words.getOrNull(2)?.let { server ->
                    if (value == "DNS" && Profile.isIpv4(server) && server !in resolvers) resolvers += server
                }
            }
        }
    }

    // -- packets ------------------------------------------------------------

    private fun transmit(packet: ByteArray) {
        lastSent = now()
        try {
            udp?.send(DatagramPacket(packet, packet.size))
            tcp?.let { socket ->
                val framed = ByteArray(packet.size + 2)
                framed.putShort(0, packet.size)
                packet.copyInto(framed, 2)
                synchronized(writing) { socket.getOutputStream().write(framed) }
            }
        } catch (error: IOException) {
            // A lost datagram is nothing special. A broken connection is.
            if (tcp != null) fail(TunnelError("The server closed the connection.", error))
        }
    }

    private fun listen() {
        try {
            val stream = tcp?.let { DataInputStream(BufferedInputStream(it.getInputStream(), 1 shl 16)) }
            val datagram = DatagramPacket(ByteArray(4096), 4096)
            while (!closed.get()) {
                val packet = if (stream != null) {
                    ByteArray(stream.readUnsignedShort()).also(stream::readFully)
                } else {
                    datagram.length = 4096
                    udp!!.receive(datagram)
                    datagram.data.copyOf(datagram.length)
                }
                if (packet.size < 10) continue
                val deliver = sink
                val opcode = packet[0].toInt() and 0xFF shr 3
                if (deliver == null || opcode != DataKeys.DATA_V1 && opcode != DataKeys.DATA_V2) inbox.trySend(packet)
                else decrypt(packet)?.let { if (isIpv4(it)) deliver(it) else lookAt(it) }
            }
        } catch (error: IOException) {
            fail(TunnelError(if (tcp != null) "The server closed the connection." else "The server did not answer.", error))
        }
    }

    private fun lookAt(message: ByteArray) {
        if (message.contentEquals(GOODBYE)) fail(TunnelError("The server closed the connection."))
    }

    private fun decrypt(packet: ByteArray): ByteArray? =
        received.get(packet[0].toInt() and 7)?.open(packet)?.also { lastHeard = now() }

    private suspend fun pump() {
        for (first in inbox) {
            var packet: ByteArray? = first
            var handled = 0
            var control = false
            while (packet != null) {
                val opcode = packet[0].toInt() and 0xFF shr 3
                val id = packet[0].toInt() and 7
                when (opcode) {
                    DataKeys.DATA_V1, DataKeys.DATA_V2 -> decrypt(packet)?.let(::arrived)
                    CONTROL, ACK, SERVER_RESET, SOFT_RESET -> {
                        lastHeard = now()
                        if (opcode == SOFT_RESET && established && renewal == null && id != current.id &&
                            packet.copyOfRange(1, 9).contentEquals(remote)) renew(id)
                        controls[id]?.receive(opcode, packet)
                        control = true
                    }
                }
                packet = if (++handled < 64) inbox.tryReceive().getOrNull() else null
            }
            if (remote != null) controls.values.forEach { it.acknowledge() }
            flows.values.forEach { it.flush() }
            if (control) wake.trySend(Unit)
        }
    }

    /** Repeat lost packets, and keep the session open. */
    private suspend fun tick() {
        while (true) {
            val waiting = controls.values.any { it.unacknowledged.isNotEmpty() }
            delay(if (!established || waiting || flows.isNotEmpty()) 250 else 1000) // A phone should sleep.
            val now = now()
            if (!profile.tcp) controls.values.forEach { it.repeatLost(now) }
            flows.values.forEach { it.tick(now) }
            if (now - lastSent > pingEvery * 1000) sending?.let { transmit(it.seal(PING)) }
            if (established && now - lastHeard > pingRestart * 1000) fail(TunnelError("The server did not answer."))
            if (established && renewal == null && now - keysSince > renewAfter * 1000) {
                renew(if (current.id == 7) 1 else current.id + 1)
                wake.trySend(Unit)
            }
        }
    }

    /** Send a packet of Android's through the VPN. */
    fun send(data: ByteArray, length: Int) {
        sending?.let { transmit(it.seal(data, 0, length)) }
    }

    private fun arrived(ip: ByteArray) {
        if (!isIpv4(ip)) return lookAt(ip)
        // Checksums are not checked: the HMAC covers the tunnel, and TLS covers everything that
        // matters beyond it.
        val start = (ip[0].toInt() and 15) * 4
        val end = minOf(ip.size, ip.getShort(2))
        if (end - start < 8) return
        flows[ip[9].toInt() shl 16 or ip.getShort(start + 2)]?.receive(ip.copyOfRange(12, 16), ip.copyOfRange(start, end))
    }

    private fun isIpv4(ip: ByteArray) = ip.size >= 28 && ip[0].toInt() shr 4 == 4

    internal fun sendIp(kind: Int, target: ByteArray, segment: ByteArray, checksumAt: Int) {
        val source = ipv4(address)
        val pseudo = source + target + byteArrayOf(0, kind.toByte(), (segment.size shr 8).toByte(), segment.size.toByte())
        segment.putShort(checksumAt, checksum(pseudo + segment))
        val packet = ByteArray(20 + segment.size)
        packet[0] = 0x45
        packet.putShort(2, packet.size)
        packet.putShort(4, random.nextInt(65536))
        packet.putShort(6, 0x4000)
        packet[8] = 64
        packet[9] = kind.toByte()
        source.copyInto(packet, 12)
        target.copyInto(packet, 16)
        packet.putShort(10, checksum(packet.copyOf(20)))
        segment.copyInto(packet, 20)
        sending?.let { transmit(it.seal(packet)) }
    }

    // -- for testing --------------------------------------------------------

    /** Look a name up from the server's side, to reach the nearest site. */
    private suspend fun resolve(name: String): String = names[name] ?: Lookup(this, name).let { lookup ->
        try {
            lookup.run().also { names[name] = it }
        } finally {
            lookup.close()
        }
    }

    /** Start an HTTPS connection to a website, through the server. Only on [loop]. */
    suspend fun openWebsite(host: String): WebConnection {
        val stream = Stream(this, ipv4(resolve(host)), 443)
        try {
            stream.connect()
            return WebConnection(stream, host).apply { handshake() }
        } catch (error: Throwable) {
            stream.close()
            throw error
        }
    }

    private fun bytes(size: Int) = ByteArray(size).also(random::nextBytes)

    companion object {
        /** Threads for sockets that wait. They cost little, and testing needs many. */
        val SOCKETS = Dispatchers.IO.limitedParallelism(200)

        private const val SOFT_RESET = 3
        private const val CONTROL = 4
        private const val ACK = 5
        private const val CLIENT_RESET = 7
        private const val SERVER_RESET = 8
        private const val CONNECT_SECONDS = 3
        private const val ANSWER_SECONDS = 3L
        private const val RENEWAL_SECONDS = 60L
        private val PING = hex("2a187bf3641eb4cb07ed2d0a981fc748")
        private val GOODBYE = hex("287f346bd4ef7a812d56b8d3afc5459c06")
        private val ENDINGS = setOf("AUTH_FAILED", "RESTART", "HALT", "EXIT")
        private const val ABOUT_US = "IV_VER=2.6.0\nIV_PROTO=2\nIV_NCP=2\nIV_CIPHERS=AES-256-GCM:AES-128-GCM:AES-256-CBC:AES-128-CBC\n"

        fun now() = System.nanoTime() / 1_000_000

        private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

        private fun text(value: String): ByteArray {
            val data = value.toByteArray() + 0
            return byteArrayOf((data.size shr 8).toByte(), data.size.toByte()) + data
        }

        fun ipv4(text: String): ByteArray = text.split('.').map { it.toInt().toByte() }.toByteArray()

        internal fun checksum(data: ByteArray): Int {
            var total = 0L
            for (at in 0 until data.size - 1 step 2) total += data.getShort(at)
            if (data.size % 2 == 1) total += data.last().toLong() and 0xFF shl 8
            while (total shr 16 != 0L) total = (total and 0xFFFF) + (total shr 16)
            return total.inv().toInt() and 0xFFFF
        }
    }
}
