package com.example.datapad.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.example.datapad.tool.ToolStyle

/**
 * Rows of labelled choice buttons for a tool's settings panel, laid out and
 * hit-tested in one place. Call [begin] at the top of drawPanel, add rows,
 * and pass taps to [tap]. Choices wrap onto further lines when the panel is
 * narrow. Main thread.
 */
class Form {

    private class Hit(val box: RectF, val action: () -> Unit)

    private val hits = ArrayList<Hit>()
    private val faint = Paint()
    private var faintSrc: Paint? = null

    private var left = 0f
    private var right = 0f
    private var pad = 0f

    /** The y of the next row's top. */
    var y = 0f

    fun begin(r: RectF, s: ToolStyle) {
        hits.clear()
        pad = s.text.textSize * 0.5f
        left = r.left + pad
        right = r.right - pad
        y = r.top + pad
        if (faintSrc !== s.fill) {
            faintSrc = s.fill
            faint.set(s.fill)
            faint.alpha = 60
        }
    }

    /** A plain line of text (a heading or a note). */
    fun text(c: Canvas, text: String, p: Paint) {
        c.drawText(text, left, y - p.ascent(), p)
        y += p.fontSpacing
    }

    /**
     * "LABEL  [A] [B] [C]": tapping a choice calls [pick] with its index;
     * [selected] is highlighted.
     */
    fun choices(c: Canvas, s: ToolStyle, label: String, options: List<String>, selected: Int, pick: (Int) -> Unit) {
        val h = s.text.fontSpacing * 1.5f
        val labelW = s.dim.measureText(label) + pad * 2
        c.drawText(label, left, y + h / 2 - (s.dim.ascent() + s.dim.descent()) / 2, s.dim)
        var x = left + labelW
        for ((i, o) in options.withIndex()) {
            val w = s.text.measureText(o) + pad * 2
            if (x + w > right && x > left + labelW) {
                x = left + labelW
                y += h + pad * 0.5f
            }
            val b = RectF(x, y, x + w, y + h)
            button(c, s, b, o, i == selected) { pick(i) }
            x += w + pad
        }
        y += h + pad
    }

    /**
     * "LABEL  [ value            ]" — a field the tool edits with the
     * keyboard. [focused] draws a cursor at the end.
     */
    fun field(c: Canvas, s: ToolStyle, label: String, value: String, focused: Boolean, width: Float, tap: () -> Unit) {
        val h = s.text.fontSpacing * 1.5f
        val labelW = s.dim.measureText(label) + pad * 2
        c.drawText(label, left, y + h / 2 - (s.dim.ascent() + s.dim.descent()) / 2, s.dim)
        val b = RectF(left + labelW, y, minOf(right, left + labelW + width), y + h)
        if (focused) c.drawRect(b, faint)
        c.drawRect(b, s.line)
        val ty = b.centerY() - (s.text.ascent() + s.text.descent()) / 2
        // Show the end of a value too long for the box.
        var shown = value
        val room = b.width() - pad * 3
        while (shown.isNotEmpty() && s.text.measureText(shown) > room) shown = shown.substring(1)
        c.drawText(shown, b.left + pad, ty, s.text)
        if (focused) {
            val cx = b.left + pad + s.text.measureText(shown) + 2f
            c.drawLine(cx, b.top + h * 0.2f, cx, b.bottom - h * 0.2f, s.text)
        }
        hits += Hit(b, tap)
        y += h + pad
    }

    /** A button anywhere; [hot] fills it. */
    fun button(c: Canvas, s: ToolStyle, b: RectF, label: String, hot: Boolean, action: () -> Unit) {
        if (hot) c.drawRect(b, faint)
        c.drawRect(b, s.line)
        c.drawText(label, b.centerX() - s.text.measureText(label) / 2, b.centerY() - (s.text.ascent() + s.text.descent()) / 2, s.text)
        hits += Hit(b, action)
    }

    /** A full-width button on its own row. */
    fun wideButton(c: Canvas, s: ToolStyle, label: String, hot: Boolean, action: () -> Unit) {
        val h = s.text.fontSpacing * 1.5f
        button(c, s, RectF(left, y, right, y + h), label, hot, action)
        y += h + pad
    }

    /** Runs the action under (x, y). True if there was one. */
    fun tap(x: Float, y: Float): Boolean {
        val h = hits.lastOrNull { it.box.contains(x, y) } ?: return false
        h.action()
        return true
    }
}
