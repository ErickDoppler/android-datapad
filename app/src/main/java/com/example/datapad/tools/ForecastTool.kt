package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.hardware.Sensor
import android.os.SystemClock
import com.example.datapad.gauge.GaugeTool
import com.example.datapad.gauge.SensorSampler
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolStyle
import com.example.datapad.nav.Units
import org.json.JSONObject
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/**
 * Weather forecast from the barometer alone, by the Zambretti rules: the
 * sea-level pressure and its three-hour trend give a forecast for the next
 * half day. The trend needs history, so a fresh start shows the pressure and
 * waits 30 minutes before forecasting.
 *
 * Station pressure is reduced to sea level with the altitude set in the menu
 * (ALTITUDE cycles); left at 0 the forecast is right only near the sea.
 *
 * Publishes: hPa (sea level), z (Zambretti number), forecast (text).
 */
class ForecastTool(ctx: ToolContext) : GaugeTool(ctx) {

    override val title = "FORECAST"
    override val unit = "hPa"
    override val sampleMs = 10_000L
    override val graphMinRange = 2f
    override val graphDecimals = 1

    private var altIdx = 0

    private val sampler = SensorSampler(
        ctx.sensors, Sensor.TYPE_PRESSURE, sampleMs,
        onSilent = { showStatus("NO READING", listOf("SENSOR IS SILENT")) },
    ) { v -> take(v[0]) }

    @Volatile
    private var sky: Zambretti.Sky? = null

    init {
        try {
            val alt = JSONObject(ctx.config).optInt("alt", 0)
            altIdx = ALTITUDES.indexOf(alt).coerceAtLeast(0)
        } catch (_: Exception) {
        }
        if (!sampler.present) showStatus("NO SENSOR", listOf("NEEDS A BAROMETER"))
    }

    override fun onRun(run: Boolean) {
        if (!sampler.present) return
        if (run) sampler.start() else sampler.stop()
    }

    private fun take(station: Float) {
        if (station <= 0f || station.isNaN()) return
        val p = Zambretti.seaLevel(station, ALTITUDES[altIdx].toFloat())
        ctx.publish("hPa", p)
        val now = SystemClock.elapsedRealtime()
        val t = history.rate(now, THREE_H, TEN_MIN, HALF_H, THREE_H)
        val text = String.format(Locale.US, "%.1f", p)
        val alt = "ALT ${altText()}"
        if (t == null) {
            sky = null
            report(p, text, listOf("FORECAST IN 30 MIN", "NEEDS A TREND", alt))
            return
        }
        val f = Zambretti.forecast(p, t)
        sky = f.sky
        ctx.publish("z", f.z)
        ctx.publish("forecast", f.text)
        report(p, text, wrap(f.text) + String.format(Locale.US, "%s %+.1f/3H  %s", f.trend.name, t, alt))
    }

    /** Long forecasts go on two lines, split at the comma. */
    private fun wrap(s: String): List<String> {
        val i = s.indexOf(", ")
        return if (s.length > 20 && i > 0) listOf(s.substring(0, i + 1), s.substring(i + 2)) else listOf(s)
    }

    /** The station height, in the app's distance unit. */
    private fun altText(): String {
        val du = Units.distance
        return "${Math.round(du.short(ALTITUDES[altIdx].toDouble()))} ${du.shortLabel.lowercase(Locale.US)}"
    }

    override fun extraMenuItems() = listOf("alt" to "ALTITUDE: ${altText()}", "dist" to Units.distanceItem())

    override fun onExtraMenu(id: String): Boolean {
        if (id == "dist") { Units.setDistance(Units.distance.next()); return true }
        if (id != "alt") return false
        altIdx = (altIdx + 1) % ALTITUDES.size
        val o = try { JSONObject(ctx.config) } catch (_: Exception) { JSONObject() }
        o.put("alt", ALTITUDES[altIdx])
        ctx.saveConfig(o.toString())
        // Readings so far were reduced with the old altitude; the trend would jump.
        history.clear()
        sky = null
        return true
    }

    override fun iconLabel(): String? = if (status == null && valueText.isNotEmpty()) valueText else null

    override fun drawIcon(c: Canvas, box: RectF, s: ToolStyle, stroke: Paint) {
        val w = box.width()
        val k = sky
        if (status != null || k == null) {
            // A barometer waiting: an empty cloud outline.
            cloud(c, box.centerX(), box.centerY(), w * 0.3f, stroke)
            return
        }
        when (k) {
            Zambretti.Sky.FINE -> sun(c, box.centerX(), box.centerY(), w * 0.2f, stroke, s)
            Zambretti.Sky.FAIR -> {
                sun(c, box.left + w * 0.38f, box.top + w * 0.38f, w * 0.15f, stroke, s)
                cloud(c, box.left + w * 0.56f, box.top + w * 0.6f, w * 0.24f, stroke)
            }
            Zambretti.Sky.CHANGEABLE -> {
                sun(c, box.left + w * 0.36f, box.top + w * 0.34f, w * 0.13f, stroke, s)
                cloud(c, box.left + w * 0.54f, box.top + w * 0.5f, w * 0.26f, stroke)
                rain(c, box.left + w * 0.54f, box.top + w * 0.72f, w, 2, stroke)
            }
            Zambretti.Sky.RAIN -> {
                cloud(c, box.centerX(), box.top + w * 0.42f, w * 0.3f, stroke)
                rain(c, box.centerX(), box.top + w * 0.7f, w, 4, stroke)
            }
            Zambretti.Sky.STORM -> {
                cloud(c, box.centerX(), box.top + w * 0.4f, w * 0.3f, stroke)
                rain(c, box.centerX() - w * 0.12f, box.top + w * 0.68f, w, 2, stroke)
                // A bolt.
                val bx = box.centerX() + w * 0.1f
                val by = box.top + w * 0.6f
                c.drawLine(bx, by, bx - w * 0.07f, by + w * 0.14f, stroke)
                c.drawLine(bx - w * 0.07f, by + w * 0.14f, bx + w * 0.03f, by + w * 0.14f, stroke)
                c.drawLine(bx + w * 0.03f, by + w * 0.14f, bx - w * 0.05f, by + w * 0.3f, stroke)
            }
        }
    }

    private fun sun(c: Canvas, cx: Float, cy: Float, r: Float, stroke: Paint, s: ToolStyle) {
        c.drawCircle(cx, cy, r, stroke)
        for (k in 0 until 8) {
            val a = Math.PI * k / 4
            val x0 = (cos(a) * r * 1.35).toFloat()
            val y0 = (sin(a) * r * 1.35).toFloat()
            val x1 = (cos(a) * r * 1.8).toFloat()
            val y1 = (sin(a) * r * 1.8).toFloat()
            c.drawLine(cx + x0, cy + y0, cx + x1, cy + y1, stroke)
        }
    }

    /** A cloud [r] wide each side of [cx], its flat bottom at [cy] + r/2. */
    private fun cloud(c: Canvas, cx: Float, cy: Float, r: Float, stroke: Paint) {
        // Three puffs on a flat base, merged into one outline.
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

    private val cloudPath = Path()
    private val puff = Path()

    private fun rain(c: Canvas, cx: Float, top: Float, w: Float, n: Int, stroke: Paint) {
        val step = w * 0.09f
        val x0 = cx - step * (n - 1) / 2
        for (k in 0 until n) {
            val x = x0 + k * step
            c.drawLine(x, top, x - w * 0.03f, top + w * 0.1f, stroke)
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
        val ALTITUDES = intArrayOf(0, 50, 100, 200, 300, 500, 750, 1000, 1500, 2000, 2500, 3000)
    }
}
