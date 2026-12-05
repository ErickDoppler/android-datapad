package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.hardware.Sensor
import com.example.datapad.gauge.GaugeTool
import com.example.datapad.gauge.SensorSampler
import com.example.datapad.sensors.DisplayRotation
import com.example.datapad.sensors.ScreenAxes
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolStyle
import java.util.Locale
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Magnetometer: the strength of the magnetic field in microtesla, its
 * screen-frame components, and what that means. The Earth's own field is
 * 25-65 uT; much more means iron or a magnet nearby, which is how a phone
 * finds the steel in a wall or the speaker in a car door.
 *
 * Calibrated readings (TYPE_MAGNETIC_FIELD), sampled every second.
 *
 * Publishes: uT, x, y, z (screen frame, uT).
 */
class MagnetTool(ctx: ToolContext) : GaugeTool(ctx) {

    override val title = "MAGNET"
    override val unit = "uT"
    override val sampleMs = 1_000L
    override val graphMin = 0f
    override val graphMinRange = 20f

    private val tmp = FloatArray(3)

    private val sampler = SensorSampler(
        ctx.sensors, Sensor.TYPE_MAGNETIC_FIELD, sampleMs,
        onSilent = { showStatus("NO READING", listOf("SENSOR IS SILENT")) },
    ) { v -> take(v) }

    @Volatile
    private var field = Float.NaN

    init {
        if (!sampler.present) showStatus("NO SENSOR")
    }

    override fun onRun(run: Boolean) {
        if (!sampler.present) return
        if (run) sampler.start() else sampler.stop()
    }

    private fun take(v: FloatArray) {
        if (v.size < 3) return
        val s = ScreenAxes.toScreen(DisplayRotation.rotation, v[0], v[1], v[2], tmp)
        val total = sqrt(s[0] * s[0] + s[1] * s[1] + s[2] * s[2])
        if (!total.isFinite()) return
        field = total
        ctx.publish("uT", total)
        ctx.publish("x", s[0]); ctx.publish("y", s[1]); ctx.publish("z", s[2])
        report(total, String.format(Locale.US, "%.1f", total), listOf(
            describe(total),
            String.format(Locale.US, "X%+.0f Y%+.0f Z%+.0f", s[0], s[1], s[2]),
        ))
    }

    override fun drawIcon(c: Canvas, box: RectF, s: ToolStyle, stroke: Paint) {
        // A horseshoe magnet, poles down, with one field arc per 25 uT.
        val cx = box.centerX()
        val w = box.width()
        val top = box.top + w * 0.08f
        val outer = w * 0.26f
        val inner = w * 0.12f
        val legBottom = box.top + w * 0.55f
        val arcTop = top + outer
        c.drawArc(cx - outer, top, cx + outer, top + 2 * outer, 180f, 180f, false, stroke)
        c.drawArc(cx - inner, arcTop - inner, cx + inner, arcTop + inner, 180f, 180f, false, stroke)
        c.drawLine(cx - outer, arcTop, cx - outer, legBottom, stroke)
        c.drawLine(cx - inner, arcTop, cx - inner, legBottom, stroke)
        c.drawLine(cx + outer, arcTop, cx + outer, legBottom, stroke)
        c.drawLine(cx + inner, arcTop, cx + inner, legBottom, stroke)
        c.drawLine(cx - outer, legBottom, cx - inner, legBottom, stroke)
        c.drawLine(cx + inner, legBottom, cx + outer, legBottom, stroke)
        val pole = legBottom - w * 0.08f
        c.drawLine(cx - outer, pole, cx - inner, pole, stroke)
        c.drawLine(cx + inner, pole, cx + outer, pole, stroke)
        val f = field
        if (status != null || f.isNaN()) return
        // Field lines from pole to pole under the magnet.
        val arcs = min(6, 1 + (f / 25f).toInt())
        val mid = (outer + inner) / 2
        for (k in 1..arcs) {
            val rx = mid + k * w * 0.035f
            val ry = w * 0.06f * k
            c.drawArc(cx - rx, legBottom - ry, cx + rx, legBottom + ry, 0f, 180f, false, stroke)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        sampler.stop()
    }

    companion object {
        fun describe(uT: Float): String = when {
            uT < 20f -> "WEAK - SHIELDED?"
            uT <= 70f -> "EARTH FIELD"
            uT <= 200f -> "IRON NEARBY"
            else -> "MAGNET NEARBY"
        }
    }
}
