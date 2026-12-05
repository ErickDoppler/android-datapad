package com.example.datapad.text

/**
 * The notepad's text and cursor, with soft wrapping to a column count for
 * moving up and down. Pure: unit-tested.
 *
 * Lines wrap at the last space that fits, or hard at the column limit when a
 * word is longer than the line. The cursor is an index into the text.
 */
class TextBuffer(text: String = "") {

    private val sb = StringBuilder(text)

    var cursor = sb.length
        private set

    val text: String get() = sb.toString()
    val length: Int get() = sb.length

    /** One wrapped line: [start, end) of the text, without its newline. */
    data class Line(val start: Int, val end: Int)

    fun set(text: String) {
        sb.setLength(0)
        sb.append(text)
        cursor = sb.length
    }

    fun moveTo(i: Int) {
        cursor = i.coerceIn(0, sb.length)
    }

    fun insert(s: String) {
        sb.insert(cursor, s)
        cursor += s.length
    }

    fun backspace() {
        if (cursor == 0) return
        sb.deleteCharAt(cursor - 1)
        cursor--
    }

    fun delete() {
        if (cursor < sb.length) sb.deleteCharAt(cursor)
    }

    fun left() { if (cursor > 0) cursor-- }
    fun right() { if (cursor < sb.length) cursor++ }

    /** The visual lines at [cols] characters a line. Always at least one. */
    fun wrap(cols: Int): List<Line> {
        val w = cols.coerceAtLeast(1)
        val out = ArrayList<Line>()
        var i = 0
        val n = sb.length
        while (true) {
            val nl = sb.indexOf("\n", i).let { if (it < 0) n else it }
            // Lay out [i, nl) in pieces of at most w.
            var s = i
            while (nl - s > w) {
                var cut = -1
                for (k in s + w downTo s + 1) if (sb[k - 1] == ' ') { cut = k; break }
                if (cut < 0) cut = s + w
                out += Line(s, cut)
                s = cut
            }
            out += Line(s, nl)
            if (nl >= n) break
            i = nl + 1
        }
        return out
    }

    /** Which wrapped line and column the cursor is on. */
    fun cursorRowCol(lines: List<Line>): Pair<Int, Int> {
        for ((r, l) in lines.withIndex()) {
            val next = lines.getOrNull(r + 1)
            // At a wrap point the cursor belongs to the next line, unless that one starts after a newline.
            val endsHere = if (next != null && next.start == l.end) cursor < l.end else cursor <= l.end
            if (cursor >= l.start && endsHere) return r to cursor - l.start
        }
        val last = lines.size - 1
        return last to cursor - lines[last].start
    }

    /** The index at row [row], column [col] of the wrapped [lines], clamped to that line. */
    fun indexAt(lines: List<Line>, row: Int, col: Int): Int {
        val l = lines[row.coerceIn(0, lines.size - 1)]
        return (l.start + col.coerceAtLeast(0)).coerceAtMost(l.end)
    }

    /** Up or down [dRows] wrapped lines, keeping the column where it can. */
    fun vertical(cols: Int, dRows: Int) {
        val lines = wrap(cols)
        val (r, c) = cursorRowCol(lines)
        cursor = indexAt(lines, r + dRows, c)
    }

    fun home(cols: Int) {
        val lines = wrap(cols)
        cursor = lines[cursorRowCol(lines).first].start
    }

    fun end(cols: Int) {
        val lines = wrap(cols)
        cursor = lines[cursorRowCol(lines).first].end
    }
}
