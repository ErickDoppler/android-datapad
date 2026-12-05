package com.example.datapad.text

import java.util.Locale

/**
 * The serial terminal's screen: received bytes become lines the way a plain
 * dumb terminal shows them. Pure: unit-tested.
 *
 *  - TEXT: LF starts a new line, CR returns to the line's start (so CR LF and
 *    lone LF both read right, and a CR-only progress line overwrites itself),
 *    BS steps back, TAB goes to the next multiple of 8, ANSI escape sequences
 *    are dropped, any other control byte or byte over 0x7E shows as a dot.
 *    Bytes are taken as Latin-1: a serial line has no agreed encoding.
 *  - HEX: every byte as two hex digits, 16 to a line.
 *
 * Keeps the last [maxLines]. Not thread-safe: the tool feeds it under a lock.
 */
class TermBuffer(private val maxLines: Int = 1000) {

    var hex = false
        set(v) {
            if (field != v) { field = v; breakLine() }
        }

    private val lines = ArrayDeque<StringBuilder>().apply { add(StringBuilder()) }
    private var col = 0
    private var hexCount = 0

    /** 0 normal, 1 after ESC, 2 inside a CSI sequence. */
    private var esc = 0

    /** Bumps on every change, so a view knows to redraw. */
    var version = 0L
        private set

    fun lines(): List<String> = lines.map { it.toString() }

    val lineCount: Int get() = lines.size

    fun clear() {
        lines.clear()
        lines.add(StringBuilder())
        col = 0
        hexCount = 0
        esc = 0
        version++
    }

    fun feed(b: ByteArray, off: Int = 0, len: Int = b.size) {
        for (i in off until off + len) put(b[i].toInt() and 0xFF)
        version++
    }

    /** A line of our own (a status note), on a line by itself. */
    fun note(text: String) {
        breakLine()
        lines.last().append(text)
        newLine()
        version++
    }

    /** [note], unless that same note is already the last thing on screen (one per burst of typing). */
    fun noteOnce(text: String) {
        val n = lines.size
        if (n >= 2 && lines[n - 1].isEmpty() && lines[n - 2].toString() == text) return
        note(text)
    }

    private fun cur() = lines.last()

    /** Ends the current line only if it has something on it. */
    private fun breakLine() {
        if (cur().isNotEmpty()) newLine()
    }

    private fun newLine() {
        lines.add(StringBuilder())
        while (lines.size > maxLines) lines.removeFirst()
        col = 0
        hexCount = 0
    }

    private fun put(v: Int) {
        if (hex) {
            if (hexCount == 16) newLine()
            if (hexCount > 0) cur().append(' ')
            cur().append(String.format(Locale.US, "%02X", v))
            hexCount++
            return
        }
        when (esc) {
            1 -> { esc = if (v == '['.code) 2 else 0; return }
            2 -> { if (v in 0x40..0x7E) esc = 0; return }
        }
        when (v) {
            0x1B -> esc = 1
            0x0A -> { newLine() }
            0x0D -> col = 0
            0x08 -> if (col > 0) col--
            0x09 -> { val to = (col / 8 + 1) * 8; while (col < to) write(' ') }
            0x00, 0x07 -> Unit // NUL and BEL show nothing
            else -> write(if (v in 0x20..0x7E) v.toChar() else '·')
        }
    }

    private fun write(ch: Char) {
        val l = cur()
        if (col < l.length) l.setCharAt(col, ch) else l.append(ch)
        col++
    }
}
