package com.example.datapad.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

class ShareListTest {

    /** A NetrShareEnum reply stub, laid out as NDR does it. */
    private class Stub {
        val b = ByteArrayOutputStream()
        fun u32(v: Int) = apply { for (k in 0..3) b.write(v shr (8 * k)) }
        fun string(s: String) = apply {
            val n = s.length + 1
            u32(n).u32(0).u32(n)
            b.write((s + "\u0000").toByteArray(Charsets.UTF_16LE))
            if (n % 2 != 0) { b.write(0); b.write(0) }
        }
    }

    private fun reply(result: Int, vararg shares: Triple<String, Int, String>): ByteArray {
        val s = Stub().u32(1).u32(1).u32(0x20000).u32(shares.size).u32(0x20004).u32(shares.size)
        for ((i, share) in shares.withIndex()) s.u32(0x20008 + i * 8).u32(share.second).u32(0x2000C + i * 8)
        for (share in shares) s.string(share.first).string(share.third)
        return s.u32(shares.size).u32(0x30000).u32(0).u32(result).b.toByteArray()
    }

    @Test fun readsNamesAndHidesWhatIsNotAFolder() {
        val got = ShareList.parse(reply(0, Triple("docs", 0, "Papers"), Triple("C$", 0x80000000.toInt(), ""),
            Triple("Printer", 1, "ab"), Triple("медиа", 0, ""), Triple("IPC$", 0x80000003.toInt(), "IPC")))
        assertEquals(5, got.size)
        assertEquals("Papers", got[0].remark)
        assertEquals(listOf("docs", "медиа"), got.filter { it.browsable }.map { it.name })
    }

    @Test fun refusalIsAnError() {
        assertThrows(IOException::class.java) { ShareList.parse(reply(5)) }
        assertThrows(IOException::class.java) { ShareList.parse(byteArrayOf(1, 0, 0, 0)) }
    }

    @Test fun requestsAreWellFormed() {
        for (pdu in listOf(ShareList.bind(), ShareList.request("nas"), ShareList.request("host"))) {
            assertEquals(pdu.size, ShareList.fragmentLength(pdu))
            assertEquals(true, ShareList.isLast(pdu))
            assertEquals(0, pdu.size % 4)
        }
        assertEquals(72, ShareList.bind().size)
        assertEquals(15, ShareList.request("nas")[22].toInt())
    }
}
