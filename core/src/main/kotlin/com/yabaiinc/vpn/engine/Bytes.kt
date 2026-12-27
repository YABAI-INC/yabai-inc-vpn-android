package com.yabaiinc.vpn.engine

import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** A page while it arrives. */
class Bytes {
    private var data = ByteArray(8192)
    var size = 0
        private set
    private var searched = 0

    operator fun plusAssign(more: ByteArray) = add(more, more.size)

    fun add(more: ByteArray, length: Int) {
        if (size + length > data.size) data = data.copyOf(maxOf(data.size * 2, size + length))
        more.copyInto(data, size, 0, length)
        size += length
    }

    /** Looks only at what is new since the last question, and a little before it. */
    fun has(pattern: Regex): Boolean {
        val from = maxOf(0, searched - 300)
        searched = size
        return pattern.containsMatchIn(String(data, from, size - from, Charsets.ISO_8859_1))
    }

    fun drop(count: Int) {
        data.copyInto(data, 0, count, size)
        size -= count
    }

    fun take(count: Int): ByteArray = data.copyOf(count).also { drop(count) }

    fun lineEnd(from: Int = 0): Int = (from until size - 1).firstOrNull { data[it] == CR && data[it + 1] == LF } ?: -1

    fun headEnd(): Int = (0 until size - 3).firstOrNull {
        data[it] == CR && data[it + 1] == LF && data[it + 2] == CR && data[it + 3] == LF } ?: -1

    fun latin(length: Int = size) = String(data, 0, length, Charsets.ISO_8859_1)

    fun toByteArray(): ByteArray = data.copyOf(size)

    private companion object {
        const val CR = '\r'.code.toByte()
        const val LF = '\n'.code.toByte()
    }
}

/** Unpacks a gzip file piece by piece, as it arrives. */
class Gunzip {
    private val inflater = Inflater(true)
    private var head: ByteArray? = ByteArray(0)
    private val buffer = ByteArray(1 shl 15)

    fun unpack(piece: ByteArray, into: Bytes) {
        val start = head
        if (start == null) return inflate(piece, 0, into)
        val all = start + piece
        val at = headLength(all)
        if (at < 0) {
            head = all
            return
        }
        head = null
        inflate(all, at, into)
    }

    private fun inflate(data: ByteArray, from: Int, into: Bytes) {
        if (inflater.finished()) return
        inflater.setInput(data, from, data.size - from)
        while (true) {
            val count = inflater.inflate(buffer)
            if (count == 0) return
            into.add(buffer, count)
        }
    }

    private fun headLength(data: ByteArray): Int {
        if (data.size < 10) return -1
        if (data[0] != 0x1f.toByte() || data[1] != 0x8b.toByte()) throw DataFormatException("not gzip")
        val flags = data[3].toInt()
        var at = 10
        if (flags and 4 != 0) {
            if (data.size < at + 2) return -1
            at += 2 + (data[at].toInt() and 0xFF) + (data[at + 1].toInt() and 0xFF shl 8)
        }
        for (flag in listOf(8, 16)) if (flags and flag != 0) { // A name and a comment, each ending with 0.
            while (at < data.size && data[at] != 0.toByte()) at++
            at++
        }
        if (flags and 2 != 0) at += 2
        return if (data.size < at) -1 else at
    }
}
