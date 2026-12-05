package com.example.datapad.weather

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.cos
import kotlin.math.sin

/** Line-drawn weather symbols, in the same hand as FORECAST's. One per tool: it keeps paths. */
class WeatherIcon {

    private val cloudPath = Path()
    private val puff = Path()

    /** [sky] in a square of side [w] centred on ([cx], [cy]). */
    fun draw(c: Canvas, sky: Sky, cx: Float, cy: Float, w: Float, stroke: Paint) {
        val left = cx - w / 2
        val top = cy - w / 2
        when (sky) {
            Sky.CLEAR -> sun(c, cx, cy, w * 0.2f, stroke)
            Sky.PARTLY -> {
                sun(c, left + w * 0.38f, top + w * 0.38f, w * 0.15f, stroke)
                cloud(c, left + w * 0.56f, top + w * 0.6f, w * 0.24f, stroke)
            }
            Sky.CLOUDY -> cloud(c, cx, top + w * 0.5f, w * 0.32f, stroke)
            Sky.FOG -> {
                cloud(c, cx, top + w * 0.36f, w * 0.28f, stroke)
                for (k in 0 until 3) {
                    val y = top + w * (0.66f + k * 0.1f)
                    c.drawLine(left + w * (0.2f + 0.05f * k), y, left + w * (0.8f - 0.05f * k), y, stroke)
                }
            }
            Sky.DRIZZLE -> {
                cloud(c, cx, top + w * 0.42f, w * 0.3f, stroke)
                rain(c, cx, top + w * 0.72f, w, 2, stroke)
            }
            Sky.RAIN -> {
                cloud(c, cx, top + w * 0.42f, w * 0.3f, stroke)
                rain(c, cx, top + w * 0.7f, w, 4, stroke)
            }
            Sky.SHOWERS -> {
                sun(c, left + w * 0.36f, top + w * 0.34f, w * 0.13f, stroke)
                cloud(c, left + w * 0.54f, top + w * 0.5f, w * 0.26f, stroke)
                rain(c, left + w * 0.54f, top + w * 0.72f, w, 3, stroke)
            }
            Sky.SNOW -> {
                cloud(c, cx, top + w * 0.42f, w * 0.3f, stroke)
                val r = w * 0.025f
                for (k in 0 until 3) {
                    val x = cx + (k - 1) * w * 0.14f
                    val y = top + w * (if (k == 1) 0.82f else 0.74f)
                    c.drawCircle(x, y, r, stroke)
                }
            }
            Sky.STORM -> {
                cloud(c, cx, top + w * 0.4f, w * 0.3f, stroke)
                rain(c, cx - w * 0.12f, top + w * 0.68f, w, 2, stroke)
                val bx = cx + w * 0.1f
                val by = top + w * 0.6f
                c.drawLine(bx, by, bx - w * 0.07f, by + w * 0.14f, stroke)
                c.drawLine(bx - w * 0.07f, by + w * 0.14f, bx + w * 0.03f, by + w * 0.14f, stroke)
                c.drawLine(bx + w * 0.03f, by + w * 0.14f, bx - w * 0.05f, by + w * 0.3f, stroke)
            }
            Sky.UNKNOWN -> c.drawText("?", cx - stroke.measureText("?") / 2, cy, stroke)
        }
    }

    private fun sun(c: Canvas, cx: Float, cy: Float, r: Float, stroke: Paint) {
        c.drawCircle(cx, cy, r, stroke)
        for (k in 0 until 8) {
            val a = Math.PI * k / 4
            c.drawLine(
                cx + (cos(a) * r * 1.35).toFloat(), cy + (sin(a) * r * 1.35).toFloat(),
                cx + (cos(a) * r * 1.8).toFloat(), cy + (sin(a) * r * 1.8).toFloat(), stroke,
            )
        }
    }

    /** A cloud [r] wide each side of [cx], its flat bottom at [cy] + r/2. */
    private fun cloud(c: Canvas, cx: Float, cy: Float, r: Float, stroke: Paint) {
        val base = cy + r * 0.5f
        cloudPath.reset()
        cloudPath.addRoundRect(cx - r, base - r * 0.7f, cx + r, base, r * 0.35f, r * 0.35f, Path.Direction.CW)
        puff.reset(); puff.addCircle(cx - r * 0.45f, base - r * 0.55f, r * 0.42f, Path.Direction.CW)
        cloudPath.op(puff, Path.Op.UNION)
        puff.reset(); puff.addCircle(cx + r * 0.05f, base - r * 0.85f, r * 0.55f, Path.Direction.CW)
        cloudPath.op(puff, Path.Op.UNION)
        puff.reset(); puff.addCircle(cx + r * 0.55f, base - r * 0.5f, r * 0.38f, Path.Direction.CW)
        cloudPath.op(puff, Path.Op.UNION)
        c.drawPath(cloudPath, stroke)
    }

    private fun rain(c: Canvas, cx: Float, top: Float, w: Float, n: Int, stroke: Paint) {
        val step = w * 0.09f
        val x0 = cx - step * (n - 1) / 2
        for (k in 0 until n) {
            val x = x0 + k * step
            c.drawLine(x, top, x - w * 0.03f, top + w * 0.1f, stroke)
        }
    }
}
