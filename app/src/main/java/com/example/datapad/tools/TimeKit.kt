package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.example.datapad.tool.ToolStyle
import com.example.datapad.ui.TextFit
import java.util.Locale

/** What the stopwatch, the timer and the world clock draw and format alike. Main thread. */
internal object TimeKit {
    private val scratch = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tri = Path()

    /** "1:02:03", or "02:03" under the hour; [tenths] adds ".4". */
    fun clock(ms: Long, tenths: Boolean = false): String {
        val t = maxOf(0L, ms)
        val s = t / 1000
        val h = s / 3600
        val m = (s / 60) % 60
        val body = if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s % 60) else String.format(Locale.US, "%02d:%02d", m, s % 60)
        return if (tenths) body + "." + (t / 100 % 10) else body
    }

    /** A framed button with a centred [label]; [lit] fills it faintly. */
    fun button(c: Canvas, b: RectF, label: String, s: ToolStyle, lit: Boolean = false) {
        if (lit) {
            scratch.set(s.fill)
            scratch.style = Paint.Style.FILL
            scratch.alpha = 70
            c.drawRect(b, scratch)
        }
        c.drawRect(b, s.line)
        TextFit.centred(c, label, b.centerX(), b.centerY() - (s.text.ascent() + s.text.descent()) / 2, b.width() * 0.88f, s.text)
    }

    /** [s].big sized to show [sample] within [w] x [h]. */
    fun bigFor(s: ToolStyle, sample: String, w: Float, h: Float, into: Paint): Paint {
        into.set(s.big)
        into.textSize = maxOf(6f, minOf(h, s.big.textSize * 2.4f))
        val tw = into.measureText(sample)
        if (tw > w && tw > 0f) into.textSize = into.textSize * w / tw
        return into
    }

    /** A small filled triangle pointing up or down, centred on ([x], [y]). */
    fun arrow(c: Canvas, x: Float, y: Float, k: Float, up: Boolean, s: ToolStyle) {
        scratch.set(s.fill)
        scratch.style = Paint.Style.FILL
        scratch.alpha = 200
        tri.reset()
        val d = if (up) -1f else 1f
        tri.moveTo(x - k, y - d * k * 0.5f)
        tri.lineTo(x + k, y - d * k * 0.5f)
        tri.lineTo(x, y + d * k * 0.6f)
        tri.close()
        c.drawPath(tri, scratch)
    }
}
