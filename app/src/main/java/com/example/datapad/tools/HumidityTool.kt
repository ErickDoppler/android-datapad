package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.hardware.Sensor
import com.example.datapad.gauge.GaugeTool
import com.example.datapad.gauge.SensorSampler
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolStyle
import java.util.Locale
import kotlin.math.ln

/**
 * Hygrometer: relative humidity every 10 s, and with an ambient temperature
 * sensor as well, the temperature and the dew point. Both sensors are off
 * between readings. Phones that have these measure the air inside the case,
 * which runs warm and dry while the phone works; the tool says what it reads.
 *
 * Publishes: rh (%), tempC and dewC when there is a thermometer.
 */
class HumidityTool(ctx: ToolContext) : GaugeTool(ctx) {

    override val title = "HUMIDITY"
    override val unit = "%RH"
    override val sampleMs = 10_000L
    override val graphMin = 0f
    override val graphMax = 100f
    override val graphMinRange = 10f

    private val rhSampler = SensorSampler(
        ctx.sensors, Sensor.TYPE_RELATIVE_HUMIDITY, sampleMs,
        onSilent = { showStatus("NO READING", listOf("SENSOR IS SILENT")) },
    ) { v -> take(v[0]) }
    private val tSampler = SensorSampler(ctx.sensors, Sensor.TYPE_AMBIENT_TEMPERATURE, sampleMs) { v -> tempC = v[0] }

    @Volatile
    private var rh = Float.NaN
    @Volatile
    private var tempC = Float.NaN

    init {
        if (!rhSampler.present) showStatus("NO SENSOR")
    }

    override fun onRun(run: Boolean) {
        if (!rhSampler.present) return
        if (run) {
            if (tSampler.present) tSampler.start()
            rhSampler.start()
        } else {
            rhSampler.stop()
            tSampler.stop()
        }
    }

    private fun take(v: Float) {
        if (v.isNaN() || v < 0f || v > 100.5f) return
        rh = v
        ctx.publish("rh", v)
        val lines = ArrayList<String>()
        val t = tempC
        if (!t.isNaN()) {
            ctx.publish("tempC", t)
            val dew = dewPoint(t, v)
            if (!dew.isNaN()) ctx.publish("dewC", dew)
            lines += String.format(Locale.US, "%.1f°C", t)
            if (!dew.isNaN()) lines += String.format(Locale.US, "DEW %.1f°C", dew)
        } else {
            lines += "NO THERMOMETER"
        }
        report(v, String.format(Locale.US, "%.0f", v), lines)
    }

    private val drop = Path()

    override fun drawIcon(c: Canvas, box: RectF, s: ToolStyle, stroke: Paint) {
        // A drop, filled from the bottom to the humidity.
        val w = box.width()
        val cx = box.centerX()
        val r = w * 0.3f
        val cy = box.bottom - w * 0.06f - r
        drop.reset()
        drop.moveTo(cx, box.top + w * 0.04f)
        drop.cubicTo(cx + r * 0.35f, cy - r * 1.1f, cx + r, cy - r * 0.6f, cx + r, cy)
        drop.arcTo(RectF(cx - r, cy - r, cx + r, cy + r), 0f, 180f, false)
        drop.cubicTo(cx - r, cy - r * 0.6f, cx - r * 0.35f, cy - r * 1.1f, cx, box.top + w * 0.04f)
        drop.close()
        val v = rh
        if (status == null && !v.isNaN()) {
            val top = box.top + w * 0.04f
            val bottom = cy + r
            c.save()
            c.clipRect(box.left, bottom - (bottom - top) * v / 100f, box.right, bottom)
            c.drawPath(drop, s.fill)
            c.restore()
        }
        c.drawPath(drop, stroke)
    }

    override fun onDestroy() {
        super.onDestroy()
        rhSampler.stop()
        tSampler.stop()
    }

    companion object {
        /** Magnus formula (Sonntag constants), good to ~0.4 °C over -45..60 °C. NaN at 0 %. */
        fun dewPoint(tC: Float, rh: Float): Float {
            if (rh <= 0f) return Float.NaN
            val g = ln(rh / 100.0) + 17.62 * tC / (243.12 + tC)
            return (243.12 * g / (17.62 - g)).toFloat()
        }
    }
}
