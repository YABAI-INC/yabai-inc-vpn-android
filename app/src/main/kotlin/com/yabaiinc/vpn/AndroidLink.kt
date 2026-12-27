package com.yabaiinc.vpn

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import com.yabaiinc.vpn.engine.Tunnel
import java.io.FileDescriptor
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** Bytes since connecting. */
class Traffic {
    val down = AtomicLong()
    val up = AtomicLong()

    fun reset() {
        down.set(0)
        up.set(0)
    }
}

/** Passes packets between Android and a server. */
class AndroidLink private constructor(
    private val file: ParcelFileDescriptor, private val tunnel: Tunnel, private val traffic: Traffic,
) {
    private val android: FileDescriptor = file.fileDescriptor
    private val wake: Array<FileDescriptor> = Os.pipe()
    private var closed = false

    private fun start() {
        tunnel.sink = ::deliver
        thread(name = "from Android", isDaemon = true, block = ::read)
    }

    private fun deliver(packet: ByteArray): Unit = synchronized(this) {
        if (closed) return
        try {
            Os.write(android, packet, 0, packet.size)
            traffic.down.addAndGet(packet.size.toLong())
        } catch (_: ErrnoException) { // Full, or something Android does not understand.
        } catch (_: InterruptedIOException) {
        }
    }

    private fun read() {
        // Android's end cannot be closed while someone waits for it, and the VPN would stay. So the
        // waiting is for two things, of which one is our own sign to stop.
        val waiting = arrayOf(poll(android), poll(wake[0]))
        val packet = ByteArray(1 shl 16)
        try {
            while (true) {
                Os.poll(waiting, -1)
                if (waiting[1].revents.toInt() != 0) break
                val length = Os.read(android, packet, 0, packet.size)
                if (length <= 0) break
                // While the server is gone, packets are lost here rather than sent past the VPN.
                if (packet[0].toInt() shr 4 == 4) tunnel.send(packet, length)
                traffic.up.addAndGet(length.toLong())
            }
        } catch (_: ErrnoException) {
        } catch (_: InterruptedIOException) {
        }
        synchronized(this) { closed = true }
        try { file.close() } catch (_: IOException) { }
        for (end in wake) try { Os.close(end) } catch (_: ErrnoException) { }
    }

    private fun poll(what: FileDescriptor) = StructPollfd().apply { fd = what; events = OsConstants.POLLIN.toShort() }

    fun close(): Unit = synchronized(this) {
        if (closed) return
        closed = true
        try { Os.write(wake[1], byteArrayOf(1), 0, 1) } catch (_: ErrnoException) { } catch (_: InterruptedIOException) { }
    }

    companion object {
        /** Null if Android has given the VPN to another app. */
        fun open(service: VpnConnection, tunnel: Tunnel, traffic: Traffic): AndroidLink? {
            val file = service.takeTraffic(tunnel) ?: return null
            return AndroidLink(file, tunnel, traffic).apply { start() }
        }
    }
}
