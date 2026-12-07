package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind

/**
 * The file browser's icon on the desktop: a little two-pane commander. A tap
 * opens the browser over the desktop.
 */
class FilesTool(ctx: ToolContext) : Tool(ctx) {

    private val fill = Paint()

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        if (kind == TouchKind.TAP) ctx.openFiles()
        return false
    }

    override fun menuItems(): List<Pair<String, String>> = listOf("open" to "OPEN FILES")

    override fun onMenu(id: String): Boolean {
        if (id == "open") ctx.openFiles()
        return false
    }

    override fun onCommand(name: String, args: Map<String, Any?>) {
        if (name == "open") ctx.openFiles()
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val label = "FILES"
        val side = minOf(r.width() * 0.8f, (r.height() - s.text.fontSpacing * 1.5f) * 1.3f)
        if (side < s.text.textSize * 2) {
            c.drawText(label, r.centerX() - s.text.measureText(label) / 2, r.centerY() - (s.text.ascent() + s.text.descent()) / 2, s.text)
            return
        }
        val h = side / 1.3f
        val left = r.centerX() - side / 2
        val top = r.centerY() - (h + s.text.fontSpacing) / 2
        val u = h / 12
        fill.color = s.fill.color
        fill.alpha = 45
        c.drawRect(left, top, left + side, top + h, fill)
        c.drawRect(left, top, left + side, top + h, s.line)
        // Two panes of "files", the button row below, one line picked out.
        val mid = left + side / 2
        c.drawRect(left + u * 0.6f, top + u * 0.6f, mid - u * 0.3f, top + h - u * 2.4f, s.line)
        c.drawRect(mid + u * 0.3f, top + u * 0.6f, left + side - u * 0.6f, top + h - u * 2.4f, s.line)
        fill.alpha = 140
        c.drawRect(left + u * 1.1f, top + u * 3.6f, mid - u * 0.8f, top + u * 4.8f, fill)
        val lengths = floatArrayOf(0.7f, 0.5f, 0.85f, 0.6f, 0.4f)
        for (pane in 0..1) {
            val x0 = if (pane == 0) left + u * 1.3f else mid + u * 1f
            val room = side / 2 - u * 2.6f
            for (i in 0 until 5) {
                val y = top + u * (1.8f + i * 1.5f)
                c.drawLine(x0, y, x0 + room * lengths[(i + pane * 2) % lengths.size], y, s.line)
            }
        }
        fill.alpha = 200
        for (i in 0 until 6) {
            val x = left + u * 0.6f + i * (side - u * 1.2f) / 6
            c.drawRect(x + u * 0.2f, top + h - u * 1.8f, x + (side - u * 1.2f) / 6 - u * 0.2f, top + h - u * 0.7f, fill)
        }
        c.drawText(label, r.centerX() - s.text.measureText(label) / 2, top + h + s.text.fontSpacing * 0.95f, s.text)
    }
}
