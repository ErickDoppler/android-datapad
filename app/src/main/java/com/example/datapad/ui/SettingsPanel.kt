package com.example.datapad.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.example.datapad.desk.Desktop
import com.example.datapad.desk.Theme
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * SETTINGS: the desktop's colours. Main colour, background colour and frame
 * colour each have a row of quick picks and hue / saturation / brightness
 * sliders; frame brightness has one slider. Changes show at once while a
 * slider moves and are saved when it is let go.
 *
 * Each colour is edited as HSV held here, not re-derived from the stored RGB
 * on every move, so dragging saturation to 0 and back does not lose the hue.
 */
class SettingsPanel(private val desktop: Desktop) : Panel {

    override val title = "SETTINGS"

    private class ColourBlock(val label: String, val get: (Theme) -> Int, val with: (Theme, Int) -> Theme) {
        var hsv = FloatArray(3)
    }

    private val blocks = listOf(
        ColourBlock("MAIN COLOUR", { it.main }, { t, c -> t.copy(main = c) }),
        ColourBlock("BACKGROUND", { it.background }, { t, c -> t.copy(background = c) }),
        ColourBlock("FRAME COLOUR", { it.frame }, { t, c -> t.copy(frame = c) }),
    )

    init {
        reload()
    }

    private fun reload() {
        for (b in blocks) b.hsv = Theme.toHsv(b.get(desktop.theme))
    }

    /** A slider: which block and channel (0 h, 1 s, 2 v), or block -1 for frame brightness. */
    private class Slider(val block: Int, val channel: Int, val label: String, val row: RectF, val track: RectF)

    private class Swatch(val block: Int, val colour: Int, val box: RectF)

    private val sliders = ArrayList<Slider>()
    private val swatches = ArrayList<Swatch>()
    private val defaults = RectF()
    private var dragging: Slider? = null

    // ---------------------------------------------------------------- editing

    private fun value(sl: Slider): Float =
        if (sl.block < 0) desktop.theme.frameBrightness
        else blocks[sl.block].hsv[sl.channel] / (if (sl.channel == 0) 360f else 1f)

    private fun set(sl: Slider, pos: Float, save: Boolean) {
        val p = pos.coerceIn(0f, 1f)
        if (sl.block < 0) {
            desktop.setTheme(desktop.theme.copy(frameBrightness = p), save)
            return
        }
        val b = blocks[sl.block]
        b.hsv[sl.channel] = if (sl.channel == 0) p * 360f else p
        desktop.setTheme(b.with(desktop.theme, Theme.hsv(b.hsv[0], b.hsv[1], b.hsv[2])), save)
    }

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        when (kind) {
            TouchKind.TAP -> {
                swatches.firstOrNull { it.box.contains(x, y) }?.let { sw ->
                    val b = blocks[sw.block]
                    b.hsv = Theme.toHsv(sw.colour)
                    desktop.setTheme(b.with(desktop.theme, sw.colour))
                    return true
                }
                if (defaults.contains(x, y)) {
                    desktop.setTheme(Theme())
                    reload()
                    return true
                }
                sliders.firstOrNull { it.row.contains(x, y) && x >= it.track.left - it.track.height() }
                    ?.let { set(it, pos(it, x), save = true) }
            }
            TouchKind.DRAG_START -> {
                dragging = sliders.firstOrNull { it.row.contains(x, y) } ?: return false
            }
            TouchKind.DRAG -> dragging?.let { set(it, pos(it, x), save = false) }
            TouchKind.DRAG_END -> {
                dragging?.let { set(it, pos(it, x), save = true) }
                dragging = null
            }
        }
        return true
    }

    private fun pos(sl: Slider, x: Float) = (x - sl.track.left) / sl.track.width()

    override fun onClosed() {
        dragging = null
    }

    // ---------------------------------------------------------------- drawing

    private val swatchPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thick = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        thick.set(s.fill)
        thick.style = Paint.Style.STROKE
        thick.strokeWidth = max(3f, s.text.textSize * 0.18f)
        thick.strokeCap = Paint.Cap.ROUND

        sliders.clear()
        swatches.clear()
        val pad = s.text.textSize * 0.8f
        val line = s.text.fontSpacing
        val btnH = line * 1.6f
        val bottom = r.bottom - pad - btnH - pad
        val cols = if (r.width() > s.text.measureText("X") * 70) 2 else 1
        val colW = (r.width() - pad * (cols + 1)) / cols
        val rowH = line * 1.45f

        // Each colour block: heading + swatch, quick picks, three sliders. Then frame brightness.
        var col = 0
        var y = r.top + pad
        val blockH = rowH * 5.2f
        for ((i, b) in blocks.withIndex()) {
            if (y + blockH > bottom && col < cols - 1) { col++; y = r.top + pad }
            val left = r.left + pad + col * (colW + pad)
            y = drawBlock(c, s, i, b, left, y, colW, rowH) + rowH * 0.4f
        }
        if (y + rowH * 2 > bottom && col < cols - 1) { col++; y = r.top + pad }
        val left = r.left + pad + col * (colW + pad)
        c.drawText("FRAME BRIGHTNESS", left, y - s.dim.ascent(), s.dim)
        y += rowH
        slider(c, s, Slider(-1, 0, "", RectF(left, y, left + colW, y + rowH), RectF()), String.format(Locale.US, "%d %%", Math.round(desktop.theme.frameBrightness * 100)))

        // A preview of the frame on the background, at the chosen brightness.
        y += rowH * 1.3f
        if (y + rowH * 2 < bottom) {
            val t = desktop.theme
            val box = RectF(left, y, left + colW, min(bottom, y + rowH * 3))
            swatchPaint.style = Paint.Style.FILL
            swatchPaint.color = t.background
            c.drawRect(box, swatchPaint)
            swatchPaint.style = Paint.Style.STROKE
            swatchPaint.strokeWidth = 2f
            swatchPaint.color = t.frameLine
            c.drawRect(box, swatchPaint)
            c.drawLine(box.centerX(), box.top, box.centerX(), box.bottom, swatchPaint)
            swatchPaint.style = Paint.Style.FILL
            swatchPaint.color = t.main
            swatchPaint.textSize = s.text.textSize
            swatchPaint.typeface = s.text.typeface
            c.drawText("12:00", box.left + pad, box.centerY() + s.text.textSize / 3, swatchPaint)
            swatchPaint.color = t.dim
            c.drawText("PREVIEW", box.centerX() + pad, box.centerY() + s.text.textSize / 3, swatchPaint)
        }

        // DEFAULTS at the bottom.
        defaults.set(r.left + pad, r.bottom - pad - btnH, r.right - pad, r.bottom - pad)
        c.drawRect(defaults, s.line)
        val label = "DEFAULTS"
        c.drawText(label, defaults.centerX() - s.text.measureText(label) / 2,
            defaults.centerY() - (s.text.ascent() + s.text.descent()) / 2, s.text)
    }

    private fun drawBlock(c: Canvas, s: ToolStyle, i: Int, b: ColourBlock, left: Float, top: Float, w: Float, rowH: Float): Float {
        var y = top
        val colour = b.get(desktop.theme)
        // Heading with the colour itself and its code.
        c.drawText(b.label, left, y - s.dim.ascent(), s.dim)
        val code = Theme.hex(colour)
        c.drawText(code, left + w - s.text.measureText(code), y - s.dim.ascent(), s.text)
        val sw = RectF(left + s.dim.measureText(b.label + "  "), y, 0f, y + s.dim.fontSpacing * 0.9f)
        sw.right = sw.left + sw.height() * 2.5f
        swatchPaint.style = Paint.Style.FILL
        swatchPaint.color = colour
        c.drawRect(sw, swatchPaint)
        c.drawRect(sw, s.line)
        y += rowH

        // Quick picks.
        val n = Theme.PRESETS.size
        val gap = rowH * 0.15f
        val side = min(rowH * 0.85f, (w - gap * (n - 1)) / n)
        for ((k, p) in Theme.PRESETS.withIndex()) {
            val box = RectF(left + k * (side + gap), y, left + k * (side + gap) + side, y + side)
            swatchPaint.color = p
            c.drawRect(box, swatchPaint)
            c.drawRect(box, if (p == colour) thick else s.line)
            swatches += Swatch(i, p, box)
        }
        y += rowH

        val names = arrayOf("HUE", "SATURATION", "BRIGHTNESS")
        for (ch in 0 until 3) {
            val v = b.hsv[ch]
            val text = if (ch == 0) "${v.toInt()}°" else "${Math.round(v * 100)} %"
            slider(c, s, Slider(i, ch, names[ch], RectF(left, y, left + w, y + rowH), RectF()), text)
            y += rowH
        }
        return y
    }

    /** Draws a slider row and registers it for touch. */
    private fun slider(c: Canvas, s: ToolStyle, proto: Slider, text: String) {
        val row = proto.row
        val labelW = s.dim.measureText("BRIGHTNESS  ")
        val valueW = s.text.measureText(" 100 %")
        val track = RectF(row.left + labelW, row.top + row.height() * 0.3f, row.right - valueW, row.top + row.height() * 0.7f)
        val sl = Slider(proto.block, proto.channel, proto.label, row, track)
        sliders += sl
        val ty = row.centerY() - (s.text.ascent() + s.text.descent()) / 2
        c.drawText(sl.label, row.left, ty, s.dim)
        c.drawText(text, row.right - s.text.measureText(text), ty, s.text)
        val cy = track.centerY()
        if (sl.block >= 0 && sl.channel == 0) {
            // The hue track shows the hues themselves.
            val b = blocks[sl.block]
            val steps = 36
            swatchPaint.style = Paint.Style.STROKE
            swatchPaint.strokeWidth = thick.strokeWidth
            for (k in 0 until steps) {
                swatchPaint.color = Theme.hsv(k * 10f, max(0.6f, b.hsv[1]), max(0.6f, b.hsv[2]))
                val x0 = track.left + track.width() * k / steps
                c.drawLine(x0, cy, x0 + track.width() / steps, cy, swatchPaint)
            }
            swatchPaint.style = Paint.Style.FILL
        } else {
            c.drawLine(track.left, cy, track.right, cy, s.line)
        }
        val x = track.left + track.width() * value(sl).coerceIn(0f, 1f)
        if (!(sl.block >= 0 && sl.channel == 0)) c.drawLine(track.left, cy, x, cy, thick)
        c.drawCircle(x, cy, track.height() * 0.45f, s.fill)
    }
}
