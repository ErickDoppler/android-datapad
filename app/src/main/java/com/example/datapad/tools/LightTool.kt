package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.hardware.Sensor
import com.example.datapad.gauge.GaugeTool
import com.example.datapad.gauge.SensorSampler
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolStyle
import java.util.Locale
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.sin

/**
 * Light meter: illuminance in lux from the ambient light sensor, what that
 * means (dark ... direct sun) and the exposure value a photographer would
 * set. Light spans five decades, so the graph is logarithmic.
 *
 * The sensor sits behind the front glass next to the earpiece: it measures
 * what falls on the screen.
 *
 * Publishes: lux, ev.
 */
class LightTool(ctx: ToolContext) : GaugeTool(ctx) {

    override val title = "LIGHT"
    override val unit = "lx"
    override val sampleMs = 1_000L
    override val graphMin = 0f
    override val graphMinRange = 2f // decades
    override val graphLog = true

    private val sampler = SensorSampler(
        ctx.sensors, Sensor.TYPE_LIGHT, sampleMs,
        onSilent = { showStatus("NO READING", listOf("SENSOR IS SILENT")) },
    ) { v -> take(v[0]) }

    @Volatile
    private var lux = Float.NaN

    init {
        if (!sampler.present) showStatus("NO SENSOR")
    }

    override fun onRun(run: Boolean) {
        if (!sampler.present) return
        if (run) sampler.start() else sampler.stop()
    }

    private fun take(v: Float) {
        if (v.isNaN() || v < 0f) return
        lux = v
        val ev = ev100(v)
        ctx.publish("lux", v)
        if (ev.isFinite()) ctx.publish("ev", ev)
        val text = if (v < 10f) String.format(Locale.US, "%.1f", v) else String.format(Locale.US, "%.0f", v)
        report(v, text, listOf(describe(v), if (ev.isFinite()) String.format(Locale.US, "EV %.1f (ISO 100)", ev) else "EV --"))
    }

    override fun drawIcon(c: Canvas, box: RectF, s: ToolStyle, stroke: Paint) {
        // A sun: the core always, rays growing with every decade of light.
        val cx = box.centerX()
        val cy = box.centerY()
        val core = box.width() * 0.18f
        c.drawCircle(cx, cy, core, stroke)
        val v = lux
        if (status != null || v.isNaN()) return
        val f = (log10(v + 1f) / 5f).coerceIn(0f, 1f) // 1 lx .. 100 klx
        c.drawCircle(cx, cy, core * (0.25f + 0.75f * f), s.fill)
        val inner = core * 1.35f
        val outer = inner + (box.width() * 0.46f - inner) * f
        if (outer - inner < stroke.strokeWidth) return
        for (k in 0 until 12) {
            val a = Math.PI * 2 * k / 12
            c.drawLine(
                cx + (inner * cos(a)).toFloat(), cy + (inner * sin(a)).toFloat(),
                cx + (outer * cos(a)).toFloat(), cy + (outer * sin(a)).toFloat(), stroke,
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        sampler.stop()
    }

    companion object {
        /** Exposure value at ISO 100 for incident light: EV = log2(lux / 2.5). */
        fun ev100(lux: Float): Float = if (lux <= 0f) Float.NEGATIVE_INFINITY else (ln(lux / 2.5) / ln(2.0)).toFloat()

        fun describe(lux: Float): String = when {
            lux < 1f -> "DARK"
            lux < 50f -> "DIM"
            lux < 500f -> "INDOOR"
            lux < 5_000f -> "BRIGHT / OVERCAST"
            lux < 30_000f -> "DAYLIGHT"
            else -> "DIRECT SUN"
        }
    }
}
