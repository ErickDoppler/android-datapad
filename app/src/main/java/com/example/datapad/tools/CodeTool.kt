package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind

/**
 * The code editor's icon on the desktop: a little window of indented lines
 * under two tabs. A tap opens the editor over the desktop.
 */
class CodeTool(ctx: ToolContext) : Tool(ctx) {

    private val fill = Paint()

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        if (kind == TouchKind.TAP) ctx.openCode()
        return false
    }

    override fun menuItems(): List<Pair<String, String>> = listOf("open" to "OPEN EDITOR")

    override fun onMenu(id: String): Boolean {
        if (id == "open") ctx.openCode()
        return false
    }

    override fun onCommand(name: String, args: Map<String, Any?>) {
        if (name == "open") ctx.openCode()
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val label = "CODE"
        val side = minOf(r.width() * 0.8f, (r.height() - s.text.fontSpacing * 1.5f) * 1.3f)
        if (side < s.text.textSize * 2) {
            c.drawText(label, r.centerX() - s.text.measureText(label) / 2, r.centerY() - (s.text.ascent() + s.text.descent()) / 2, s.text)
            return
        }
        val h = side / 1.3f
        val left = r.centerX() - side / 2
        val top = r.centerY() - (h + s.text.fontSpacing) / 2
        val u = h / 12
        val body = top + u * 1.8f
        fill.color = s.fill.color
        fill.alpha = 45
        c.drawRect(left, body, left + side, top + h, fill)
        c.drawRect(left, body, left + side, top + h, s.line)
        // Two tabs, the front one filled.
        fill.alpha = 140
        c.drawRect(left, top, left + side * 0.3f, body, fill)
        c.drawRect(left, top, left + side * 0.3f, body, s.line)
        c.drawRect(left + side * 0.32f, top, left + side * 0.6f, body, s.line)
        // Lines of a program: a number in the margin, then indented text.
        val indent = floatArrayOf(0f, 1f, 2f, 2f, 1f, 0f)
        val length = floatArrayOf(0.45f, 0.6f, 0.5f, 0.35f, 0.2f, 0.12f)
        for (i in indent.indices) {
            val y = body + u * (1.3f + i * 1.5f)
            c.drawLine(left + u * 0.8f, y, left + u * 1.8f, y, s.line)
            val x = left + u * 2.8f + indent[i] * u * 1.4f
            c.drawLine(x, y, x + side * length[i], y, s.line)
        }
        c.drawText(label, r.centerX() - s.text.measureText(label) / 2, top + h + s.text.fontSpacing * 0.95f, s.text)
    }
}
