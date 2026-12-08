package com.example.datapad.files

import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Asking a server for its shares: the NetrShareEnum call of [MS-SRVS], spoken
 * as DCE/RPC over the `srvsvc` pipe. smbj carries the bytes; building and
 * reading them is done here, so no second library is needed. Pure, tested.
 */
object ShareList {

    private const val REQUEST = 0
    private const val RESPONSE = 2
    private const val BIND = 11
    private const val BIND_ACK = 12
    private const val FIRST_AND_LAST = 3
    private const val LAST = 2
    private const val HEADER = 16

    /** Presents the srvsvc interface, version 3.0, in plain NDR. */
    fun bind(): ByteArray {
        val b = Out()
        b.u16(4280) // largest fragment sent
        b.u16(4280) // and received
        b.u32(0) // a new association
        b.u32(1) // one context
        b.u16(0)
        b.u16(1) // with one transfer syntax
        b.uuid("4b324fc8-1670-01d3-1278-5a47bf6ee188")
        b.u32(3)
        b.uuid("8a885d04-1ceb-11c9-9fe8-08002b104860")
        b.u32(2)
        return pdu(BIND, 1, b.bytes())
    }

    fun checkBind(reply: ByteArray) {
        if (reply.size < HEADER || reply[2].toInt() != BIND_ACK) throw IOException("THE SERVER WILL NOT LIST ITS SHARES")
    }

    /** NetrShareEnum at level 1: name, type and remark of each share. */
    fun request(host: String): ByteArray {
        val stub = Out()
        stub.u32(0x20000) // a server name follows
        stub.string("\\\\$host")
        stub.u32(1) // level
        stub.u32(1) // which arm of the union
        stub.u32(0x20004) // the container follows
        stub.u32(0) // no entries going in
        stub.u32(0) // and no buffer
        stub.u32(-1) // as long a reply as it likes
        stub.u32(0x20008)
        stub.u32(0) // from the start
        val s = stub.bytes()
        val body = Out()
        body.u32(s.size)
        body.u16(0) // context
        body.u16(15) // NetrShareEnum
        body.raw(s)
        return pdu(REQUEST, 2, body.bytes())
    }

    private fun pdu(type: Int, call: Int, body: ByteArray): ByteArray {
        val o = Out()
        o.raw(byteArrayOf(5, 0, type.toByte(), FIRST_AND_LAST.toByte(), 0x10, 0, 0, 0))
        o.u16(HEADER + body.size)
        o.u16(0) // no authentication of its own
        o.u32(call)
        o.raw(body)
        return o.bytes()
    }

    /** The bytes of the next fragment's length, once its header has arrived. */
    fun fragmentLength(header: ByteArray): Int = (header[8].toInt() and 0xFF) or ((header[9].toInt() and 0xFF) shl 8)

    /** Whether a fragment is the last of its reply. */
    fun isLast(fragment: ByteArray) = fragment[3].toInt() and LAST != 0

    /** The stub of one response fragment. */
    fun stubOf(fragment: ByteArray): ByteArray {
        if (fragment.size < HEADER + 8 || fragment[2].toInt() != RESPONSE) throw IOException("THE SERVER WILL NOT LIST ITS SHARES")
        return fragment.copyOfRange(HEADER + 8, fragment.size)
    }

    class Share(val name: String, val type: Int, val remark: String) {
        /** A folder share meant to be seen: not a printer, a pipe or an administrator's own. */
        val browsable: Boolean get() = type == 0 && !name.endsWith("$")
    }

    /** The shares in the joined stubs of a NetrShareEnum reply. */
    fun parse(stub: ByteArray): List<Share> {
        try {
            val i = In(stub)
            i.u32() // level
            i.u32() // arm
            var shares = emptyList<Share>()
            if (i.u32() != 0) {
                val count = i.u32()
                if (i.u32() != 0) {
                    i.u32() // how many the array holds
                    if (count < 0 || count > stub.size / 12) throw IOException("A DAMAGED SHARE LIST")
                    val heads = List(count) { Triple(i.u32(), i.u32(), i.u32()) }
                    shares = heads.map { (name, type, remark) ->
                        val n = if (name != 0) i.string() else ""
                        val r = if (remark != 0) i.string() else ""
                        Share(n, type, r)
                    }
                }
            }
            // What follows: the total, the resume handle and the call's own result.
            i.u32()
            if (i.u32() != 0) i.u32()
            val result = i.u32()
            if (result == 5) throw IOException("ACCESS DENIED")
            if (result != 0 && result != MORE_DATA) throw IOException("THE SERVER REFUSED: ERROR $result")
            return shares
        } catch (e: IndexOutOfBoundsException) {
            throw IOException("A DAMAGED SHARE LIST")
        }
    }

    private const val MORE_DATA = 234

    private class Out {
        private val b = ByteArrayOutputStream()
        fun raw(x: ByteArray) = b.write(x)
        fun u16(v: Int) {
            b.write(v)
            b.write(v shr 8)
        }
        fun u32(v: Int) {
            u16(v)
            u16(v shr 16)
        }
        /** A UUID as RPC writes it: the first three parts little-endian. */
        fun uuid(s: String) {
            val p = s.split('-')
            u32(p[0].toLong(16).toInt())
            u16(p[1].toInt(16))
            u16(p[2].toInt(16))
            for (part in p.drop(3)) for (k in part.indices step 2) b.write(part.substring(k, k + 2).toInt(16))
        }
        /** A conformant varying string with its closing zero, padded to four bytes. */
        fun string(s: String) {
            val n = s.length + 1
            u32(n)
            u32(0)
            u32(n)
            raw(s.toByteArray(Charsets.UTF_16LE))
            u16(0)
            if (n % 2 != 0) u16(0)
        }
        fun bytes(): ByteArray = b.toByteArray()
    }

    private class In(private val b: ByteArray) {
        private var at = 0
        fun u32(): Int {
            var v = 0
            for (k in 3 downTo 0) v = (v shl 8) or (b[at + k].toInt() and 0xFF)
            at += 4
            return v
        }
        fun string(): String {
            u32() // room
            u32() // offset
            val n = u32()
            if (n < 0 || n > (b.size - at) / 2) throw IOException("A DAMAGED SHARE LIST")
            val s = String(b, at, n * 2, Charsets.UTF_16LE)
            at += n * 2 + if (n % 2 != 0) 2 else 0
            return s.trimEnd('\u0000')
        }
    }
}
