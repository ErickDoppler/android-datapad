package com.example.datapad.ssh

import java.io.ByteArrayOutputStream
import java.math.BigInteger

/** Anything that goes wrong with a connection, worded for the screen (RFC 4251 types below). */
class SshException(message: String) : Exception(message)

/** Builds an SSH message: the data types of RFC 4251 section 5. */
class SshOut {
    private val b = ByteArrayOutputStream()

    fun byte(v: Int) = apply { b.write(v) }
    fun bool(v: Boolean) = byte(if (v) 1 else 0)

    fun u32(v: Long) = apply {
        b.write((v shr 24).toInt() and 0xFF)
        b.write((v shr 16).toInt() and 0xFF)
        b.write((v shr 8).toInt() and 0xFF)
        b.write(v.toInt() and 0xFF)
    }

    fun u32(v: Int) = u32(v.toLong() and 0xFFFFFFFFL)

    fun raw(a: ByteArray, off: Int = 0, len: Int = a.size - off) = apply { b.write(a, off, len) }

    fun string(a: ByteArray, off: Int = 0, len: Int = a.size - off) = apply {
        u32(len)
        raw(a, off, len)
    }

    fun string(s: String) = string(s.toByteArray(Charsets.UTF_8))

    /** A multiple precision integer: two's complement, big-endian, no redundant leading byte; zero is empty. */
    fun mpint(v: BigInteger) = string(if (v.signum() == 0) ByteArray(0) else v.toByteArray())

    fun nameList(l: List<String>) = string(l.joinToString(","))

    fun toByteArray(): ByteArray = b.toByteArray()
}

/** Reads an SSH message. Reading past the end is a protocol error, not a crash. */
class SshIn(private val d: ByteArray, private var p: Int = 0, private val end: Int = d.size) {

    val remaining: Int get() = end - p

    private fun need(n: Int) {
        if (n < 0 || p + n > end) throw SshException("MALFORMED PACKET FROM SERVER")
    }

    fun byte(): Int {
        need(1)
        return d[p++].toInt() and 0xFF
    }

    fun bool(): Boolean = byte() != 0

    fun u32(): Long {
        need(4)
        val v = ((d[p].toLong() and 0xFF) shl 24) or ((d[p + 1].toLong() and 0xFF) shl 16) or
            ((d[p + 2].toLong() and 0xFF) shl 8) or (d[p + 3].toLong() and 0xFF)
        p += 4
        return v
    }

    fun int(): Int = u32().toInt()

    fun skip(n: Int) {
        need(n)
        p += n
    }

    fun bytes(n: Int): ByteArray {
        need(n)
        val r = d.copyOfRange(p, p + n)
        p += n
        return r
    }

    fun string(): ByteArray {
        val n = u32()
        if (n > remaining) throw SshException("MALFORMED PACKET FROM SERVER")
        return bytes(n.toInt())
    }

    fun str(): String = String(string(), Charsets.UTF_8)

    fun mpint(): BigInteger {
        val s = string()
        return if (s.isEmpty()) BigInteger.ZERO else BigInteger(s)
    }

    fun nameList(): List<String> {
        val s = str()
        return if (s.isEmpty()) emptyList() else s.split(',')
    }
}
