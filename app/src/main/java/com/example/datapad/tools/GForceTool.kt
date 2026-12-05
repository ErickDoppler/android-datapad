package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.RectF
import android.hardware.Sensor
import com.example.datapad.sensors.DisplayRotation
import com.example.datapad.sensors.ScreenAxes
import com.example.datapad.sensors.SensorHub
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import java.util.Locale
import kotlin.math.min
import kotlin.math.sqrt

/**
 * G-force meter: total G, the screen-frame components and the peak, with a
 * ball that rolls to the low side of the screen. Realtime: it holds the shared
 * accelerometer at 50 Hz only while RUNNING.
 *
 * The ball is the check that the axis mapping is right in every rotation: tilt
 * the device towards any screen edge and the ball must roll to that edge.
 *
 * Publishes: g, peak (in g), x, y, z (screen frame, in g).
 */
class GForceTool(ctx: ToolContext) : Tool(ctx) {

    private var sensor: AutoCloseable? = null
    private val tmp = FloatArray(3)

    // Written on the sensor thread, read when drawing.
    @Volatile private var gx = 0f
    @Volatile private var gy = 0f
    @Volatile private var gz = 0f
    @Volatile private var g = 0f
    @Volatile private var peak = 0f
    @Volatile private var hasData = false
    @Volatile private var noSensor = false

    override fun onState(old: ToolState, new: ToolState) {
        if (new.run == Run.RUNNING && sensor == null) {
            sensor = ctx.sensors.acquire(Sensor.TYPE_ACCELEROMETER, SensorHub.RATE_UI_US) { e ->
                val s = ScreenAxes.toScreen(DisplayRotation.rotation, e.values[0], e.values[1], e.values[2], tmp)
                gx = s[0] / G; gy = s[1] / G; gz = s[2] / G
                val total = sqrt(gx * gx + gy * gy + gz * gz)
                g = total
                if (total > peak) peak = total
                hasData = true
                ctx.publish("g", round2(total))
                ctx.publish("peak", round2(peak))
                ctx.publish("x", round2(gx)); ctx.publish("y", round2(gy)); ctx.publish("z", round2(gz))
                ctx.redraw()
            }
            noSensor = sensor == null
        } else if (new.run != Run.RUNNING) {
            sensor?.close()
            sensor = null
        }
    }

    override fun menuItems() = listOf("reset_peak" to "RESET PEAK")

    override fun onMenu(id: String): Boolean {
        if (id == "reset_peak") {
            peak = g
            ctx.redraw(0)
        }
        return false
    }

    override fun onCommand(name: String, args: Map<String, Any?>) {
        if (name == "reset_peak") onMenu(name)
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val pad = s.text.textSize * 0.5f
        val x = r.left + pad
        var y = r.top + pad - s.big.ascent()
        if (noSensor) {
            c.drawText("G-FORCE", x, y, s.dim)
            c.drawText("NO SENSOR", x, y + s.text.textSize * 1.4f, s.dim)
            return
        }
        if (!hasData) {
            c.drawText("G-FORCE", x, y, s.dim)
            return
        }
        c.drawText(String.format(Locale.US, "%.2f G", g), x, y, s.big)
        y += s.big.descent() - s.text.ascent()
        c.drawText(String.format(Locale.US, "PEAK %.2f", peak), x, y, s.text)
        y += s.text.textSize * 1.3f
        c.drawText(String.format(Locale.US, "X%+.2f Y%+.2f Z%+.2f", gx, gy, gz), x, y, s.dim)

        // The ball: where "down" is on the screen. Flat on a table it sits in
        // the middle; it reaches the ring at 1 g sideways.
        val top = y + pad * 2
        val room = min(r.width() - 2 * pad, r.bottom - pad - top)
        if (room > s.text.textSize * 3) {
            val cx = r.centerX()
            val cy = top + room / 2
            val rad = room / 2 - pad
            c.drawCircle(cx, cy, rad, s.line)
            c.drawLine(cx - rad, cy, cx + rad, cy, s.line)
            c.drawLine(cx, cy - rad, cx, cy + rad, s.line)
            // Accelerometer reads "up"; the ball goes the other way. Canvas y grows downwards.
            val bx = cx - gx.coerceIn(-1f, 1f) * rad
            val by = cy + gy.coerceIn(-1f, 1f) * rad
            c.drawCircle(bx, by, s.text.textSize * 0.6f, s.fill)
        }
    }

    override fun onDestroy() {
        sensor?.close()
        sensor = null
    }

    private fun round2(v: Float) = Math.round(v * 100f) / 100f

    private companion object {
        const val G = 9.81f
    }
}
