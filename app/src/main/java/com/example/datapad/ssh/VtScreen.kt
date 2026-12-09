package com.example.datapad.ssh

/**
 * A terminal screen for a remote shell: a grid of characters with colours
 * and styles that bytes from the server paint, the way xterm does for what
 * shells, editors (nano, vi) and ncurses programs (htop, raspi-config) ask of
 * it. Pure: no Android here, unit-tested.
 *
 * Handled: UTF-8 text, cursor movement, erase, insert and delete of lines and
 * characters, scroll regions, the alternate screen, save and restore of the
 * cursor, colours (16, 256 and 24-bit mapped to 256) with bold, underline
 * and reverse, the line-drawing character set, cursor-key mode, and the
 * status reports a program asks for. Ignored on purpose: mouse, titles,
 * bracketed paste, wide and combining characters.
 *
 * Not thread-safe: whoever feeds it and whoever draws it share one lock.
 */
class VtScreen(cols: Int, rows: Int, private val maxScrollback: Int = 3000) {

    /** One row: a character and an attribute word per column. */
    class Line(val ch: CharArray, val at: IntArray) {
        constructor(n: Int, attr: Int) : this(CharArray(n) { ' ' }, IntArray(n) { attr })
    }

    var cols = cols.coerceAtLeast(1)
        private set
    var rows = rows.coerceAtLeast(1)
        private set

    private var grid = ArrayList<Line>()
    private var primary: ArrayList<Line>? = null
    private val back = ArrayDeque<Line>()

    var cx = 0
        private set
    var cy = 0
        private set
    private var attr = DEFAULT
    private var wrapPending = false
    private var top = 0
    private var bottom = this.rows - 1
    private var savedX = 0
    private var savedY = 0
    private var savedAttr = DEFAULT
    private var savedSpecial = false
    private var special = false

    var cursorVisible = true
        private set

    /** Cursor keys send ESC O A instead of ESC [ A (DECCKM): vi and ncurses set it. */
    var appCursorKeys = false
        private set
    private var autowrap = true
    var alternate = false
        private set

    /** Bumps on every change, so a view knows to redraw. */
    var version = 0L
        private set

    /** Answers to status requests (cursor position, device attributes), to send back to the server. */
    var onReply: ((ByteArray) -> Unit)? = null

    init {
        for (i in 0 until this.rows) grid.add(Line(this.cols, DEFAULT))
    }

    // ------------------------------------------------------------ reading the screen

    /** Scrollback lines followed by the screen rows. */
    val totalLines: Int get() = back.size + rows

    val scrollbackLines: Int get() = back.size

    fun line(i: Int): Line = if (i < back.size) back[i] else grid[i - back.size]

    /** Screen row [r] as text, trailing spaces trimmed (for tests and for publishing). */
    fun rowText(r: Int): String = String(grid[r].ch).trimEnd()

    fun screenText(): String = (0 until rows).joinToString("\n") { rowText(it) }.trimEnd()

    // ------------------------------------------------------------ feeding

    private var state = GROUND
    private val params = IntArray(16)
    private var nparam = 0
    private var cur = -1
    private var priv = 0
    private var inter = 0
    private var utfNeed = 0
    private var utfAcc = 0
    private var charsetSlot = 0

    fun feed(d: ByteArray, off: Int = 0, len: Int = d.size - off) {
        for (i in off until off + len) byte(d[i].toInt() and 0xFF)
        version++
    }

    private fun byte(b: Int) {
        when (state) {
            GROUND -> ground(b)
            ESC -> escape(b)
            CSI -> csiByte(b)
            CHARSET -> {
                if (charsetSlot == 0) special = b == '0'.code
                state = GROUND
            }
            STRING -> when (b) {
                0x07 -> state = GROUND
                0x1B -> state = STRING_ESC
            }
            STRING_ESC -> {
                state = GROUND
                if (b != '\\'.code) { state = ESC; escape(b) }
            }
            ESC_HASH -> state = GROUND
        }
    }

    private fun ground(b: Int) {
        when {
            b == 0x1B -> { state = ESC; utfNeed = 0 }
            b < 0x20 || b == 0x7F -> control(b)
            b < 0x80 -> { utfNeed = 0; print(b) }
            (b and 0xE0) == 0xC0 -> { utfNeed = 1; utfAcc = b and 0x1F }
            (b and 0xF0) == 0xE0 -> { utfNeed = 2; utfAcc = b and 0x0F }
            (b and 0xF8) == 0xF0 -> { utfNeed = 3; utfAcc = b and 0x07 }
            (b and 0xC0) == 0x80 && utfNeed > 0 -> {
                utfAcc = (utfAcc shl 6) or (b and 0x3F)
                if (--utfNeed == 0) print(if (utfAcc in 0x20..0xFFFF && utfAcc !in 0xD800..0xDFFF) utfAcc else '?'.code)
            }
            else -> { utfNeed = 0; print('?'.code) }
        }
    }

    private fun control(b: Int) {
        when (b) {
            0x08 -> { if (cx > 0) cx--; wrapPending = false }
            0x09 -> { cx = minOf(cols - 1, (cx / 8 + 1) * 8); wrapPending = false }
            0x0A, 0x0B, 0x0C -> lineFeed()
            0x0D -> { cx = 0; wrapPending = false }
        }
    }

    private fun escape(b: Int) {
        state = GROUND
        when (b.toChar()) {
            '[' -> { state = CSI; nparam = 0; cur = -1; priv = 0; inter = 0 }
            ']', 'P', '_', '^', 'X' -> state = STRING
            '(' -> { state = CHARSET; charsetSlot = 0 }
            ')', '*', '+' -> { state = CHARSET; charsetSlot = 1 }
            '#' -> state = ESC_HASH
            '7' -> saveCursor()
            '8' -> restoreCursor()
            'M' -> reverseIndex()
            'D' -> lineFeed()
            'E' -> { cx = 0; lineFeed() }
            'c' -> reset()
            else -> Unit // '=' '>' and friends: keypad modes
        }
    }

    private fun csiByte(b: Int) {
        when {
            b in 0x30..0x39 -> cur = minOf(100000, (if (cur < 0) 0 else cur) * 10 + (b - 0x30))
            b == ';'.code || b == ':'.code -> pushParam()
            b in 0x3C..0x3F -> priv = b
            b in 0x20..0x2F -> inter = b
            b in 0x40..0x7E -> {
                if (cur >= 0 || nparam > 0) pushParam()
                state = GROUND
                if (inter == 0) csi(b.toChar())
            }
            b == 0x1B -> state = ESC
            b < 0x20 -> control(b)
            else -> state = GROUND
        }
    }

    private fun pushParam() {
        if (nparam < params.size) params[nparam++] = cur
        cur = -1
    }

    /** Parameter [i], or [def] when absent or zero. */
    private fun p(i: Int, def: Int): Int = if (i < nparam && params[i] > 0) params[i] else def

    // ------------------------------------------------------------ printing

    private fun print(code: Int) {
        var ch = code.toChar()
        if (special && code in 0x5F..0x7E) ch = LINE_DRAWING[code - 0x5F]
        if (wrapPending) {
            wrapPending = false
            if (autowrap) { cx = 0; lineFeed() }
        }
        val l = grid[cy]
        l.ch[cx] = ch
        l.at[cx] = attr
        if (cx == cols - 1) { if (autowrap) wrapPending = true } else cx++
    }

    private fun blank() = Line(cols, eraseAttr())

    private fun eraseAttr() = (attr and BG_MASK) or (DEFAULT and FG_MASK)

    private fun lineFeed() {
        if (cy == bottom) scrollUp(1) else if (cy < rows - 1) cy++
    }

    private fun reverseIndex() {
        if (cy == top) scrollDown(1) else if (cy > 0) cy--
    }

    private fun scrollUp(n: Int) {
        repeat(minOf(n, bottom - top + 1)) {
            val gone = grid.removeAt(top)
            if (!alternate && top == 0) {
                back.addLast(gone)
                while (back.size > maxScrollback) back.removeFirst()
            }
            grid.add(bottom, blank())
        }
    }

    private fun scrollDown(n: Int) {
        repeat(minOf(n, bottom - top + 1)) {
            grid.removeAt(bottom)
            grid.add(top, blank())
        }
    }

    // ------------------------------------------------------------ CSI

    private fun csi(f: Char) {
        wrapPending = wrapPending && (f == 'm' || f == 'h' || f == 'l')
        when (f) {
            'A' -> cy = maxOf(top.takeIf { cy >= top } ?: 0, cy - p(0, 1))
            'B' -> cy = minOf(bottom.takeIf { cy <= bottom } ?: (rows - 1), cy + p(0, 1))
            'C' -> cx = minOf(cols - 1, cx + p(0, 1))
            'D' -> cx = maxOf(0, cx - p(0, 1))
            'E' -> { cy = minOf(rows - 1, cy + p(0, 1)); cx = 0 }
            'F' -> { cy = maxOf(0, cy - p(0, 1)); cx = 0 }
            'G', '`' -> cx = (p(0, 1) - 1).coerceIn(0, cols - 1)
            'd' -> cy = (p(0, 1) - 1).coerceIn(0, rows - 1)
            'H', 'f' -> { cy = (p(0, 1) - 1).coerceIn(0, rows - 1); cx = (p(1, 1) - 1).coerceIn(0, cols - 1) }
            'J' -> eraseDisplay(if (nparam > 0 && params[0] > 0) params[0] else 0)
            'K' -> eraseLine(if (nparam > 0 && params[0] > 0) params[0] else 0)
            'L' -> if (cy in top..bottom) {
                repeat(minOf(p(0, 1), bottom - cy + 1)) { grid.removeAt(bottom); grid.add(cy, blank()) }
                cx = 0
            }
            'M' -> if (cy in top..bottom) {
                repeat(minOf(p(0, 1), bottom - cy + 1)) { grid.removeAt(cy); grid.add(bottom, blank()) }
                cx = 0
            }
            'P' -> deleteChars(p(0, 1))
            '@' -> insertChars(p(0, 1))
            'X' -> { val l = grid[cy]; for (i in cx until minOf(cols, cx + p(0, 1))) { l.ch[i] = ' '; l.at[i] = eraseAttr() } }
            'S' -> scrollUp(p(0, 1))
            'T' -> scrollDown(p(0, 1))
            'm' -> sgr()
            'r' -> {
                val t = p(0, 1) - 1
                val b = p(1, rows) - 1
                if (t < b && b < rows) { top = t; bottom = b } else { top = 0; bottom = rows - 1 }
                cx = 0; cy = 0
            }
            's' -> saveCursor()
            'u' -> restoreCursor()
            'h' -> mode(true)
            'l' -> mode(false)
            'n' -> if (priv == 0) when (if (nparam > 0) params[0] else 0) {
                5 -> reply("\u001B[0n")
                6 -> reply("\u001B[${cy + 1};${cx + 1}R")
            }
            'c' -> if (priv == 0 || priv == '?'.code) reply("\u001B[?1;2c") // a VT100 with advanced video
            else -> Unit
        }
    }

    private fun reply(s: String) {
        onReply?.invoke(s.toByteArray(Charsets.ISO_8859_1))
    }

    private fun mode(on: Boolean) {
        if (priv != '?'.code) return
        for (i in 0 until nparam) when (params[i]) {
            1 -> appCursorKeys = on
            7 -> autowrap = on
            25 -> cursorVisible = on
            47, 1047, 1049 -> if (on) enterAlternate(params[i] == 1049) else leaveAlternate(params[i] == 1049)
        }
    }

    private fun enterAlternate(save: Boolean) {
        if (alternate) return
        if (save) saveCursor()
        primary = grid
        grid = ArrayList<Line>().also { g -> for (i in 0 until rows) g.add(Line(cols, DEFAULT)) }
        alternate = true
        top = 0; bottom = rows - 1
        cx = 0; cy = 0
    }

    private fun leaveAlternate(restore: Boolean) {
        if (!alternate) return
        grid = primary ?: grid
        primary = null
        alternate = false
        top = 0; bottom = rows - 1
        if (restore) restoreCursor()
    }

    private fun saveCursor() { savedX = cx; savedY = cy; savedAttr = attr; savedSpecial = special }

    private fun restoreCursor() {
        cx = savedX.coerceIn(0, cols - 1); cy = savedY.coerceIn(0, rows - 1)
        attr = savedAttr; special = savedSpecial
        wrapPending = false
    }

    private fun eraseLine(mode: Int) {
        val l = grid[cy]
        val e = eraseAttr()
        val (from, to) = when (mode) { 0 -> cx to cols; 1 -> 0 to minOf(cols, cx + 1); else -> 0 to cols }
        for (i in from until to) { l.ch[i] = ' '; l.at[i] = e }
    }

    private fun eraseDisplay(mode: Int) {
        when (mode) {
            0 -> { eraseLine(0); for (r in cy + 1 until rows) clearRow(r) }
            1 -> { for (r in 0 until cy) clearRow(r); eraseLine(1) }
            2 -> for (r in 0 until rows) clearRow(r)
            3 -> back.clear()
        }
    }

    private fun clearRow(r: Int) {
        val l = grid[r]
        val e = eraseAttr()
        for (i in 0 until cols) { l.ch[i] = ' '; l.at[i] = e }
    }

    private fun deleteChars(n0: Int) {
        val l = grid[cy]
        val n = minOf(n0, cols - cx)
        System.arraycopy(l.ch, cx + n, l.ch, cx, cols - cx - n)
        System.arraycopy(l.at, cx + n, l.at, cx, cols - cx - n)
        for (i in cols - n until cols) { l.ch[i] = ' '; l.at[i] = eraseAttr() }
    }

    private fun insertChars(n0: Int) {
        val l = grid[cy]
        val n = minOf(n0, cols - cx)
        System.arraycopy(l.ch, cx, l.ch, cx + n, cols - cx - n)
        System.arraycopy(l.at, cx, l.at, cx + n, cols - cx - n)
        for (i in cx until cx + n) { l.ch[i] = ' '; l.at[i] = eraseAttr() }
    }

    // ------------------------------------------------------------ colours

    private fun sgr() {
        if (nparam == 0) { attr = DEFAULT; return }
        var i = 0
        while (i < nparam) {
            val v = maxOf(0, params[i])
            when {
                v == 0 -> attr = DEFAULT
                v == 1 -> attr = attr or BOLD
                v == 2 -> attr = attr or DIM
                v == 3 -> attr = attr or ITALIC
                v == 4 -> attr = attr or UNDERLINE
                v == 7 -> attr = attr or REVERSE
                v == 22 -> attr = attr and (BOLD or DIM).inv()
                v == 23 -> attr = attr and ITALIC.inv()
                v == 24 -> attr = attr and UNDERLINE.inv()
                v == 27 -> attr = attr and REVERSE.inv()
                v in 30..37 -> attr = setFg(attr, v - 30)
                v == 39 -> attr = setFg(attr, DEFAULT_COLOR)
                v in 40..47 -> attr = setBg(attr, v - 40)
                v == 49 -> attr = setBg(attr, DEFAULT_COLOR)
                v in 90..97 -> attr = setFg(attr, v - 90 + 8)
                v in 100..107 -> attr = setBg(attr, v - 100 + 8)
                v == 38 || v == 48 -> {
                    var color = -1
                    if (i + 1 < nparam && params[i + 1] == 5 && i + 2 < nparam) {
                        color = params[i + 2].coerceIn(0, 255)
                        i += 2
                    } else if (i + 1 < nparam && params[i + 1] == 2 && i + 4 < nparam) {
                        color = nearest(params[i + 2], params[i + 3], params[i + 4])
                        i += 4
                    }
                    if (color >= 0) attr = if (v == 38) setFg(attr, color) else setBg(attr, color)
                }
            }
            i++
        }
    }

    // ------------------------------------------------------------ size and reset

    fun resize(newCols: Int, newRows: Int) {
        val nc = newCols.coerceAtLeast(1)
        val nr = newRows.coerceAtLeast(1)
        if (nc == cols && nr == rows) return
        fun fit(g: ArrayList<Line>, trackCursor: Boolean): ArrayList<Line> {
            val out = ArrayList<Line>()
            for (l in g) out.add(Line(nc, DEFAULT).also { n -> val m = minOf(nc, l.ch.size); l.ch.copyInto(n.ch, 0, 0, m); l.at.copyInto(n.at, 0, 0, m) })
            while (out.size > nr) {
                // The cursor's row stays on screen: lose the top first (into scrollback), else the bottom.
                if (trackCursor && cy > 0) { back.addLast(out.removeAt(0)); cy-- } else out.removeAt(out.size - 1)
            }
            while (out.size < nr) out.add(Line(nc, DEFAULT))
            return out
        }
        val wasAlt = alternate
        if (wasAlt) {
            primary = primary?.let { fit(it, false) }
            grid = fit(grid, false)
        } else {
            grid = fit(grid, true)
        }
        while (back.size > maxScrollback) back.removeFirst()
        cols = nc
        rows = nr
        cx = cx.coerceIn(0, nc - 1)
        cy = cy.coerceIn(0, nr - 1)
        top = 0; bottom = nr - 1
        wrapPending = false
        version++
    }

    fun reset() {
        grid = ArrayList<Line>().also { g -> for (i in 0 until rows) g.add(Line(cols, DEFAULT)) }
        primary = null
        alternate = false
        back.clear()
        cx = 0; cy = 0
        attr = DEFAULT
        top = 0; bottom = rows - 1
        special = false
        wrapPending = false
        cursorVisible = true
        appCursorKeys = false
        autowrap = true
        version++
    }

    companion object {
        private const val GROUND = 0
        private const val ESC = 1
        private const val CSI = 2
        private const val CHARSET = 3
        private const val STRING = 4
        private const val STRING_ESC = 5
        private const val ESC_HASH = 6

        // An attribute word: foreground colour (9 bits), background (9 bits), style flags.
        const val DEFAULT_COLOR = 256
        const val FG_MASK = 0x1FF
        const val BG_MASK = 0x1FF shl 9
        const val BOLD = 1 shl 18
        const val DIM = 1 shl 19
        const val ITALIC = 1 shl 20
        const val UNDERLINE = 1 shl 21
        const val REVERSE = 1 shl 22
        const val DEFAULT = DEFAULT_COLOR or (DEFAULT_COLOR shl 9)

        fun fg(a: Int) = a and FG_MASK
        fun bg(a: Int) = (a shr 9) and FG_MASK
        fun setFg(a: Int, c: Int) = (a and FG_MASK.inv()) or c
        fun setBg(a: Int, c: Int) = (a and BG_MASK.inv()) or (c shl 9)

        /** The DEC special graphics set for 0x5F..0x7E, as the box and block characters ncurses draws with. */
        private const val LINE_DRAWING = " ◆▒␉␌␍␊°±␤␋┘┐┌└┼⎺⎻─⎼⎽├┤┴┬│≤≥π≠£·"

        /** Nearest of the 6x6x6 colour cube for a 24-bit colour. */
        fun nearest(r: Int, g: Int, b: Int): Int {
            fun q(v: Int) = ((v.coerceIn(0, 255) + 25) / 51).coerceIn(0, 5)
            return 16 + 36 * q(r) + 6 * q(g) + q(b)
        }

        private val ANSI = intArrayOf(
            0x000000, 0xCD3131, 0x0DBC79, 0xE5E510, 0x4A8CFF, 0xBC3FBC, 0x11A8CD, 0xE5E5E5,
            0x7F7F7F, 0xFF5555, 0x23D18B, 0xF5F543, 0x6CA6FF, 0xD670D6, 0x29B8DB, 0xFFFFFF,
        )

        /** ARGB of palette entry [i] (0-255): the 16 ANSI colours, the 6x6x6 cube, then 24 greys. */
        fun rgb(i: Int): Int = when {
            i < 16 -> 0xFF000000.toInt() or ANSI[i]
            i < 232 -> {
                val n = i - 16
                fun lv(x: Int) = if (x == 0) 0 else 55 + 40 * x
                0xFF000000.toInt() or (lv(n / 36) shl 16) or (lv(n / 6 % 6) shl 8) or lv(n % 6)
            }
            else -> {
                val v = 8 + 10 * (i - 232)
                0xFF000000.toInt() or (v shl 16) or (v shl 8) or v
            }
        }
    }
}
