package com.example.datapad.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VtScreenTest {

    private fun screen(cols: Int = 20, rows: Int = 5) = VtScreen(cols, rows)
    private fun VtScreen.put(s: String) = feed(s.toByteArray(Charsets.UTF_8))

    @Test
    fun plainTextAndNewlines() {
        val v = screen()
        v.put("hello\r\nworld")
        assertEquals("hello\nworld", v.screenText())
        assertEquals(5, v.cx)
        assertEquals(1, v.cy)
    }

    @Test
    fun wrapsAtTheRightEdgeOnlyWhenTheNextCharComes() {
        val v = screen(5, 3)
        v.put("abcde")
        assertEquals(0, v.cy) // the cursor waits on the last column
        v.put("f")
        assertEquals("abcde\nf", v.screenText())
    }

    @Test
    fun scrollingPushesTheTopLineIntoScrollback() {
        val v = screen(10, 3)
        v.put("1\r\n2\r\n3\r\n4")
        assertEquals("2\n3\n4", v.screenText())
        assertEquals(1, v.scrollbackLines)
        assertEquals("1", String(v.line(0).ch).trim())
    }

    @Test
    fun cursorMovementAndErase() {
        val v = screen(10, 3)
        v.put("abcdef")
        v.put("\u001B[3D") // back three
        v.put("X")
        assertEquals("abcXef", v.rowText(0))
        v.put("\u001B[K") // erase to end of line
        assertEquals("abcX", v.rowText(0))
        v.put("\u001B[2;4H*") // row 2, column 4
        assertEquals("   *", v.rowText(1))
        v.put("\u001B[2J")
        assertEquals("", v.screenText())
    }

    @Test
    fun backspaceOverwritesAndTabGoesToTheNextStop() {
        val v = screen(20, 2)
        v.put("ab\bX\tY")
        assertEquals("aX      Y", v.rowText(0))
    }

    @Test
    fun colours() {
        val v = screen()
        v.put("\u001B[1;31mR\u001B[0mP\u001B[38;5;196mA\u001B[48;2;0;255;0mB\u001B[7mC")
        val l = v.line(0)
        assertEquals(1, VtScreen.fg(l.at[0]))
        assertTrue(l.at[0] and VtScreen.BOLD != 0)
        assertEquals(VtScreen.DEFAULT, l.at[1])
        assertEquals(196, VtScreen.fg(l.at[2]))
        assertEquals(VtScreen.nearest(0, 255, 0), VtScreen.bg(l.at[3]))
        assertTrue(l.at[4] and VtScreen.REVERSE != 0)
    }

    @Test
    fun scrollRegionKeepsTheLinesOutsideIt() {
        val v = screen(10, 5)
        v.put("H\r\n1\r\n2\r\n3\r\nF")
        v.put("\u001B[2;4r") // region rows 2..4
        v.put("\u001B[4;1H\n") // a linefeed on the region's last row scrolls just the region
        assertEquals("H", v.rowText(0))
        assertEquals("2", v.rowText(1))
        assertEquals("3", v.rowText(2))
        assertEquals("", v.rowText(3))
        assertEquals("F", v.rowText(4))
        assertEquals(0, v.scrollbackLines)
    }

    @Test
    fun insertAndDeleteLinesAndChars() {
        val v = screen(10, 4)
        v.put("a\r\nb\r\nc")
        v.put("\u001B[2;1H\u001B[L") // insert a line at row 2
        assertEquals("a\n\nb\nc", v.screenText())
        v.put("\u001B[M") // delete it again
        assertEquals("a\nb\nc", v.screenText())
        v.put("\u001B[1;1Hxyz\u001B[1;2H\u001B[P")
        assertEquals("xz", v.rowText(0))
        v.put("\u001B[@")
        assertEquals("x z", v.rowText(0))
    }

    @Test
    fun alternateScreenIsLeftAsItWasFound() {
        val v = screen(10, 3)
        v.put("prompt$ ")
        v.put("\u001B[?1049h")
        assertTrue(v.alternate)
        assertEquals("", v.screenText())
        v.put("nano")
        v.put("\u001B[?1049l")
        assertFalse(v.alternate)
        assertEquals("prompt$", v.rowText(0))
        assertEquals(8, v.cx)
    }

    @Test
    fun statusReportsAreAnswered() {
        val v = screen(10, 3)
        val got = ArrayList<String>()
        v.onReply = { got += String(it) }
        v.put("ab\r\nc\u001B[6n\u001B[c")
        assertEquals(listOf("\u001B[2;2R", "\u001B[?1;2c"), got)
    }

    @Test
    fun cursorKeyModeAndVisibility() {
        val v = screen()
        assertFalse(v.appCursorKeys)
        v.put("\u001B[?1h\u001B[?25l")
        assertTrue(v.appCursorKeys)
        assertFalse(v.cursorVisible)
        v.put("\u001B[?1l\u001B[?25h")
        assertFalse(v.appCursorKeys)
        assertTrue(v.cursorVisible)
    }

    @Test
    fun utf8AcrossChunksAndTheLineDrawingSet() {
        val v = screen()
        val bytes = "é€".toByteArray(Charsets.UTF_8)
        v.feed(bytes, 0, 1) // half of é
        v.feed(bytes, 1, bytes.size - 1)
        assertEquals("é€", v.rowText(0))
        v.put("\r\n\u001B(0lqk\u001B(B lqk")
        assertEquals("┌─┐ lqk", v.rowText(1))
    }

    @Test
    fun otherEscapeSequencesAreSwallowed() {
        val v = screen()
        v.put("\u001B]0;title\u0007ok\u001B[?2004h\u001B=\u001B[5 qx")
        assertEquals("okx", v.rowText(0))
    }

    @Test
    fun resizeKeepsTheCursorRowAndTheText() {
        val v = screen(10, 4)
        v.put("1\r\n2\r\n3\r\n4")
        v.resize(8, 2)
        assertEquals("3\n4", v.screenText())
        assertEquals(1, v.cy)
        v.resize(12, 4)
        assertEquals(12, v.cols)
        assertEquals("3\n4", v.screenText())
    }

    @Test
    fun theLineDrawingTableHasAGlyphForEveryCode() {
        // Codes 0x5F..0x7E: a short table would throw when a program draws a box.
        val v = screen(40, 2)
        v.put("(0" + (0x5F..0x7E).map { it.toChar() }.joinToString(""))
        val drawn = String(v.line(0).ch, 0, 32)
        assertFalse(drawn.any { it in 'a'..'z' || it in 'A'..'Z' })
        assertTrue(drawn.contains('┼'))
    }
}
