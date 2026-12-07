package com.example.datapad.runner

import kotlin.math.abs
import kotlin.math.sqrt

/** What a program did wrong; shown on its screen. */
class RunError(message: String) : RuntimeException(message)

/** Thrown through an interpreter to end it. Not an error. */
class Halt : RuntimeException() {
    override fun fillInStackTrace(): Throwable = this
}

/** The shapes of the letters, 8 wide and 16 high: one byte a row, the high bit on the left. */
fun interface Glyphs {
    fun glyph(c: Char): ByteArray
}

/** The 256 colours VGA starts with, as ARGB. */
object Vga {
    val palette: IntArray = build()

    private fun argb(r: Int, g: Int, b: Int): Int {
        fun full(v: Int) = (v shl 2) or (v shr 4)
        return (0xFF shl 24) or (full(r) shl 16) or (full(g) shl 8) or full(b)
    }

    private fun build(): IntArray {
        val out = IntArray(256) { argb(0, 0, 0) }
        // The sixteen of CGA and EGA.
        for (i in 0..15) {
            val high = if (i >= 8) 21 else 0
            var r = (if (i and 4 != 0) 42 else 0) + high
            var g = (if (i and 2 != 0) 42 else 0) + high
            var b = (if (i and 1 != 0) 42 else 0) + high
            if (i == 6) g = 21 // brown, not dark yellow
            out[i] = argb(r, g, b)
        }
        val greys = intArrayOf(0, 5, 8, 11, 14, 17, 20, 24, 28, 32, 36, 40, 45, 50, 56, 63)
        for (i in 0..15) out[16 + i] = argb(greys[i], greys[i], greys[i])
        // Nine rings of 24 hues: three brightnesses, each at three saturations.
        val levels = arrayOf(
            intArrayOf(0, 16, 31, 47, 63), intArrayOf(31, 39, 47, 55, 63), intArrayOf(45, 49, 54, 58, 63),
            intArrayOf(0, 7, 14, 21, 28), intArrayOf(14, 17, 21, 24, 28), intArrayOf(20, 22, 24, 26, 28),
            intArrayOf(0, 4, 8, 12, 16), intArrayOf(8, 10, 12, 14, 16), intArrayOf(11, 12, 13, 15, 16),
        )
        var at = 32
        for (v in levels) {
            val lo = v[0]
            val hi = v[4]
            for (hue in 0 until 24) {
                val step = hue % 4
                val up = v[step]
                val down = v[4 - step]
                val (r, g, b) = when (hue / 4) {
                    0 -> Triple(up, lo, hi)
                    1 -> Triple(hi, lo, down)
                    2 -> Triple(hi, up, lo)
                    3 -> Triple(down, hi, lo)
                    4 -> Triple(lo, hi, up)
                    else -> Triple(lo, down, hi)
                }
                out[at++] = argb(r, g, b)
            }
        }
        return out
    }
}

/**
 * The computer one program runs on: 16 MB of memory whose first bytes are the
 * screen (three pages of 640 by 480, a byte a pixel), and a text console
 * drawn into it. Used by one program thread; the window reads the shown page
 * as it is, like a monitor would. Pure.
 */
class Machine(private val glyphs: Glyphs) {

    private val video = ByteArray(VIDEO)
    private val palette = Vga.palette.copyOf()
    private val chunks = arrayOfNulls<ByteArray>((MEMORY - VIDEO + CHUNK - 1) / CHUNK)

    /** Bytes held by variables, arrays and strings, which count against the memory too. */
    var held = 0L
        private set

    @Volatile
    var shown = 0
        private set
    var drawing = 0
        private set

    /** Counts changes to the screen, so the window knows when to look again. */
    @Volatile
    var version = 1
        private set

    var colour = 7
    var background = 0

    /** The last point drawn to, where ZX's DRAW and a bare LINE start. */
    var penX = 0
    var penY = 0

    var column = 0
        private set
    var row = 0
        private set

    // ----------------------------------------------------------------- memory

    private fun check(address: Long): Int {
        if (address < 0 || address >= MEMORY) throw RunError("ILLEGAL ADDRESS $address")
        return address.toInt()
    }

    fun peek(address: Long): Int {
        val a = check(address)
        if (a < VIDEO) return video[a].toInt() and 255
        val chunk = chunks[(a - VIDEO) / CHUNK] ?: return 0
        return chunk[(a - VIDEO) % CHUNK].toInt() and 255
    }

    fun poke(address: Long, value: Int) {
        val a = check(address)
        if (a < VIDEO) {
            video[a] = value.toByte()
            if (a / PAGE == shown) version++
            return
        }
        val i = (a - VIDEO) / CHUNK
        val chunk = chunks[i] ?: ByteArray(CHUNK).also { chunks[i] = it }
        chunk[(a - VIDEO) % CHUNK] = value.toByte()
    }

    /** Takes [bytes] of memory for the program's own data (or gives them back). */
    fun reserve(bytes: Long) {
        if (held + bytes > MEMORY - VIDEO) throw RunError("OUT OF MEMORY")
        held = (held + bytes).coerceAtLeast(0)
    }

    fun release() {
        held = 0
    }

    /** Everything wiped, as when new. */
    fun clear() {
        video.fill(0)
        chunks.fill(null)
        Vga.palette.copyInto(palette)
        held = 0
        shown = 0
        drawing = 0
        colour = 7
        background = 0
        penX = 0
        penY = 0
        column = 0
        row = 0
        version++
    }

    /** Ready for a program to start: the screen and colours as new, the rest of memory kept. */
    fun fresh() {
        video.fill(0)
        Vga.palette.copyInto(palette)
        held = 0
        shown = 0
        drawing = 0
        colour = 7
        background = 0
        penX = 0
        penY = 0
        column = 0
        row = 0
        version++
    }

    /** The memory as far as anything is in it, for a dump. */
    fun dump(out: java.io.OutputStream) {
        out.write(video)
        val last = chunks.indexOfLast { c -> c != null && c.any { it != 0.toByte() } }
        val empty = ByteArray(CHUNK)
        for (i in 0..last) {
            val size = minOf(CHUNK, MEMORY - VIDEO - i * CHUNK)
            out.write(chunks[i] ?: empty, 0, size)
        }
    }

    /** The shown page as ARGB, [WIDTH] by [HEIGHT]. */
    fun picture(into: IntArray) {
        val base = shown * PAGE
        val p = palette
        for (i in 0 until PAGE) into[i] = p[video[base + i].toInt() and 255]
    }

    /** Changes what colour number [index] looks like; each part 0 to 255. */
    fun setPalette(index: Int, r: Int, g: Int, b: Int) {
        palette[index and 255] = (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
        version++
    }

    fun resetPalette() {
        Vga.palette.copyInto(palette)
        version++
    }

    /** The colour number looking most like the one asked for. */
    fun nearest(r: Int, g: Int, b: Int): Int {
        var best = 0
        var far = Int.MAX_VALUE
        for (i in 0..255) {
            val p = palette[i]
            val dr = ((p shr 16) and 255) - r
            val dg = ((p shr 8) and 255) - g
            val db = (p and 255) - b
            val d = dr * dr + dg * dg + db * db
            if (d < far) {
                far = d
                best = i
            }
        }
        return best
    }

    fun copyPage(from: Int, to: Int) {
        if (from !in 0 until PAGES || to !in 0 until PAGES) throw RunError("NO SUCH PAGE")
        System.arraycopy(video, from * PAGE, video, to * PAGE, PAGE)
        if (to == shown) version++
    }

    // ----------------------------------------------------------------- pages

    fun show(page: Int) {
        if (page !in 0 until PAGES) throw RunError("NO SUCH PAGE $page")
        shown = page
        version++
    }

    fun draw(page: Int) {
        if (page !in 0 until PAGES) throw RunError("NO SUCH PAGE $page")
        drawing = page
    }

    private fun touched() {
        if (drawing == shown) version++
    }

    // --------------------------------------------------------------- graphics

    private fun put(x: Int, y: Int, c: Int) {
        if (x < 0 || y < 0 || x >= WIDTH || y >= HEIGHT) return
        video[drawing * PAGE + y * WIDTH + x] = c.toByte()
    }

    fun point(x: Int, y: Int): Int =
        if (x < 0 || y < 0 || x >= WIDTH || y >= HEIGHT) -1 else video[drawing * PAGE + y * WIDTH + x].toInt() and 255

    fun plot(x: Int, y: Int, c: Int = colour) {
        put(x, y, c)
        penX = x
        penY = y
        touched()
    }

    private fun span(x0: Int, x1: Int, y: Int, c: Int) {
        if (y < 0 || y >= HEIGHT) return
        val a = maxOf(0, minOf(x0, x1))
        val b = minOf(WIDTH - 1, maxOf(x0, x1))
        if (a > b) return
        val base = drawing * PAGE + y * WIDTH
        video.fill(c.toByte(), base + a, base + b + 1)
    }

    fun line(x0: Int, y0: Int, x1: Int, y1: Int, c: Int = colour) {
        penX = x1
        penY = y1
        // A line whose ends are absurdly far off would take for ever to walk.
        if (maxOf(abs(x0), abs(y0), abs(x1), abs(y1)) > FAR) return
        var x = x0
        var y = y0
        val dx = abs(x1 - x0)
        val dy = -abs(y1 - y0)
        val sx = if (x0 < x1) 1 else -1
        val sy = if (y0 < y1) 1 else -1
        var e = dx + dy
        while (true) {
            put(x, y, c)
            if (x == x1 && y == y1) break
            val twice = 2 * e
            if (twice >= dy) { e += dy; x += sx }
            if (twice <= dx) { e += dx; y += sy }
        }
        touched()
    }

    fun box(x0: Int, y0: Int, x1: Int, y1: Int, c: Int, filled: Boolean) {
        val top = minOf(y0, y1)
        val bottom = maxOf(y0, y1)
        if (filled) {
            for (y in maxOf(0, top)..minOf(HEIGHT - 1, bottom)) span(x0, x1, y, c)
        } else {
            span(x0, x1, top, c)
            span(x0, x1, bottom, c)
            for (y in maxOf(0, top)..minOf(HEIGHT - 1, bottom)) {
                put(x0, y, c)
                put(x1, y, c)
            }
        }
        penX = x1
        penY = y1
        touched()
    }

    /** An ellipse; a circle when the radii are equal. */
    fun ellipse(cx: Int, cy: Int, rx: Int, ry: Int, c: Int, filled: Boolean) {
        penX = cx
        penY = cy
        if (rx < 0 || ry < 0 || rx > FAR || ry > FAR || abs(cx) > FAR || abs(cy) > FAR) return
        // How far out the edge is on each row.
        fun half(dy: Int): Int {
            if (ry == 0) return rx
            val t = 1.0 - dy.toDouble() * dy / (ry.toDouble() * ry)
            return Math.round(rx * sqrt(maxOf(0.0, t))).toInt()
        }
        for (dy in 0..ry) {
            val w = half(dy)
            val next = if (dy == ry) 0 else half(dy + 1)
            if (filled) {
                span(cx - w, cx + w, cy + dy, c)
                span(cx - w, cx + w, cy - dy, c)
            } else {
                val inner = minOf(w, next + 1)
                for (y in intArrayOf(cy + dy, cy - dy)) {
                    span(cx - w, cx - inner, y, c)
                    span(cx + inner, cx + w, y, c)
                }
            }
        }
        touched()
    }

    /** Fills from [x], [y] up to pixels of [border], or, with no border, the patch of one colour. */
    fun paint(x: Int, y: Int, c: Int, border: Int? = null) {
        val start = point(x, y)
        if (start < 0) return
        if (border == null && start == c) return
        fun open(px: Int, py: Int): Boolean {
            val v = point(px, py)
            if (v < 0) return false
            return if (border == null) v == start else v != border && v != c
        }
        if (!open(x, y)) return
        var stack = IntArray(1024)
        var n = 0
        fun push(px: Int, py: Int) {
            if (n == stack.size) stack = stack.copyOf(n * 2)
            stack[n++] = py * WIDTH + px
        }
        push(x, y)
        while (n > 0) {
            val at = stack[--n]
            val py = at / WIDTH
            var a = at % WIDTH
            if (!open(a, py)) continue
            while (open(a - 1, py)) a--
            var b = a
            while (open(b + 1, py)) b++
            span(a, b, py, c)
            for (ny in intArrayOf(py - 1, py + 1)) {
                var inRun = false
                for (px in a..b) {
                    val o = open(px, ny)
                    if (o && !inRun) push(px, ny)
                    inRun = o
                }
            }
        }
        touched()
    }

    fun cls(c: Int = background) {
        video.fill(c.toByte(), drawing * PAGE, (drawing + 1) * PAGE)
        column = 0
        row = 0
        penX = 0
        penY = 0
        touched()
    }

    // ------------------------------------------------------------------- text

    /** A letter anywhere, its top left at [x], [y]. With no [back] the picture shows through. */
    fun letter(x: Int, y: Int, c: Char, fore: Int, back: Int?) {
        val g = glyphs.glyph(c)
        for (r in 0 until CELL_H) {
            val bits = g[r].toInt()
            for (b in 0 until CELL_W) {
                if (bits and (0x80 shr b) != 0) put(x + b, y + r, fore)
                else if (back != null) put(x + b, y + r, back)
            }
        }
        touched()
    }

    /** Moves the cursor; rows and columns from 0. */
    fun locate(r: Int, c: Int) {
        row = r.coerceIn(0, ROWS - 1)
        column = c.coerceIn(0, COLUMNS - 1)
    }

    fun print(text: CharSequence) {
        for (c in text) printChar(c)
    }

    private var wrapped = false

    private fun printChar(c: Char) {
        when (c) {
            '\n' -> {
                // The line end after a full line must not leave an empty one.
                if (!(wrapped && column == 0)) newline()
                wrapped = false
            }
            '\r' -> column = 0
            '\t' -> {
                val to = (column / 8 + 1) * 8
                while (column < to && column < COLUMNS - 1) printChar(' ')
                wrapped = false
            }
            '\b' -> {
                if (column > 0) column-- else if (row > 0) { row--; column = COLUMNS - 1 }
                letter(column * CELL_W, row * CELL_H, ' ', colour, background)
                wrapped = false
            }
            else -> {
                if (c < ' ') return
                letter(column * CELL_W, row * CELL_H, c, colour, background)
                column++
                wrapped = false
                if (column >= COLUMNS) {
                    newline()
                    wrapped = true
                }
            }
        }
    }

    private fun newline() {
        column = 0
        if (row < ROWS - 1) {
            row++
            return
        }
        val base = drawing * PAGE
        System.arraycopy(video, base + CELL_H * WIDTH, video, base, PAGE - CELL_H * WIDTH)
        video.fill(background.toByte(), base + PAGE - CELL_H * WIDTH, base + PAGE)
        touched()
    }

    companion object {
        const val WIDTH = 640
        const val HEIGHT = 480
        const val PAGES = 3
        const val PAGE = WIDTH * HEIGHT
        const val VIDEO = PAGE * PAGES
        const val MEMORY = 16 * 1024 * 1024
        const val CELL_W = 8
        const val CELL_H = 16
        const val COLUMNS = WIDTH / CELL_W
        const val ROWS = HEIGHT / CELL_H
        private const val CHUNK = 64 * 1024
        private const val FAR = 20_000
    }
}
