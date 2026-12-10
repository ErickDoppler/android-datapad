package com.example.datapad.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.example.datapad.desk.Presets
import com.example.datapad.tool.ToolRegistry
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import kotlin.math.max

/**
 * HELP, in five sections: what the app is, how to control it, what you can do, the registry of tools
 * and the registry of desktops. Tapping a tool or a desktop in its registry shows what it is for.
 * Takes the whole screen like a viewer; drag to scroll.
 */
class HelpPanel(private val version: String) : Panel {

    override val title = "HELP  DATAPAD $version"
    override val wide = true

    private class Hit(val box: RectF, val action: () -> Unit)

    private val hits = ArrayList<Hit>()
    private val tabBoxes = Array(TABS.size) { RectF() }
    private val content = RectF()
    private val tabFill = Paint()
    private val keyPaint = Paint()

    private var scroll = 0f
    private var overflow = 0f
    private var dragY = 0f

    /** The open section, and the tool or desktop opened in its registry (-1 = the list). */
    private var tab = 0
    private var item = -1

    private fun open(t: Int, i: Int = -1) {
        tab = t
        item = i
        scroll = 0f
    }

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        when (kind) {
            TouchKind.TAP -> {
                for (h in hits) if (h.box.contains(x, y)) { h.action(); return true }
                return false
            }
            TouchKind.DRAG_START -> {
                if (overflow <= 0f) return false
                dragY = y
                return true
            }
            TouchKind.DRAG, TouchKind.DRAG_END -> {
                scroll = (scroll + dragY - y).coerceIn(0f, overflow)
                dragY = y
                return true
            }
        }
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        hits.clear()
        val pad = s.text.textSize * 0.8f
        val rowH = s.text.fontSpacing * 1.6f
        // Tabs, flowing onto a second row on a narrow screen.
        var x = r.left + pad
        var y = r.top + pad * 0.6f
        for ((i, name) in TABS.withIndex()) {
            val w = s.text.measureText(name) + pad * 2
            if (x + w > r.right - pad && x > r.left + pad) { x = r.left + pad; y += rowH + pad * 0.4f }
            val b = tabBoxes[i]
            b.set(x, y, x + w, y + rowH)
            if (i == tab) c.drawRect(b, tabFill.apply { set(s.fill); alpha = 60 })
            c.drawRect(b, s.line)
            c.drawText(name, b.centerX() - s.text.measureText(name) / 2, b.centerY() - (s.text.ascent() + s.text.descent()) / 2, if (i == tab) s.text else s.dim)
            hits += Hit(RectF(b)) { open(i) }
            x += w + pad * 0.5f
        }
        val bottom = y + rowH + pad * 0.4f
        c.drawLine(r.left, bottom, r.right, bottom, s.line)
        content.set(r.left, bottom, r.right, r.bottom)
        c.save()
        c.clipRect(content)
        val left = content.left + pad
        val width = content.width() - 2 * pad
        var cy = content.top + pad - scroll
        cy = when (tab) {
            0 -> drawAbout(c, s, left, cy, width)
            1 -> drawControls(c, s, left, cy, width)
            2 -> drawBasics(c, s, left, cy, width)
            3 -> drawStyle(c, s, left, cy, width)
            4 -> drawTools(c, s, left, cy, width)
            else -> drawDesktops(c, s, left, cy, width)
        }
        c.restore()
        overflow = (cy + scroll + pad - content.bottom).coerceAtLeast(0f)
        scroll = scroll.coerceAtMost(overflow)
    }

    // ----------------------------------------------------------------- text

    /** Draws [text] wrapped to [width] from [x]; returns the y below it. */
    private fun para(c: Canvas, text: String, p: Paint, x: Float, y: Float, width: Float): Float {
        var cy = y
        val line = StringBuilder()
        for (word in text.split(' ')) {
            val trial = if (line.isEmpty()) word else "$line $word"
            if (line.isNotEmpty() && p.measureText(trial) > width) {
                c.drawText(line.toString(), x, cy - p.ascent(), p)
                cy += p.fontSpacing
                line.setLength(0)
                line.append(word)
            } else {
                line.setLength(0)
                line.append(trial)
            }
        }
        if (line.isNotEmpty()) { c.drawText(line.toString(), x, cy - p.ascent(), p); cy += p.fontSpacing }
        return cy
    }

    private fun drawAbout(c: Canvas, s: ToolStyle, x: Float, y0: Float, w: Float): Float {
        var y = y0
        c.drawText("WHAT IS THIS APP?", x, y - s.text.ascent(), s.text)
        y += s.text.fontSpacing * 1.6f
        for (p in HelpText.ABOUT) y = para(c, p, s.dim, x, y, w) + s.dim.fontSpacing * 0.5f
        return y
    }

    private fun drawControls(c: Canvas, s: ToolStyle, x: Float, y0: Float, w: Float): Float {
        var y = y0
        c.drawText("HOW TO CONTROL IT?", x, y - s.text.ascent(), s.text)
        y += s.text.fontSpacing * 1.6f
        keyPaint.set(s.text)
        val keyW = minOf(w * 0.42f, SplashScreen.SECTIONS.flatMap { it.rows }.maxOf { s.text.measureText(it.key) } + s.text.textSize)
        for (sec in SplashScreen.SECTIONS) {
            y += s.text.fontSpacing * 0.4f
            c.drawText(sec.title, x, y - s.dim.ascent(), s.dim)
            y += s.dim.fontSpacing * 1.2f
            for (row in sec.rows) {
                val a = para(c, row.key, s.text, x, y, keyW - s.text.textSize * 0.5f)
                val b = para(c, row.what, s.dim, x + keyW, y, w - keyW)
                y = max(a, b) + s.text.fontSpacing * 0.25f
            }
        }
        return y
    }

    private fun drawStyle(c: Canvas, s: ToolStyle, x: Float, y0: Float, w: Float): Float {
        var y = y0
        c.drawText("STYLE AND SECURITY", x, y - s.text.ascent(), s.text)
        y += s.text.fontSpacing * 1.6f
        for ((head, body) in HelpText.STYLE) {
            c.drawText(head, x, y - s.text.ascent(), s.text)
            y += s.text.fontSpacing
            y = para(c, body, s.dim, x, y, w) + s.dim.fontSpacing * 0.6f
        }
        return y
    }

    private fun drawBasics(c: Canvas, s: ToolStyle, x: Float, y0: Float, w: Float): Float {
        var y = y0
        c.drawText("WHAT CAN I DO?", x, y - s.text.ascent(), s.text)
        y += s.text.fontSpacing * 1.6f
        for ((head, body) in HelpText.BASICS) {
            c.drawText(head, x, y - s.text.ascent(), s.text)
            y += s.text.fontSpacing
            y = para(c, body, s.dim, x, y, w) + s.dim.fontSpacing * 0.6f
        }
        return y
    }

    /** A registry: [names] as buttons that flow across the width; a tap opens [item]. */
    private fun buttons(c: Canvas, s: ToolStyle, names: List<String>, x: Float, y0: Float, w: Float): Float {
        val pad = s.text.textSize * 0.6f
        val h = s.text.fontSpacing * 1.5f
        var cx = x
        var y = y0
        for ((i, n) in names.withIndex()) {
            val bw = s.text.measureText(n) + pad * 2
            if (cx + bw > x + w && cx > x) { cx = x; y += h + pad * 0.5f }
            val b = RectF(cx, y, cx + bw, y + h)
            c.drawRect(b, s.line)
            c.drawText(n, b.left + pad, b.centerY() - (s.text.ascent() + s.text.descent()) / 2, s.text)
            if (b.bottom > content.top && b.top < content.bottom) hits += Hit(b) { open(tab, i) }
            cx += bw + pad * 0.6f
        }
        return y + h + pad
    }

    private fun back(c: Canvas, s: ToolStyle, x: Float, y: Float): Float {
        val pad = s.text.textSize * 0.6f
        val label = "< BACK TO THE LIST"
        val b = RectF(x, y, x + s.text.measureText(label) + pad * 2, y + s.text.fontSpacing * 1.5f)
        c.drawRect(b, s.line)
        c.drawText(label, b.left + pad, b.centerY() - (s.text.ascent() + s.text.descent()) / 2, s.text)
        hits += Hit(b) { open(tab) }
        return b.bottom + pad
    }

    private fun drawTools(c: Canvas, s: ToolStyle, x: Float, y0: Float, w: Float): Float {
        val types = ToolRegistry.types
        var y = y0
        if (item in types.indices) {
            val t = types[item]
            y = back(c, s, x, y)
            c.drawText(t.label, x, y - s.text.ascent(), s.text)
            y += s.text.fontSpacing * 1.6f
            y = para(c, HelpText.tool(t.id), s.dim, x, y, w) + s.dim.fontSpacing * 0.6f
            c.drawText("ADD IT: MENU > SELECT TOOL > ${t.label}", x, y - s.dim.ascent(), s.dim)
            y += s.dim.fontSpacing
            return y
        }
        c.drawText("TOOLS  ${types.size}", x, y - s.text.ascent(), s.text)
        y += s.text.fontSpacing
        y = para(c, "TAP A TOOL TO SEE WHAT IT IS FOR.", s.dim, x, y, w) + s.dim.fontSpacing * 0.5f
        return buttons(c, s, types.map { it.label }, x, y, w)
    }

    private fun drawDesktops(c: Canvas, s: ToolStyle, x: Float, y0: Float, w: Float): Float {
        val all = Presets.all + Presets.blanks
        var y = y0
        if (item in all.indices) {
            val p = all[item]
            y = back(c, s, x, y)
            c.drawText(p.name, x, y - s.text.ascent(), s.text)
            y += s.text.fontSpacing * 1.6f
            y = para(c, p.about.uppercase(java.util.Locale.US), s.dim, x, y, w) + s.dim.fontSpacing * 0.6f
            val tools = Presets.toolsOf(p).mapNotNull { id -> ToolRegistry.byId(id)?.label }.distinct()
            if (tools.isNotEmpty()) y = para(c, "TOOLS: " + tools.joinToString(", "), s.dim, x, y, w) + s.dim.fontSpacing * 0.6f
            y = para(c, "USE IT: MENU > DESKTOPS > ${p.name}. IT REPLACES THE DESKTOP; SAVE ALL FIRST TO KEEP YOURS.", s.dim, x, y, w)
            return y
        }
        c.drawText("DESKTOPS  ${all.size}", x, y - s.text.ascent(), s.text)
        y += s.text.fontSpacing
        y = para(c, "READY-MADE LAYOUTS. TAP ONE TO SEE WHAT IS IN IT. THE BLANK ONES ARE EMPTY GRIDS TO FILL YOURSELF.", s.dim, x, y, w) + s.dim.fontSpacing * 0.5f
        return buttons(c, s, all.map { it.name }, x, y, w)
    }

    private companion object {
        val TABS = arrayOf("WHAT IS THIS?", "HOW TO CONTROL IT", "WHAT CAN I DO?", "STYLE AND SECURITY", "TOOLS", "DESKTOPS")
    }
}
