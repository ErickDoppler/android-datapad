package com.example.datapad.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.random.Random

class DocTest {

    private fun doc(s: String) = Doc(ArraySource(s.toByteArray()))
    private fun Doc.text() = String(ByteArrayOutputStream().also { writeTo(it) }.toByteArray())

    private fun starts(r: Rows) = (0 until r.count).map { r.start(it) }

    @Test
    fun editsMatchAPlainString() {
        val random = Random(7)
        var model = "line one\nline two\nthe third\n"
        val d = doc(model)
        val rows = Rows.of(d, 8, false)
        assertFalse(d.dirty)
        repeat(1500) {
            val a = random.nextInt(model.length + 1)
            val b = (a + random.nextInt(6)).coerceAtMost(model.length)
            val with = List(random.nextInt(6)) { "ab\n \t"[random.nextInt(5)] }.joinToString("")
            model = model.substring(0, a) + with + model.substring(b)
            d.splice(a.toLong(), b.toLong(), with.toByteArray())
            rows.update(d, a.toLong(), b.toLong(), with.length)
            assertEquals(model, d.text())
            assertEquals("after $it: ${model.replace("\n", "|")}", starts(Rows.of(d, 8, false)), starts(rows))
        }
        assertTrue(d.dirty)
    }

    @Test
    fun manyEditsAtOnce() {
        val d = doc("aaa-bbb-ccc")
        d.apply(listOf(Doc.Edit(0, 3, "1".toByteArray()), Doc.Edit(4, 7, ByteArray(0)), Doc.Edit(11, 11, "!".toByteArray())))
        assertEquals("1--ccc!", d.text())
        assertTrue(d.changed(0))
        assertFalse(d.changed(1))
    }

    @Test
    fun rowsBreakAtLinesAndWidth() {
        assertEquals(listOf(0L, 8L, 11L), starts(Rows.of(doc("abcdefghij\nk"), 8, false)))
        // Eight Cyrillic letters are sixteen bytes but one row.
        assertEquals(1, Rows.of(doc("абвгдежз\r\n"), 8, true).count)
        assertEquals(1, Rows.of(doc(""), 8, true).count)
    }

    private fun hits(d: Doc, pattern: String, from: Long = 0): List<Long> {
        val out = ArrayList<Long>()
        Search(d, Encoding.UTF8, Wildcard(pattern), 16).run(from) { out.add(it.from); true }
        return out
    }

    @Test
    fun searchFindsAcrossBlocks() {
        val text = (1..200).joinToString("") { "строка $it: ошибка кода ${it % 7}\r\n" }
        val d = doc(text)
        fun byte(i: Int) = text.substring(0, i).toByteArray().size.toLong()
        val wanted = Regex("кода 3").findAll(text).map { byte(it.range.first) }.toList()
        assertEquals(wanted, hits(d, "кода 3"))
        assertEquals(wanted.drop(1), hits(d, "кода 3", from = wanted[0] + 1))
        // Spanning two lines, whichever block the break falls in.
        val spanning = Regex("кода 3\r\nстрока").findAll(text).map { byte(it.range.first) }.toList()
        assertEquals(spanning, hits(d, "КОДА 3\\nстрока"))
        assertEquals(199, hits(d, "\\nстрока").size)
        // A line far longer than the block.
        assertEquals(listOf(5000L), hits(doc("x".repeat(5000) + "needle" + "y".repeat(5000)), "needle"))
        // Broken bytes before a match do not shift it.
        val broken = Doc(ArraySource(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "hit".toByteArray()))
        assertEquals(listOf(2L), hits(broken, "hit"))
    }

    @Test
    fun searchStopsWhenToldTo() {
        val d = doc("a\n".repeat(1000))
        var seen = 0
        Search(d, Encoding.UTF8, Wildcard("a"), 16).run(0) { seen++; seen < 3 }
        assertEquals(3, seen)
    }
}
