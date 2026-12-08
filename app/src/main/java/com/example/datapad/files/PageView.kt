package com.example.datapad.files

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.OverScroller
import com.example.datapad.ui.Look

/**
 * The viewer's page: a document drawn as wrapped text or as HEX, reading only
 * the rows on screen, so the size of the file does not matter.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class PageView(context: Context, private val look: Look) : View(context) {

    var doc: Doc? = null
    var rows: Rows? = null
    var encoding = Encoding.UTF8
    var hex = false
        set(value) {
            field = value
            top = 0.0
        }

    /** The bytes lit up: a search hit. */
    var hit: LongRange? = null

    /** HEX editing: the byte being typed over, or -1. */
    var cursor = -1L
    var lowNibble = false

    /** HEX editing in insert mode: the cursor is a bar before the byte, and may stand after the last one. */
    var inserting = false

    /** A tap on a byte in HEX. */
    var onPick: (Long) -> Unit = {}
    var onMoved: () -> Unit = {}

    /** The first row on screen, with the fraction of it scrolled away. */
    private var top = 0.0

    private val text = Paint(look.textSmall).apply { textSize = look.sp(13f) }
    private val dim = Paint(look.textDim).apply { textSize = text.textSize }
    private val typed = Paint(text).apply { color = look.danger }
    private val lit = Paint().apply { color = look.accent; alpha = 90 }
    private val caret = Paint().apply { color = look.danger; style = Paint.Style.STROKE; strokeWidth = look.dp(1.5f) }
    private val bar = Paint().apply { color = look.accent; alpha = 120 }

    private val pad = look.dp(8f)
    private val barWidth = look.dp(30f)
    private val charWidth get() = text.measureText("0")
    private val rowHeight get() = (text.textSize * 1.35f)

    /** How many characters of text fit across a page [width] pixels wide. */
    fun columnsFor(width: Int): Int = ((width - pad * 2 - barWidth) / charWidth).toInt().coerceAtLeast(8)

    /** HEX bytes to a row: 16 where they fit. */
    private val perRow: Int get() = if (columnsFor(width) >= 8 + 2 + 16 * 4 + 2) 16 else 8

    private val count: Long
        get() {
            val d = doc ?: return 0
            // A cursor after the last byte needs somewhere to be.
            val length = if (hex && cursor == d.size) d.size + 1 else d.size
            return if (hex) (length + perRow - 1) / perRow else (rows?.count ?: 0).toLong()
        }

    private val visibleRows: Int get() = ((height - pad) / rowHeight).toInt().coerceAtLeast(1)

    private fun clamp(v: Double) = v.coerceIn(0.0, (count - visibleRows + 1).coerceAtLeast(0).toDouble())

    private fun rowStart(row: Long): Long = if (hex) row * perRow else rows!!.start(row.toInt())

    private fun rowOf(at: Long): Long = if (hex) at / perRow else (rows?.rowOf(at) ?: 0).toLong()

    /** The byte at the top of the page. */
    fun topOffset(): Long = if (count == 0L) 0 else rowStart(top.toLong().coerceIn(0, count - 1))

    fun toOffset(at: Long) {
        top = clamp(rowOf(at).toDouble())
        invalidate()
    }

    /** Scrolls only if the byte at [at] is out of sight, and then well into it. */
    fun reveal(at: Long) {
        val row = rowOf(at)
        if (row < top || row >= top + visibleRows - 1) top = clamp((row - visibleRows / 3).toDouble())
        invalidate()
    }

    fun scrollRows(n: Int) {
        top = clamp(top + n)
        invalidate()
        onMoved()
    }

    fun page(direction: Int) = scrollRows(direction * (visibleRows - 1))

    fun home() = scrollRows(Int.MIN_VALUE / 2)

    fun end() = scrollRows(Int.MAX_VALUE / 2)

    /** 0..100, how far down the page is. */
    fun percent(): Int {
        val last = count - visibleRows + 1
        return if (last <= 0) 100 else (top * 100 / last).toInt().coerceIn(0, 100)
    }

    // ----------------------------------------------------------------- drawing

    override fun onDraw(c: Canvas) {
        val d = doc ?: return
        if (!hex && rows == null) return
        top = clamp(top)
        var row = top.toLong()
        var y = pad / 2 - ((top - row) * rowHeight).toFloat()
        while (y < height && row < count) {
            if (hex) drawHex(c, d, row, y) else drawText(c, d, row, y)
            y += rowHeight
            row++
        }
        val total = count
        if (total > visibleRows) {
            val h = (height * visibleRows / total.toFloat()).coerceAtLeast(look.dp(36f))
            val at = (top / (total - visibleRows + 1) * (height - h)).toFloat()
            c.drawRect(width - barWidth / 2, at, width - look.dp(3f), at + h, bar)
        }
    }

    /** As drawn: tabs spread out, and what has no shape shown as a dot. */
    private fun shown(s: String, into: StringBuilder = StringBuilder()): StringBuilder {
        for (ch in s) {
            when {
                ch == '\t' -> do into.append(' ') while (into.length % 4 != 0)
                ch == '\r' || ch == '\n' || ch == '﻿' -> Unit
                ch.code < 32 || ch.code == 127 || ch.code in 0x80..0x9F || ch.code in 0xF700..0xF7FF -> into.append('·')
                ch.code in 0xDC80..0xDCFF -> into.append('▯')
                else -> into.append(ch)
            }
        }
        return into
    }

    private fun drawText(c: Canvas, d: Doc, row: Long, y: Float) {
        val from = rowStart(row)
        val to = if (row + 1 < count) rowStart(row + 1) else d.size
        val bytes = d.bytes(from, to.coerceAtMost(from + 4096))
        val line = shown(encoding.decode(bytes)).toString()
        hit?.let { h ->
            if (h.first < from + bytes.size && h.last >= from) {
                val a = (h.first - from).toInt().coerceIn(0, bytes.size)
                val b = (h.last + 1 - from).toInt().coerceIn(0, bytes.size)
                val before = shown(encoding.decode(bytes, 0, a))
                val x = pad + text.measureText(before.toString())
                val upTo = shown(encoding.decode(bytes, a, b), StringBuilder(before)).toString()
                val end = pad + text.measureText(upTo)
                // A line end alone still shows as a mark.
                c.drawRect(x, y, maxOf(end, x + charWidth / 2), y + rowHeight, lit)
            }
        }
        c.drawText(line, pad, y + text.textSize, text)
    }

    private fun hexX(i: Int) = pad + charWidth * (10 + i * 3 + if (i >= 8) 1 else 0)

    private fun charX(i: Int) = hexX(perRow) + charWidth * (2 + i)

    private fun drawHex(c: Canvas, d: Doc, row: Long, y: Float) {
        val from = row * perRow
        val bytes = d.bytes(from, from + perRow)
        val base = y + text.textSize
        c.drawText("%08X".format(java.util.Locale.US, from), pad, base, dim)
        for ((i, b) in bytes.withIndex()) {
            val at = from + i
            val v = b.toInt() and 0xFF
            val pair = "" + DIGITS[v shr 4] + DIGITS[v and 15]
            val ch = encoding.charOf(b) ?: '.'
            val glyph = if (ch.code < 32 || ch.code == 127 || ch.code in 0x80..0xA0 || ch.code in 0xF700..0xF7FF) "." else ch.toString()
            val paint = if (d.changed(at)) typed else text
            if (hit?.contains(at) == true) {
                c.drawRect(hexX(i), y, hexX(i) + charWidth * 2, y + rowHeight, lit)
                c.drawRect(charX(i), y, charX(i) + charWidth, y + rowHeight, lit)
            }
            if (at == cursor) drawCursor(c, i, y)
            c.drawText(pair, hexX(i), base, paint)
            c.drawText(glyph, charX(i), base, paint)
        }
        val end = cursor - from
        if (cursor == d.size && end in 0 until perRow) drawCursor(c, end.toInt(), y)
    }

    private fun drawCursor(c: Canvas, i: Int, y: Float) {
        val x = hexX(i) + if (lowNibble) charWidth else 0f
        if (inserting && !lowNibble) {
            c.drawLine(x - charWidth / 4, y, x - charWidth / 4, y + rowHeight, caret)
            c.drawLine(charX(i), y, charX(i), y + rowHeight, caret)
        } else {
            c.drawRect(x, y, x + charWidth, y + rowHeight, caret)
            c.drawRect(charX(i), y, charX(i) + charWidth, y + rowHeight, caret)
        }
    }

    // ------------------------------------------------------------------- touch

    private val scroller = OverScroller(context)
    private var flung = 0
    private var onBar = false

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            top = clamp(top + distanceY / rowHeight)
            invalidate()
            onMoved()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            flung = 0
            scroller.fling(0, 0, 0, -velocityY.toInt(), 0, 0, -FAR, FAR)
            postInvalidateOnAnimation()
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val d = doc ?: return true
            if (!hex) return true
            val row = (top + (e.y - pad / 2) / rowHeight).toLong()
            val onChars = e.x >= charX(0) - charWidth
            var column = 0
            for (i in 0 until perRow) if (e.x >= (if (onChars) charX(i) else hexX(i) - charWidth / 2)) column = i
            val at = row * perRow + column
            if (at in 0 until d.size) onPick(at)
            return true
        }
    })

    override fun computeScroll() {
        if (!scroller.computeScrollOffset()) return
        top = clamp(top + (scroller.currY - flung) / rowHeight)
        flung = scroller.currY
        postInvalidateOnAnimation()
        onMoved()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            scroller.forceFinished(true)
            onBar = e.x > width - barWidth && count > visibleRows
        }
        // The bar at the side jumps anywhere: the only way across a 120 MB log.
        if (onBar) {
            top = clamp((e.y / height).toDouble() * (count - visibleRows + 1))
            invalidate()
            onMoved()
            return true
        }
        return gestures.onTouchEvent(e)
    }

    private companion object {
        const val DIGITS = "0123456789ABCDEF"
        const val FAR = 100_000_000
    }
}
