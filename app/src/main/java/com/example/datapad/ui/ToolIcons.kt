package com.example.datapad.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.example.datapad.tool.ToolIcon
import com.example.datapad.tool.ToolStyle

/**
 * Line drawings for areas too small for their tool, centred in the area and sized to fit it. They
 * are made of strokes in the theme colours, like everything else on the desktop. Main thread.
 */
object ToolIcons {

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val word = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val oval = RectF()

    /** Draws [icon] inside [r]; [label] is a live text under it (null for none). */
    fun draw(c: Canvas, icon: ToolIcon, r: RectF, s: ToolStyle, label: String? = null) {
        val k = minOf(r.width(), r.height()) * 0.38f // half the picture's size
        if (k < 6f) return
        val cx = r.centerX()
        val cy = r.centerY() - if (label != null) k * 0.12f else 0f
        line.set(s.text)
        line.style = Paint.Style.STROKE
        line.strokeWidth = maxOf(2f, k * 0.11f)
        line.strokeCap = Paint.Cap.ROUND
        line.strokeJoin = Paint.Join.ROUND
        line.alpha = 255
        word.set(s.text)
        word.style = Paint.Style.FILL
        word.typeface = android.graphics.Typeface.DEFAULT_BOLD
        when (icon) {
            ToolIcon.CAMERA -> camera(c, cx, cy, k)
            ToolIcon.GALLERY -> gallery(c, cx, cy, k)
            ToolIcon.PLAYER -> player(c, cx, cy, k)
            ToolIcon.PLAYLIST -> playlist(c, cx, cy, k)
            ToolIcon.ADSB -> satellite(c, cx, cy, k, "ADS-B", s)
            ToolIcon.GPS -> satellite(c, cx, cy, k, "GPS", s)
            ToolIcon.SPECTRUM -> mic(c, cx, cy, k, "SP", s.text.color)
            ToolIcon.WATERFALL -> mic(c, cx, cy, k, "WF", s.needle.color)
            ToolIcon.SENSORS -> gauges(c, cx, cy, k, s)
            ToolIcon.FORECAST -> barometer(c, cx, cy, k, s)
            ToolIcon.WEATHER -> cloud(c, cx, cy, k) // the tool draws its own when it has a report
            ToolIcon.NOTEPAD -> notepad(c, cx, cy, k)
            ToolIcon.SERIAL -> box(c, cx, cy, k, "TTL")
            ToolIcon.SSH -> box(c, cx, cy, k, "SSH")
            ToolIcon.SMS -> bubble(c, cx, cy, k)
            ToolIcon.DRAWING -> drawing(c, cx, cy, k, s)
            ToolIcon.KEYPAD -> keypad(c, cx, cy, k)
            ToolIcon.HELP -> help(c, cx, cy, k)
            ToolIcon.FLASHLIGHT -> flashlight(c, cx, cy, k)
            ToolIcon.WORLDCLOCK -> worldClock(c, cx, cy, k)
            ToolIcon.STOPWATCH -> stopwatch(c, cx, cy, k)
            ToolIcon.TIMER -> hourglass(c, cx, cy, k)
        }
        if (label != null) {
            word.textSize = k * 0.34f
            word.color = s.text.color
            c.drawText(label, cx - word.measureText(label) / 2, r.centerY() + k * 1.2f, word)
        }
    }

    /** [text] in the middle of ([cx], [cy]), as large as fits within [w] and [h]. */
    fun fit(c: Canvas, text: String, cx: Float, cy: Float, w: Float, h: Float, p: Paint) {
        p.textSize = h
        val tw = p.measureText(text)
        if (tw > w) p.textSize = h * w / tw
        c.drawText(text, cx - p.measureText(text) / 2, cy - (p.ascent() + p.descent()) / 2, p)
    }

    private fun camera(c: Canvas, x: Float, y: Float, k: Float) {
        c.drawRoundRect(x - k, y - k * 0.6f, x + k, y + k * 0.75f, k * 0.18f, k * 0.18f, line)
        c.drawCircle(x, y + k * 0.1f, k * 0.42f, line)
        path.reset()
        path.moveTo(x - k * 0.45f, y - k * 0.6f); path.lineTo(x - k * 0.25f, y - k * 0.95f)
        path.lineTo(x + k * 0.3f, y - k * 0.95f); path.lineTo(x + k * 0.5f, y - k * 0.6f)
        c.drawPath(path, line)
    }

    private fun gallery(c: Canvas, x: Float, y: Float, k: Float) {
        c.drawRoundRect(x - k, y - k * 0.75f, x + k, y + k * 0.75f, k * 0.12f, k * 0.12f, line)
        c.drawCircle(x - k * 0.45f, y - k * 0.3f, k * 0.17f, line)
        path.reset()
        path.moveTo(x - k, y + k * 0.55f); path.lineTo(x - k * 0.3f, y - k * 0.05f)
        path.lineTo(x + k * 0.15f, y + k * 0.35f); path.lineTo(x + k * 0.45f, y + k * 0.1f)
        path.lineTo(x + k, y + k * 0.55f)
        c.drawPath(path, line)
    }

    private fun triangle(c: Canvas, x: Float, y: Float, k: Float, p: Paint) {
        path.reset()
        path.moveTo(x - k * 0.35f, y - k * 0.5f); path.lineTo(x + k * 0.55f, y); path.lineTo(x - k * 0.35f, y + k * 0.5f); path.close()
        c.drawPath(path, p)
    }

    private fun player(c: Canvas, x: Float, y: Float, k: Float) {
        c.drawCircle(x, y, k * 0.95f, line)
        line.style = Paint.Style.FILL
        triangle(c, x, y, k * 0.95f, line)
        line.style = Paint.Style.STROKE
    }

    private fun playlist(c: Canvas, x: Float, y: Float, k: Float) {
        for (i in 0..2) {
            val yy = y - k * 0.6f + i * k * 0.6f
            if (i == 0) {
                line.style = Paint.Style.FILL
                triangle(c, x - k * 0.65f, yy, k * 0.5f, line)
                line.style = Paint.Style.STROKE
            } else {
                c.drawLine(x - k * 0.85f, yy, x - k * 0.55f, yy, line)
            }
            c.drawLine(x - k * 0.2f, yy, x + k * 0.95f, yy, line)
        }
    }

    /** A satellite, its name under it. */
    private fun satellite(c: Canvas, x: Float, y: Float, k: Float, name: String, s: ToolStyle) {
        val cy = y - k * 0.2f
        c.save()
        c.rotate(-35f, x, cy)
        c.drawRect(x - k * 0.22f, cy - k * 0.3f, x + k * 0.22f, cy + k * 0.3f, line)
        for (side in intArrayOf(-1, 1)) {
            val x0 = x + side * k * 0.3f
            val x1 = x + side * k * 0.95f
            c.drawRect(minOf(x0, x1), cy - k * 0.25f, maxOf(x0, x1), cy + k * 0.25f, line)
            val m = (x0 + x1) / 2
            c.drawLine(m, cy - k * 0.25f, m, cy + k * 0.25f, line)
        }
        c.drawLine(x, cy - k * 0.3f, x, cy - k * 0.55f, line)
        c.drawCircle(x, cy - k * 0.62f, k * 0.07f, line)
        c.restore()
        word.color = s.text.color
        fit(c, name, x, y + k * 0.85f, k * 1.9f, k * 0.5f, word)
    }

    /** A microphone with two letters over it: the microphone dim, the letters bright. */
    private fun mic(c: Canvas, x: Float, y: Float, k: Float, name: String, letters: Int) {
        line.alpha = 150
        c.drawRoundRect(x - k * 0.45f, y - k * 1.0f, x + k * 0.45f, y + k * 0.3f, k * 0.45f, k * 0.45f, line)
        oval.set(x - k * 0.8f, y - k * 0.5f, x + k * 0.8f, y + k * 0.8f)
        c.drawArc(oval, 0f, 180f, false, line)
        c.drawLine(x, y + k * 0.8f, x, y + k * 1.1f, line)
        c.drawLine(x - k * 0.4f, y + k * 1.1f, x + k * 0.4f, y + k * 1.1f, line)
        line.alpha = 255
        word.color = letters
        fit(c, name, x, y - k * 0.4f, k * 0.8f, k * 0.5f, word)
    }

    private fun gauges(c: Canvas, x: Float, y: Float, k: Float, s: ToolStyle) {
        val r = k * 0.5f
        val spots = arrayOf(floatArrayOf(-0.5f, -0.35f), floatArrayOf(0.5f, -0.35f), floatArrayOf(0f, 0.5f))
        val angles = floatArrayOf(-140f, -40f, -95f)
        for ((i, p) in spots.withIndex()) {
            val gx = x + p[0] * k * 1.2f
            val gy = y + p[1] * k * 1.2f
            oval.set(gx - r, gy - r, gx + r, gy + r)
            c.drawArc(oval, 180f, 180f, false, line)
            c.drawLine(gx - r, gy, gx + r, gy, line)
            val a = Math.toRadians(angles[i].toDouble())
            line.color = s.needle.color
            c.drawLine(gx, gy, gx + (r * 0.8f * Math.cos(a)).toFloat(), gy + (r * 0.8f * Math.sin(a)).toFloat(), line)
            line.color = s.text.color
        }
    }

    private fun barometer(c: Canvas, x: Float, y: Float, k: Float, s: ToolStyle) {
        val cy = y - k * 0.15f
        c.drawCircle(x, cy, k * 0.8f, line)
        for (i in 0..8) {
            val a = Math.toRadians(150.0 + i * 30.0)
            val ca = Math.cos(a).toFloat(); val sa = Math.sin(a).toFloat()
            c.drawLine(x + ca * k * 0.62f, cy + sa * k * 0.62f, x + ca * k * 0.76f, cy + sa * k * 0.76f, line)
        }
        val a = Math.toRadians(-40.0)
        line.color = s.needle.color
        c.drawLine(x, cy, x + (Math.cos(a) * k * 0.6f).toFloat(), cy + (Math.sin(a) * k * 0.6f).toFloat(), line)
        line.color = s.text.color
        word.color = s.text.color
        fit(c, "HPA", x, cy + k * 0.33f, k * 0.8f, k * 0.28f, word)
    }

    /** A cloud outline. */
    fun cloud(c: Canvas, x: Float, y: Float, k: Float) {
        path.reset()
        path.moveTo(x - k * 0.7f, y + k * 0.45f)
        path.cubicTo(x - k * 1.1f, y + k * 0.4f, x - k * 1.0f, y - k * 0.2f, x - k * 0.5f, y - k * 0.2f)
        path.cubicTo(x - k * 0.45f, y - k * 0.8f, x + k * 0.35f, y - k * 0.8f, x + k * 0.4f, y - k * 0.2f)
        path.cubicTo(x + k * 1.0f, y - k * 0.25f, x + k * 1.1f, y + k * 0.4f, x + k * 0.6f, y + k * 0.45f)
        path.close()
        c.drawPath(path, line)
    }

    private fun notepad(c: Canvas, x: Float, y: Float, k: Float) {
        path.reset()
        path.moveTo(x - k * 0.7f, y - k); path.lineTo(x + k * 0.3f, y - k); path.lineTo(x + k * 0.7f, y - k * 0.6f)
        path.lineTo(x + k * 0.7f, y + k); path.lineTo(x - k * 0.7f, y + k); path.close()
        c.drawPath(path, line)
        c.drawLine(x + k * 0.3f, y - k, x + k * 0.3f, y - k * 0.6f, line)
        c.drawLine(x + k * 0.3f, y - k * 0.6f, x + k * 0.7f, y - k * 0.6f, line)
        for (i in 0..3) c.drawLine(x - k * 0.45f, y - k * 0.3f + i * k * 0.4f, x + k * 0.45f, y - k * 0.3f + i * k * 0.4f, line)
    }

    /** A word in a square. */
    private fun box(c: Canvas, x: Float, y: Float, k: Float, text: String) {
        c.drawRoundRect(x - k * 0.95f, y - k * 0.95f, x + k * 0.95f, y + k * 0.95f, k * 0.15f, k * 0.15f, line)
        word.color = line.color
        fit(c, text, x, y, k * 1.5f, k * 0.8f, word)
    }

    private fun bubble(c: Canvas, x: Float, y: Float, k: Float) {
        path.reset()
        path.moveTo(x - k * 0.85f, y - k * 0.75f); path.lineTo(x + k * 0.85f, y - k * 0.75f)
        path.lineTo(x + k * 0.85f, y + k * 0.45f); path.lineTo(x - k * 0.1f, y + k * 0.45f)
        path.lineTo(x - k * 0.55f, y + k * 0.95f); path.lineTo(x - k * 0.55f, y + k * 0.45f)
        path.lineTo(x - k * 0.85f, y + k * 0.45f); path.close()
        c.drawPath(path, line)
        word.color = line.color
        fit(c, "SMS", x, y - k * 0.15f, k * 1.35f, k * 0.6f, word)
    }

    /** A pencil and a brush crossed. */
    private fun drawing(c: Canvas, x: Float, y: Float, k: Float, s: ToolStyle) {
        // Pencil, from lower left up to the right.
        c.save()
        c.rotate(45f, x, y)
        c.drawRect(x - k * 0.13f, y - k * 0.95f, x + k * 0.13f, y + k * 0.45f, line)
        path.reset()
        path.moveTo(x - k * 0.13f, y + k * 0.45f); path.lineTo(x, y + k * 0.95f); path.lineTo(x + k * 0.13f, y + k * 0.45f)
        c.drawPath(path, line)
        c.drawLine(x - k * 0.13f, y - k * 0.7f, x + k * 0.13f, y - k * 0.7f, line)
        c.restore()
        // Brush, from lower right up to the left: handle, ferrule and tuft.
        c.save()
        c.rotate(-45f, x, y)
        line.color = s.needle.color
        c.drawLine(x, y - k * 0.95f, x, y + k * 0.1f, line)
        c.drawRect(x - k * 0.12f, y + k * 0.1f, x + k * 0.12f, y + k * 0.4f, line)
        path.reset()
        path.moveTo(x - k * 0.12f, y + k * 0.4f); path.cubicTo(x - k * 0.2f, y + k * 0.8f, x, y + k * 1.0f, x, y + k * 1.0f)
        path.cubicTo(x, y + k * 1.0f, x + k * 0.2f, y + k * 0.8f, x + k * 0.12f, y + k * 0.4f)
        c.drawPath(path, line)
        line.color = s.text.color
        c.restore()
    }

    private fun help(c: Canvas, x: Float, y: Float, k: Float) {
        c.drawCircle(x, y, k * 0.95f, line)
        word.textSize = k * 1.5f
        c.drawText("?", x - word.measureText("?") / 2, y - (word.ascent() + word.descent()) / 2, word)
    }

    /** A torch seen from the side: the head, the body, a switch, and rays from the lens. */
    private fun flashlight(c: Canvas, x: Float, y: Float, k: Float) {
        path.reset()
        path.moveTo(x - k * 0.55f, y - k * 0.1f); path.lineTo(x - k * 0.3f, y - k * 0.1f)
        path.lineTo(x - k * 0.3f, y + k * 0.95f); path.lineTo(x + k * 0.3f, y + k * 0.95f)
        path.lineTo(x + k * 0.3f, y - k * 0.1f); path.lineTo(x + k * 0.55f, y - k * 0.1f)
        path.lineTo(x + k * 0.4f, y - k * 0.5f); path.lineTo(x - k * 0.4f, y - k * 0.5f)
        path.close()
        c.drawPath(path, line)
        c.drawLine(x, y + k * 0.15f, x, y + k * 0.45f, line)
        for (a in -1..1) c.drawLine(x + a * k * 0.5f, y - k * 0.7f - Math.abs(a) * 0.0f, x + a * k * 0.85f, y - k * 1.0f, line)
    }

    private fun worldClock(c: Canvas, x: Float, y: Float, k: Float) {
        c.drawCircle(x, y, k * 0.95f, line)
        oval.set(x - k * 0.4f, y - k * 0.95f, x + k * 0.4f, y + k * 0.95f)
        c.drawOval(oval, line)
        c.drawLine(x - k * 0.95f, y, x + k * 0.95f, y, line)
        c.drawLine(x, y - k * 0.95f, x, y + k * 0.95f, line)
        // Hands over the globe.
        c.drawLine(x, y, x, y - k * 0.55f, line)
        c.drawLine(x, y, x + k * 0.4f, y + k * 0.2f, line)
    }

    private fun stopwatch(c: Canvas, x: Float, y: Float, k: Float) {
        c.drawCircle(x, y + k * 0.12f, k * 0.82f, line)
        c.drawLine(x - k * 0.2f, y - k * 0.95f, x + k * 0.2f, y - k * 0.95f, line)
        c.drawLine(x, y - k * 0.95f, x, y - k * 0.7f, line)
        c.drawLine(x + k * 0.6f, y - k * 0.55f, x + k * 0.8f, y - k * 0.75f, line)
        c.drawLine(x, y + k * 0.12f, x + k * 0.4f, y - k * 0.28f, line)
    }

    private fun hourglass(c: Canvas, x: Float, y: Float, k: Float) {
        c.drawLine(x - k * 0.6f, y - k * 0.95f, x + k * 0.6f, y - k * 0.95f, line)
        c.drawLine(x - k * 0.6f, y + k * 0.95f, x + k * 0.6f, y + k * 0.95f, line)
        path.reset()
        path.moveTo(x - k * 0.5f, y - k * 0.95f); path.lineTo(x - k * 0.5f, y - k * 0.6f); path.lineTo(x, y)
        path.lineTo(x - k * 0.5f, y + k * 0.6f); path.lineTo(x - k * 0.5f, y + k * 0.95f)
        path.moveTo(x + k * 0.5f, y - k * 0.95f); path.lineTo(x + k * 0.5f, y - k * 0.6f); path.lineTo(x, y)
        path.lineTo(x + k * 0.5f, y + k * 0.6f); path.lineTo(x + k * 0.5f, y + k * 0.95f)
        c.drawPath(path, line)
        // Sand in the lower half.
        line.style = Paint.Style.FILL
        path.reset()
        path.moveTo(x - k * 0.32f, y + k * 0.8f); path.lineTo(x, y + k * 0.35f); path.lineTo(x + k * 0.32f, y + k * 0.8f); path.close()
        c.drawPath(path, line)
        line.style = Paint.Style.STROKE
    }

    private fun keypad(c: Canvas, x: Float, y: Float, k: Float) {
        c.drawRoundRect(x - k * 0.7f, y - k, x + k * 0.7f, y + k, k * 0.15f, k * 0.15f, line)
        line.style = Paint.Style.FILL
        for (row in 0..3) for (col in 0..2) {
            c.drawCircle(x + (col - 1) * k * 0.4f, y - k * 0.66f + row * k * 0.44f, k * 0.1f, line)
        }
        line.style = Paint.Style.STROKE
    }
}
