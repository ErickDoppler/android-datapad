package com.example.datapad.ssh

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The SSH binary packet protocol (RFC 4253 section 6): length, padding,
 * payload, MAC, each direction with its own cipher and sequence number, plain
 * until [enableOut] / [enableIn] switch it on after key exchange. Encrypt
 * then MAC is not offered, only the classic MAC-over-plaintext order with CTR
 * or CBC AES, which every server of the last twenty years speaks.
 *
 * Reading is for one thread, writing for one at a time: the caller locks.
 */
class SshTransport(private val input: InputStream, private val output: OutputStream) {

    private var seqIn = 0
    private var seqOut = 0
    private var dec: Cipher? = null
    private var macIn: Mac? = null
    private var macInLen = 0
    private var enc: Cipher? = null
    private var macOut: Mac? = null
    private val rnd = SecureRandom()

    // ------------------------------------------------------------ identification

    fun writeIdent(line: String) {
        output.write((line + "\r\n").toByteArray(Charsets.ISO_8859_1))
        output.flush()
    }

    /** The server's "SSH-2.0-..." line; text before it (a banner some servers send) is skipped. */
    fun readIdent(): String {
        for (n in 0 until 64) {
            val sb = StringBuilder()
            while (true) {
                val c = input.read()
                if (c < 0) throw SshException("SERVER CLOSED THE CONNECTION")
                if (c == '\n'.code) break
                if (c != '\r'.code) sb.append(c.toChar())
                if (sb.length > 255) throw SshException("NOT AN SSH SERVER")
            }
            val line = sb.toString()
            if (line.startsWith("SSH-")) {
                if (!line.startsWith("SSH-2.0-") && !line.startsWith("SSH-1.99-")) throw SshException("SERVER SPEAKS ONLY SSH 1: TOO OLD")
                return line
            }
        }
        throw SshException("NOT AN SSH SERVER")
    }

    // ------------------------------------------------------------ keys

    fun enableOut(c: CipherSpec, key: ByteArray, iv: ByteArray, m: MacSpec, macKey: ByteArray) {
        enc = cipher(c, key, iv, Cipher.ENCRYPT_MODE)
        macOut = mac(m, macKey)
    }

    fun enableIn(c: CipherSpec, key: ByteArray, iv: ByteArray, m: MacSpec, macKey: ByteArray) {
        dec = cipher(c, key, iv, Cipher.DECRYPT_MODE)
        macIn = mac(m, macKey)
        macInLen = m.len
    }

    private fun cipher(c: CipherSpec, key: ByteArray, iv: ByteArray, mode: Int): Cipher =
        Cipher.getInstance(c.transform).apply { init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv, 0, 16)) }

    private fun mac(m: MacSpec, key: ByteArray): Mac =
        Mac.getInstance(m.jca).apply { init(SecretKeySpec(key, m.jca)) }

    // ------------------------------------------------------------ packets

    private fun readFully(n: Int): ByteArray {
        val b = ByteArray(n)
        var got = 0
        while (got < n) {
            val r = input.read(b, got, n - got)
            if (r < 0) throw EOFException("CONNECTION CLOSED")
            got += r
        }
        return b
    }

    /** The next packet's payload (its message number first). */
    fun read(): ByteArray {
        val d = dec
        val bs = if (d == null) 8 else 16
        var first = readFully(bs)
        if (d != null) first = d.update(first)
        val len = ((first[0].toInt() and 0xFF) shl 24) or ((first[1].toInt() and 0xFF) shl 16) or
            ((first[2].toInt() and 0xFF) shl 8) or (first[3].toInt() and 0xFF)
        if (len < 12 || len > MAX_PACKET || (len + 4) % bs != 0) throw SshException("BAD PACKET FROM SERVER (WRONG KEYS?)")
        val packet = ByteArray(len + 4)
        first.copyInto(packet)
        if (len + 4 > bs) {
            var rest = readFully(len + 4 - bs)
            if (d != null) rest = d.update(rest)
            rest.copyInto(packet, bs)
        }
        val m = macIn
        if (m != null) {
            val tag = readFully(macInLen)
            m.update(u32(seqIn))
            m.update(packet)
            if (!MessageDigest.isEqual(tag, m.doFinal())) throw SshException("PACKET FAILED ITS MAC: CONNECTION TAMPERED OR KEYS WRONG")
        }
        seqIn++
        val pad = packet[4].toInt() and 0xFF
        if (pad < 4 || pad > len - 1) throw SshException("BAD PACKET FROM SERVER")
        return packet.copyOfRange(5, 4 + len - pad)
    }

    fun write(payload: ByteArray) {
        val e = enc
        val bs = if (e == null) 8 else 16
        var pad = bs - (5 + payload.size) % bs
        if (pad < 4) pad += bs
        val len = 1 + payload.size + pad
        val packet = ByteArray(4 + len)
        u32(len).copyInto(packet)
        packet[4] = pad.toByte()
        payload.copyInto(packet, 5)
        if (e != null) {
            val padding = ByteArray(pad)
            rnd.nextBytes(padding)
            padding.copyInto(packet, 5 + payload.size)
        }
        val m = macOut
        var tag: ByteArray? = null
        if (m != null) {
            m.update(u32(seqOut))
            m.update(packet)
            tag = m.doFinal()
        }
        seqOut++
        output.write(if (e != null) e.update(packet) else packet)
        if (tag != null) output.write(tag)
        output.flush()
    }

    private fun u32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

    companion object {
        const val MAX_PACKET = 262144
    }
}
