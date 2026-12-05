package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind

/**
 * A scrolling list of rows for the radio scanners: a title line, then one row
 * per network or device, each with a signal-bars glyph. Drag scrolls. Main
 * thread.
 */
class ScanList {

    class Row(val bars: Int, val main: String, val right: String, val sub: String?, val dim: Boolean = false)

    private var scroll = 0
    private var dragY = 0f
    private var dragScroll = 0
    private var rowH = 1f
    private val small = Paint()
    private var smallSrc: Paint? = null

    fun touch(kind: TouchKind, y: Float): Boolean {
        when (kind) {
            TouchKind.DRAG_START -> { dragY = y; dragScroll = scroll; return true }
            TouchKind.DRAG -> scroll = (dragScroll - ((y - dragY) / rowH).toInt()).coerceAtLeast(0)
            else -> Unit
        }
        return true
    }

    fun draw(c: Canvas, r: RectF, s: ToolStyle, title: String, status: String?, rows: List<Row>, empty: List<String>) {
        if (smallSrc !== s.dim) {
            smallSrc = s.dim
            small.set(s.dim)
            small.textSize = s.dim.textSize * 0.85f
        }
        val pad = s.text.textSize * 0.5f
        var y = r.top + pad - s.dim.ascent()
        c.drawText(title, r.left + pad, y, s.dim)
        if (status != null) {
            val w = s.dim.measureText(status)
            if (s.dim.measureText(title) + w + pad * 4 < r.width()) c.drawText(status, r.right - pad - w, y, s.dim)
        }
        y += s.dim.descent() + pad * 0.5f
        if (rows.isEmpty()) {
            for (line in empty) {
                c.drawText(line, r.left + pad, y - s.text.ascent(), s.text)
                y += s.text.fontSpacing
            }
            return
        }
        val twoLines = r.height() > s.text.fontSpacing * 8
        rowH = s.text.fontSpacing * (if (twoLines) 1.1f else 1f) + (if (twoLines) small.fontSpacing else 0f) + pad * 0.3f
        val fit = ((r.bottom - y) / rowH).toInt().coerceAtLeast(1)
        scroll = scroll.coerceIn(0, maxOf(0, rows.size - fit))
        val barW = s.text.textSize * 1.2f
        for (i in scroll until minOf(rows.size, scroll + fit)) {
            val row = rows[i]
            val base = y - s.text.ascent()
            drawBars(c, r.left + pad, base, barW, s.text.textSize * 0.9f, row.bars, s)
            val x = r.left + pad + barW + pad
            val rw = s.text.measureText(row.right)
            val p = if (row.dim) s.dim else s.text
            var main = row.main
            val room = r.right - pad - rw - pad - x
            while (main.length > 1 && p.measureText(main) > room) main = main.dropLast(1)
            c.drawText(main, x, base, p)
            c.drawText(row.right, r.right - pad - rw, base, s.dim)
            if (twoLines && row.sub != null) {
                var sub: String = row.sub
                while (sub.length > 1 && small.measureText(sub) > r.right - pad - x) sub = sub.dropLast(1)
                c.drawText(sub, x, base + s.text.descent() - small.ascent(), small)
            }
            y += rowH
        }
        if (rows.size > fit) {
            val top = r.top + pad + s.dim.fontSpacing
            val h = r.bottom - pad - top
            val x = r.right - pad * 0.4f
            c.drawLine(x, top + h * scroll / rows.size, x, top + h * minOf(rows.size, scroll + fit) / rows.size, s.text)
        }
    }

    private fun drawBars(c: Canvas, x: Float, base: Float, w: Float, h: Float, bars: Int, s: ToolStyle) {
        val bw = w / 5
        for (i in 0 until 4) {
            val bh = h * (i + 1) / 4
            val left = x + i * (bw * 1.3f)
            if (i < bars) c.drawRect(left, base - bh, left + bw, base, s.fill)
            else c.drawRect(left, base - bh, left + bw, base, s.line)
        }
    }
}
