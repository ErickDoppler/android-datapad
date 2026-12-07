package com.example.datapad.files

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WildcardTest {

    private fun replace(text: String, search: String, with: String): String {
        val w = Wildcard(search)
        val out = StringBuilder()
        var from = 0
        for (m in w.find(text)) {
            out.append(text, from, m.start).append(w.replacement(m, with))
            from = m.end
        }
        return out.append(text, from, text.length).toString()
    }

    @Test
    fun theExampleFromTheRequest() {
        val text = "the Company 12\nacme company-12\nno match 12\n"
        assertEquals("XXno match 12\n", replace(text, "*company?12\\n", "X"))
        assertEquals("the firm 99\nacme firm-99\nno match 12\n", replace(text, "*company?12\\n", "*firm?99\\n"))
    }

    @Test
    fun wildcardsStayOnOneLine() {
        assertEquals(0, Wildcard("a*b").find("a\nb").size)
        assertEquals(0, Wildcard("a?b").find("a\nb").size)
        // The shortest run in the middle, the rest of the line at the end.
        assertEquals("[]b", replace("axxbb", "a*b", "[]"))
        assertEquals("key=", replace("key=value", "=*", "="))
    }

    @Test
    fun literalsEscapesAndCrlf() {
        assertEquals("what", replace("what?", "what\\?", "what"))
        assertEquals("a*b", replace("axb", "x", "*"))
        assertEquals("1.5 (x)", replace("1+5 [x]", "+5 [x]", ".5 (x)"))
        assertEquals("one two", replace("one\r\ntwo", "\\n", " "))
        assertEquals("one two", replace("one\ntwo", "\\n", " "))
        assertEquals("end;\r\n", replace("end\r\n", "end*", "end*;"))
        assertEquals(1, Wildcard("привет").find("ПРИВЕТ").size)
        assertEquals(0, Wildcard("привет", ignoreCase = false).find("ПРИВЕТ").size)
        assertEquals(0, Wildcard("").find("anything").size)
    }

    @Test
    fun hexPatterns() {
        val w = Wildcard(hexPattern("0D 0A ?? 41")!!, ignoreCase = false, raw = true)
        val bytes = byteArrayOf(1, 13, 10, 10, 65, 2)
        val m = w.find(RawBytes.decode(bytes)).single()
        assertEquals(1, m.start)
        assertArrayEquals(byteArrayOf(0x42, 10), RawBytes.encode(w.replacement(m, hexPattern("42 ??")!!)))
        // 0A alone does not take the 0D with it.
        assertEquals(2, Wildcard(hexPattern("0A")!!, false, raw = true).find(RawBytes.decode(bytes)).first().start)
        assertEquals("\\*\\?\\\\", hexPattern("2A 3F 5C"))
        assertNull(hexPattern("0"))
        assertNull(hexPattern("zz"))
    }
}
