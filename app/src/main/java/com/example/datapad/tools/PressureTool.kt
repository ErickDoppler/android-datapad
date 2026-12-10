package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.SystemClock
import com.example.datapad.gauge.GaugeTool
import com.example.datapad.gauge.SensorSampler
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Barometer. Samples the pressure sensor every 10 s with the sensor off in
 * between, and reads the weather in it the way a barograph does: the change
 * over three hours.
 *
 * Publishes: hPa, trend (hPa per 3 h, once known), altM (standard atmosphere).
 */
class PressureTool(ctx: ToolContext) : GaugeTool(ctx) {

    override val title = "BAROMETER"
    override val unit = "hPa"
    override val sampleMs = 10_000L
    override val graphMinRange = 2f
    override val graphDecimals = 1

    private val sampler = SensorSampler(
        ctx.sensors, Sensor.TYPE_PRESSURE, sampleMs,
        onSilent = { showStatus("NO READING", listOf("SENSOR IS SILENT")) },
    ) { v -> take(v[0]) }

    @Volatile
    private var hPa = Float.NaN
    @Volatile
    private var trend: Float? = null

    init {
        if (!sampler.present) showStatus("NO SENSOR")
    }

    override fun onRun(run: Boolean) {
        if (!sampler.present) return
        if (run) sampler.start() else sampler.stop()
    }

    private fun take(p: Float) {
        if (p <= 0f || p.isNaN()) return
        hPa = p
        val now = SystemClock.elapsedRealtime()
        val alt = SensorManager.getAltitude(SensorManager.PRESSURE_STANDARD_ATMOSPHERE, p)
        ctx.publish("hPa", p)
        ctx.publish("altM", alt)
        val t = history.rate(now, THREE_H, TEN_MIN, HALF_H, THREE_H)
        trend = t
        if (t != null) ctx.publish("trend", t)
        report(p, String.format(Locale.US, "%.1f", p), lines(t, alt))
    }

    private fun lines(t: Float?, alt: Float): List<String> = listOf(
        if (t == null) "TREND: WAIT 30 MIN" else String.format(Locale.US, "%+.1f/3H %s", t, word(t)),
        String.format(Locale.US, "ALT ~%.0f m STD", alt),
    )

    private fun word(t: Float) = when {
        abs(t) < 0.5f -> "STEADY"
        t >= 3.5f -> "RISING FAST"
        t > 0f -> "RISING"
        t <= -3.5f -> "FALLING FAST"
        else -> "FALLING"
    }

    override fun drawIcon(c: Canvas, box: RectF, s: ToolStyle, stroke: Paint) {
        // An aneroid dial, 950-1050 hPa over 270 degrees, and a needle.
        val cx = box.centerX()
        val cy = box.centerY()
        val rad = box.width() * 0.46f
        val arc = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
        c.drawArc(arc, 135f, 270f, false, stroke)
        for (k in 0..10) {
            val a = Math.toRadians(135.0 + 27.0 * k)
            val r0 = rad * (if (k % 5 == 0) 0.78f else 0.88f)
            c.drawLine(
                cx + (r0 * cos(a)).toFloat(), cy + (r0 * sin(a)).toFloat(),
                cx + (rad * cos(a)).toFloat(), cy + (rad * sin(a)).toFloat(), stroke,
            )
        }
        val p = hPa
        if (status != null || p.isNaN()) return
        val f = ((p - 950f) / 100f).coerceIn(0f, 1f)
        val a = Math.toRadians(135.0 + 270.0 * f)
        val len = rad * 0.8f
        c.drawLine(cx, cy, cx + (len * cos(a)).toFloat(), cy + (len * sin(a)).toFloat(), s.needleLike(stroke))
        c.drawCircle(cx, cy, stroke.strokeWidth * 2, s.needle)
        // The trend as an arrow under the pivot.
        val t = trend ?: return
        val ay = cy + rad * 0.45f
        val h = rad * 0.18f
        val dir = if (abs(t) < 0.5f) 0f else if (t > 0) -1f else 1f
        if (dir == 0f) {
            c.drawLine(cx - h, ay, cx + h, ay, stroke)
        } else {
            c.drawLine(cx, ay - h * dir, cx, ay + h * dir, stroke)
            c.drawLine(cx, ay + h * dir, cx - h * 0.6f, ay + h * dir * 0.4f, stroke)
            c.drawLine(cx, ay + h * dir, cx + h * 0.6f, ay + h * dir * 0.4f, stroke)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        sampler.stop()
    }

    private companion object {
        const val TEN_MIN = 10 * 60_000L
        const val HALF_H = 30 * 60_000L
        const val THREE_H = 3 * 60 * 60_000L
    }
}
