package com.yabaiinc.vpn.engine

import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Encrypts and decrypts what goes through the tunnel. Sending and receiving may be on two threads. */
class DataKeys(secrets: ByteArray, cipher: String, auth: String, keyId: Int, peer: Int) {
    private val sealed = cipher.endsWith("GCM")
    private val head = if (peer == NO_PEER) byteArrayOf((DATA_V1 shl 3 or keyId).toByte()) else byteArrayOf(
        (DATA_V2 shl 3 or keyId).toByte(), (peer shr 16).toByte(), (peer shr 8).toByte(), peer.toByte())
    private val out: Way
    private val back: Way
    private val random = SecureRandom()
    private val outLock = Any()
    private val backLock = Any()
    private var number = 0
    private var newest = 0L
    private var seen = 0L // One bit for each of the 64 packets before the newest one.

    init {
        val size = Profile.CIPHERS.getValue(cipher)
        out = Way(secrets, 0, size, auth)
        back = Way(secrets, 128, size, auth)
    }

    private inner class Way(secrets: ByteArray, at: Int, size: Int, auth: String) {
        val key = SecretKeySpec(secrets, at, size, "AES")
        val cipher: Cipher = Cipher.getInstance(if (sealed) "AES/GCM/NoPadding" else "AES/CBC/PKCS5Padding")
        val mac: Mac? = if (sealed) null else Mac.getInstance("Hmac$auth").apply {
            init(SecretKeySpec(secrets, at + 64, macLength, "Hmac$auth"))
        }
        val nonce = ByteArray(12).also { secrets.copyInto(it, 4, at + 64, at + 72) }
    }

    fun seal(data: ByteArray, from: Int = 0, length: Int = data.size - from): ByteArray = synchronized(outLock) {
        number++
        if (sealed) {
            val packet = ByteArray(head.size + 4 + 16 + length)
            head.copyInto(packet)
            packet.putInt(head.size, number)
            out.nonce.putInt(0, number)
            out.cipher.init(Cipher.ENCRYPT_MODE, out.key, GCMParameterSpec(128, out.nonce))
            // An older kind of packet has no protected head.
            if (head.size == 4) out.cipher.updateAAD(head)
            out.cipher.updateAAD(packet, head.size, 4)
            val text = out.cipher.doFinal(data, from, length)
            text.copyInto(packet, head.size + 4, length)
            text.copyInto(packet, head.size + 20, 0, length)
            return packet
        }
        val plain = ByteArray(4 + length)
        plain.putInt(0, number)
        data.copyInto(plain, 4, from, from + length)
        val iv = ByteArray(16).also(random::nextBytes)
        out.cipher.init(Cipher.ENCRYPT_MODE, out.key, IvParameterSpec(iv))
        val text = out.cipher.doFinal(plain)
        val mac = out.mac!!
        mac.update(iv)
        val tag = mac.doFinal(text)
        return head + tag + iv + text
    }

    /** What a packet contains, or null if it is not genuine or has been here before. */
    fun open(packet: ByteArray): ByteArray? = synchronized(backLock) {
        val start = if (packet[0].toInt() and 0xFF shr 3 == DATA_V2) 4 else 1
        try {
            if (sealed) {
                if (packet.size < start + 20) return null
                packet.copyInto(back.nonce, 0, start, start + 4)
                back.cipher.init(Cipher.DECRYPT_MODE, back.key, GCMParameterSpec(128, back.nonce))
                if (start == 4) back.cipher.updateAAD(packet, 0, 4)
                back.cipher.updateAAD(packet, start, 4)
                val turned = ByteArray(packet.size - start - 4)
                packet.copyInto(turned, 0, start + 20)
                packet.copyInto(turned, turned.size - 16, start + 4, start + 20)
                val plain = back.cipher.doFinal(turned)
                return if (isNew(packet.getInt(start))) plain else null
            }
            val mac = back.mac!!
            val body = start + mac.macLength
            if (packet.size < body + 32 || (packet.size - body) % 16 != 0) return null
            mac.update(packet, body, packet.size - body)
            if (!MessageDigest.isEqual(mac.doFinal(), packet.copyOfRange(start, body))) return null
            back.cipher.init(Cipher.DECRYPT_MODE, back.key, IvParameterSpec(packet, body, 16))
            val plain = back.cipher.doFinal(packet, body + 16, packet.size - body - 16)
            return if (plain.size >= 4 && isNew(plain.getInt(0))) plain.copyOfRange(4, plain.size) else null
        } catch (_: GeneralSecurityException) {
            return null
        }
    }

    private fun isNew(id: Int): Boolean {
        val number = id.toLong() and 0xFFFFFFFFL
        val behind = newest - number
        when {
            behind < 0 -> {
                seen = if (-behind >= 64) 1 else (seen shl (-behind).toInt()) or 1
                newest = number
            }
            behind >= 64 || seen ushr behind.toInt() and 1L != 0L -> return false
            else -> seen = seen or (1L shl behind.toInt())
        }
        return true
    }

    companion object {
        const val DATA_V1 = 6
        const val DATA_V2 = 9
        const val NO_PEER = 0xFFFFFF

        /** The TLS 1.0 pseudo-random function, which OpenVPN derives its keys with. */
        fun prf(secret: ByteArray, label: String, seed: ByteArray, length: Int): ByteArray {
            fun hash(kind: String, part: ByteArray): ByteArray {
                val mac = Mac.getInstance(kind).apply { init(SecretKeySpec(part, kind)) }
                val text = label.toByteArray() + seed
                var block = text
                var output = ByteArray(0)
                while (output.size < length) {
                    block = mac.doFinal(block)
                    output += mac.doFinal(block + text)
                }
                return output
            }
            val half = (secret.size + 1) / 2
            val md5 = hash("HmacMD5", secret.copyOf(half))
            val sha = hash("HmacSHA1", secret.copyOfRange(secret.size - half, secret.size))
            return ByteArray(length) { (md5[it].toInt() xor sha[it].toInt()).toByte() }
        }
    }
}

fun ByteArray.putInt(at: Int, value: Int) {
    this[at] = (value shr 24).toByte()
    this[at + 1] = (value shr 16).toByte()
    this[at + 2] = (value shr 8).toByte()
    this[at + 3] = value.toByte()
}

fun ByteArray.putShort(at: Int, value: Int) {
    this[at] = (value shr 8).toByte()
    this[at + 1] = value.toByte()
}

fun ByteArray.getInt(at: Int): Int = (getShort(at) shl 16) or getShort(at + 2)

fun ByteArray.getShort(at: Int): Int = (this[at].toInt() and 0xFF shl 8) or (this[at + 1].toInt() and 0xFF)
