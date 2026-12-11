package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.RectF
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolStyle

/**
 * A button for HELP. It draws as the "?" icon at every size (the area's registry entry has an icon,
 * so a small area shows it); a tap anywhere on it opens the help, which the desktop view does itself.
 * It runs nothing, so it costs nothing.
 */
class HelpTool(ctx: ToolContext) : Tool(ctx) {
    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val pad = s.text.textSize * 0.5f
        c.drawText("HELP", r.left + pad, r.top + pad - s.dim.ascent(), s.dim)
        c.drawText("TAP TO OPEN", r.left + pad, r.top + pad - s.dim.ascent() + s.text.fontSpacing * 1.4f, s.text)
    }
}
