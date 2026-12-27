package com.yabaiinc.vpn.engine

import kotlinx.coroutines.channels.Channel
import java.security.SecureRandom

private const val MSS = 1340
private const val WINDOW_SHIFT = 7
private const val WINDOW = 4 shl 20

/** Just enough TCP/IP to load web pages through a [Tunnel]. Everything here runs on its loop. */
internal abstract class Flow(protected val tunnel: Tunnel, private val kind: Int) {
    val port: Int
    private val news = Channel<Unit>(Channel.CONFLATED)

    init {
        var free = 20000 + RANDOM.nextInt(40000)
        while (tunnel.flows.containsKey(kind shl 16 or free)) free++
        port = free
        tunnel.flows[kind shl 16 or port] = this
    }

    /** After a batch of packets has been handled. */
    open fun flush() {}

    /** A few times per second. */
    open fun tick(now: Long) {}

    abstract fun receive(source: ByteArray, segment: ByteArray)

    open fun close() {
        tunnel.flows.remove(kind shl 16 or port)
    }

    fun signal() {
        news.trySend(Unit)
    }

    suspend fun changed() {
        tunnel.error?.let { throw it }
        news.receive()
        tunnel.error?.let { throw it }
    }

    companion object {
        val RANDOM = SecureRandom()
    }
}

/** One DNS question, sent to several resolvers at once. */
internal class Lookup(tunnel: Tunnel, name: String) : Flow(tunnel, 17) {
    private var answer = ""
    private var asked = -10_000L + Tunnel.now()
    private val question: ByteArray = ByteArray(2).also(RANDOM::nextBytes) +
        byteArrayOf(1, 0, 0, 1, 0, 0, 0, 0, 0, 0) +
        name.split('.').fold(ByteArray(0)) { all, part -> all + part.length.toByte() + part.toByteArray() } +
        byteArrayOf(0, 0, 1, 0, 1)

    suspend fun run(): String {
        tick(Tunnel.now())
        while (answer.isEmpty()) changed()
        return answer
    }

    override fun tick(now: Long) {
        if (answer.isNotEmpty() || now - asked <= 1000) return
        asked = now
        for (resolver in tunnel.resolvers.take(3)) {
            val segment = ByteArray(8 + question.size)
            segment.putShort(0, port)
            segment.putShort(2, 53)
            segment.putShort(4, segment.size)
            question.copyInto(segment, 8)
            tunnel.sendIp(17, Tunnel.ipv4(resolver), segment, 6)
        }
    }

    override fun receive(source: ByteArray, segment: ByteArray) {
        val message = segment.copyOfRange(8, segment.size)
        if (message.size < 12 || message[0] != question[0] || message[1] != question[1]) return
        var at = question.size
        repeat(message.getShort(6)) {
            while (at < message.size && message[at] > 0) at += message[at] + 1
            at += if (at < message.size && message[at] < 0) 2 else 1
            if (message.size < at + 10) return
            val kind = message.getShort(at)
            val size = message.getShort(at + 8)
            at += 10
            if (kind == 1 && size == 4 && message.size >= at + 4) {
                val found = message.copyOfRange(at, at + 4).map { it.toInt() and 0xFF }
                if (isPublic(found)) {
                    answer = found.joinToString(".")
                    signal()
                    return
                }
            }
            at += size
        }
    }

    private fun isPublic(ip: List<Int>) = !(ip[0] == 0 || ip[0] == 10 || ip[0] == 127 || ip[0] >= 224 ||
        ip[0] == 100 && ip[1] in 64..127 || ip[0] == 169 && ip[1] == 254 ||
        ip[0] == 172 && ip[1] in 16..31 || ip[0] == 192 && ip[1] == 168)
}

/** One TCP connection: small uploads, and downloads of any size. */
internal class Stream(tunnel: Tunnel, private val target: ByteArray, private val remotePort: Int) : Flow(tunnel, 6) {
    // Sequence numbers wrap around, and so do Int's. Differences are right in any case.
    private var sequence = RANDOM.nextInt()
    private var expected = 0
    private var open = false
    private var ended = false
    private var reset = false
    private var ackDue = false
    private val chunks = ArrayDeque<ByteArray>()
    private val early = HashMap<Int, Pair<ByteArray, Int>>()
    private var gaps = listOf<Pair<Int, Int>>() // Ranges in "early", newest first.
    private var selective = false // Whether the website understands such reports.
    private val pending = ArrayDeque<Sent>()

    private class Sent(val end: Int, val flags: Int, val start: Int, val data: ByteArray, var at: Long, var tries: Int = 0)

    suspend fun connect() {
        queue(SYN, ByteArray(0))
        while (!open) {
            if (reset) throw TunnelError("The website refused the connection.")
            changed()
        }
    }

    private fun queue(flags: Int, data: ByteArray) {
        val start = sequence
        sequence += data.size + if (flags and SYN != 0) 1 else 0
        pending += Sent(sequence, flags, start, data, Tunnel.now())
        segment(flags, start, data)
    }

    private fun segment(flags: Int, number: Int, data: ByteArray = ByteArray(0)) {
        var options = ByteArray(0)
        var window = WINDOW shr WINDOW_SHIFT
        if (flags and SYN != 0) {
            // Segment size, window scale, selective acknowledgement, and padding.
            options = byteArrayOf(2, 4, (MSS shr 8).toByte(), MSS.toByte(), 3, 3, WINDOW_SHIFT.toByte(), 1, 1, 1, 4, 2)
            window = 65535
        } else if (gaps.isNotEmpty() && selective) {
            // Say what did arrive after a gap, so only the missing part is repeated.
            val blocks = gaps.take(3)
            options = ByteArray(4 + 8 * blocks.size)
            byteArrayOf(1, 1, 5, (2 + 8 * blocks.size).toByte()).copyInto(options)
            blocks.forEachIndexed { index, (from, to) ->
                options.putInt(4 + index * 8, from)
                options.putInt(8 + index * 8, to)
            }
        }
        val segment = ByteArray(20 + options.size + data.size)
        segment.putShort(0, port)
        segment.putShort(2, remotePort)
        segment.putInt(4, number)
        segment.putInt(8, expected)
        segment[12] = ((20 + options.size) / 4 shl 4).toByte()
        segment[13] = flags.toByte()
        segment.putShort(14, window)
        options.copyInto(segment, 20)
        data.copyInto(segment, 20 + options.size)
        tunnel.sendIp(6, target, segment, 16)
    }

    fun send(data: ByteArray) {
        for (at in data.indices step MSS) queue(PSH or ACK, data.copyOfRange(at, minOf(at + MSS, data.size)))
    }

    /** The next data, or nothing at the end. */
    suspend fun read(): ByteArray {
        while (chunks.isEmpty()) {
            if (ended || reset) return ByteArray(0)
            changed()
        }
        val all = ByteArray(chunks.sumOf { it.size })
        var at = 0
        for (chunk in chunks) {
            chunk.copyInto(all, at)
            at += chunk.size
        }
        chunks.clear()
        return all
    }

    override fun tick(now: Long) {
        val item = pending.firstOrNull() ?: return
        if (now - item.at > minOf(4000, 1000 shl minOf(item.tries, 2))) {
            item.at = now
            item.tries++
            segment(item.flags, item.start, item.data)
        }
    }

    override fun flush() {
        if (ackDue) {
            ackDue = false
            segment(ACK, sequence)
        }
    }

    override fun receive(source: ByteArray, segment: ByteArray) {
        if (!source.contentEquals(target) || segment.size < 20 || segment.getShort(0) != remotePort) return
        val number = segment.getInt(4)
        val ack = segment.getInt(8)
        val offset = (segment[12].toInt() and 0xF0 shr 4) * 4
        val flags = segment[13].toInt()
        if (offset > segment.size) return
        if (flags and RST != 0) {
            reset = true
            return signal()
        }
        if (flags and SYN != 0) {
            if (flags and ACK != 0 && ack == sequence && !open) {
                expected = number + 1
                selective = allowsSelective(segment.copyOfRange(20, maxOf(20, offset)))
                open = true
                pending.clear()
                signal()
            }
            ackDue = open
            return
        }
        if (!open) return
        if (flags and ACK != 0) while (pending.isNotEmpty() && ack - pending.first().end >= 0) pending.removeFirst()
        val data = segment.copyOfRange(offset, segment.size)
        if (data.isEmpty() && flags and FIN == 0) return
        if (expected - number < 0) { // Something before this is missing.
            if (early.size < 4096) {
                early[number] = data to flags
                noteGap(number, number + data.size)
            }
            return segment(ACK, sequence) // Repeated acknowledgements tell the sender so.
        }
        ackDue = true
        if (!accept(data, flags, expected - number)) return
        while (early.isNotEmpty()) {
            val found = if (expected in early) expected else early.keys.firstOrNull { expected - it >= 0 } ?: break
            val (more, itsFlags) = early.remove(found)!!
            accept(more, itsFlags, expected - found)
        }
        gaps = gaps.filter { it.second - expected > 0 }
        signal()
    }

    private fun noteGap(from: Int, to: Int) {
        var start = from
        var end = to
        val others = gaps.filter { (low, high) ->
            // Distances from "expected" compare correctly even when numbers wrap.
            val apart = low - expected > end - expected || start - expected > high - expected
            if (!apart) {
                if (low - expected < start - expected) start = low
                if (high - expected > end - expected) end = high
            }
            apart
        }
        gaps = listOf(start to end) + others
    }

    private fun accept(data: ByteArray, flags: Int, skip: Int): Boolean {
        if (skip > data.size || ended) return false
        if (skip < data.size) {
            chunks += if (skip == 0) data else data.copyOfRange(skip, data.size)
            expected += data.size - skip
        }
        if (flags and FIN != 0) {
            ended = true
            expected++
        }
        return true
    }

    override fun close() {
        if (open && !reset && tunnel.error == null) segment(RST or ACK, sequence)
        super.close()
    }

    private fun allowsSelective(options: ByteArray): Boolean {
        var at = 0
        while (at < options.size && options[at] != 0.toByte()) {
            if (options[at] == 4.toByte()) return true
            at += if (options[at] == 1.toByte()) 1 else maxOf(2, options.getOrElse(at + 1) { 2 }.toInt())
        }
        return false
    }

    private companion object {
        const val FIN = 1
        const val SYN = 2
        const val RST = 4
        const val PSH = 8
        const val ACK = 16
    }
}
