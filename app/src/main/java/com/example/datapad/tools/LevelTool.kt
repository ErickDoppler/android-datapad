package com.example.datapad.tools

import com.example.datapad.nav.Held
import com.example.datapad.nav.Units
import android.graphics.Canvas
import android.graphics.Paint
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
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Spirit level and inclinometer. Lying flat it is a bubble level with the
 * tilt of both edges; stood on an edge it gives the angle of that edge from
 * level and how far the screen leans back. The mode follows the device.
 *
 * Phones are rarely mounted true: ZERO HERE takes the current reading as
 * level (per mode), saved with the area.
 *
 * Publishes: x, y (flat tilt, deg), roll, lean (upright, deg), flat (1/0).
 */
class LevelTool(ctx: ToolContext) : Tool(ctx) {

    private var sensor: AutoCloseable? = null
    private val tmp = FloatArray(3)

    // Smoothed gravity in the screen frame, in m/s2. Sensor thread writes, main reads.
    @Volatile private var gx = 0f
    @Volatile private var gy = 0f
    @Volatile private var gz = 0f
    @Volatile private var hasData = false
    @Volatile private var noSensor = false

    /** 0 AUTO, 1 FLAT, 2 HORIZONTAL (an edge on a level line), 3 VERTICAL (an edge on a plumb line), 4 45 DEGREES (an edge on a slope). */
    @Volatile private var mode = 0

    // Zero offsets, in degrees.
    private var zx = 0f
    private var zy = 0f
    private var zr = 0f

    init {
        try {
            val o = JSONObject(ctx.config)
            zx = o.optDouble("zx", 0.0).toFloat()
            zy = o.optDouble("zy", 0.0).toFloat()
            zr = o.optDouble("zr", 0.0).toFloat()
            mode = o.optInt("mode", 0).coerceIn(0, MODES.size - 1)
        } catch (_: Exception) {
        }
    }

    override fun onState(old: ToolState, new: ToolState) {
        if (new.run == Run.RUNNING && sensor == null) {
            sensor = ctx.sensors.acquire(Sensor.TYPE_ACCELEROMETER, SensorHub.RATE_UI_US) { e ->
                val s = ScreenAxes.toScreen(DisplayRotation.rotation, e.values[0], e.values[1], e.values[2], tmp)
                if (!hasData) {
                    gx = s[0]; gy = s[1]; gz = s[2]
                    hasData = true
                } else {
                    // About a quarter-second time constant at 50 Hz: steady digits, still quick.
                    gx += (s[0] - gx) * SMOOTH; gy += (s[1] - gy) * SMOOTH; gz += (s[2] - gz) * SMOOTH
                }
                val flat = flatNow(gx, gy, gz)
                ctx.publish("flat", if (flat) 1 else 0)
                // The two numbers on screen, and how far each must move to show.
                val a: Float; val b: Float; val bStep: Float
                if (flat) {
                    a = Tilt.flatX(gx, gz) - zx; b = Tilt.flatY(gy, gz) - zy; bStep = 0.1f
                    ctx.publish("x", round1(a))
                    ctx.publish("y", round1(b))
                } else {
                    a = edgeAngle(gx, gy); b = Tilt.lean(gx, gy, gz); bStep = 1f
                    ctx.publish("roll", round1(a))
                    ctx.publish("lean", round1(b))
                }
                // Redraw only for a change that shows: at rest the reading wanders by
                // hundredths of a degree, and redrawing for that cost half a core.
                if ((flat != drawnFlat || !(abs(a - drawnA) < 0.1f) || !(abs(b - drawnB) < bStep)) && ctx.redraw()) {
                    drawnFlat = flat; drawnA = a; drawnB = b
                }
            }
            noSensor = sensor == null
        } else if (new.run != Run.RUNNING) {
            sensor?.close()
            sensor = null
            drawnA = Float.NaN
        }
    }

    /** What the last redraw showed. Sensor thread; NaN = nothing yet. */
    private var drawnFlat = false
    private var drawnA = Float.NaN
    private var drawnB = Float.NaN

    /** Flat or upright: the mode picks one, or the global HELD switch does, or the pose. */
    private fun flatNow(x: Float, y: Float, z: Float) = when {
        mode == 1 -> true
        mode >= 2 -> false
        else -> when (Units.held) {
            Held.FLAT -> true
            Held.UPRIGHT -> false
            Held.AUTO -> Tilt.isFlat(x, y, z)
        }
    }

    /**
     * An edge of the standing device against a line: how far it is from level (HORIZONTAL and AUTO), from
     * plumb (VERTICAL) or from a 45 degree slope. The screen turned in its own plane gives the roll; the
     * answer is folded to the nearest line of the kind, so it never reads more than 90 (or 45) off.
     */
    private fun edgeAngle(x: Float, y: Float): Float {
        val roll = Tilt.diff(Tilt.roll(x, y), zr)
        val target = if (mode == 3) 90f else if (mode == 4) 45f else 0f
        val period = if (mode == 4) 90f else 180f
        var d = Tilt.diff(roll, target)
        val half = period / 2
        while (d > half) d -= period
        while (d < -half) d += period
        return d
    }

    override fun recalibrate(): Boolean {
        zx = 0f; zy = 0f; zr = 0f
        Units.setHeld(Held.AUTO)
        save()
        return true
    }

    override fun menuItems(): List<Pair<String, String>> {
        val items = arrayListOf("mode" to "MODE: ${MODES[mode]} > ${MODES[(mode + 1) % MODES.size]}", "zero" to "ZERO HERE", "held" to Units.heldItem())
        if (zx != 0f || zy != 0f || zr != 0f) items += "unzero" to "CLEAR ZERO"
        return items
    }

    override fun onMenu(id: String): Boolean {
        when (id) {
            "held" -> { Units.setHeld(Units.held.next()); ctx.redraw(0) }
            "mode" -> { mode = (mode + 1) % MODES.size; drawnA = Float.NaN; save(); return true }
            "zero" -> if (hasData) {
                if (flatNow(gx, gy, gz)) {
                    zx = Tilt.flatX(gx, gz); zy = Tilt.flatY(gy, gz)
                } else {
                    zr = Tilt.diff(Tilt.roll(gx, gy), if (mode == 3) 90f else if (mode == 4) 45f else 0f)
                }
                save()
            }
            "unzero" -> {
                zx = 0f; zy = 0f; zr = 0f
                save()
            }
        }
        return false
    }

    private fun save() {
        val o = try { JSONObject(ctx.config) } catch (_: Exception) { JSONObject() }
        o.put("zx", zx.toDouble()); o.put("zy", zy.toDouble()); o.put("zr", zr.toDouble()); o.put("mode", mode)
        ctx.saveConfig(o.toString())
        ctx.redraw(0)
    }

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val pad = s.text.textSize * 0.5f
        val x = r.left + pad
        var y = r.top + pad - s.dim.ascent()
        if (noSensor || !hasData) {
            c.drawText("LEVEL", x, y, s.dim)
            if (noSensor) c.drawText("NO SENSOR", x, y + s.text.textSize * 1.4f, s.text)
            return
        }
        stroke.color = s.fill.color
        stroke.strokeWidth = max(2f, s.text.textSize * 0.12f)
        val ax = gx; val ay = gy; val az = gz
        val flat = flatNow(ax, ay, az)
        val zeroed = if (flat) zx != 0f || zy != 0f else zr != 0f
        c.drawText("LEVEL  " + MODES[mode] + (if (mode == 0) (if (flat) "  FLAT" else "  ON EDGE") else ""), x, y, s.dim)
        if (zeroed) {
            val z = "ZEROED"
            c.drawText(z, r.right - pad - s.dim.measureText(z), y, s.dim)
        }
        y += s.dim.descent() - s.big.ascent()
        val top: Float
        if (flat) {
            val tx = Tilt.flatX(ax, az) - zx
            val ty = Tilt.flatY(ay, az) - zy
            val level = abs(tx) < LEVEL_DEG && abs(ty) < LEVEL_DEG
            c.drawText(if (level) "LEVEL" else String.format(Locale.US, "%.1f°", max(abs(tx), abs(ty))), x, y, s.big)
            y += s.big.descent() - s.text.ascent()
            c.drawText(String.format(Locale.US, "X %+.1f°  Y %+.1f°", tx, ty), x, y, s.text)
            top = y + pad * 2
            drawBubble(c, r, s, top, pad, tx, ty, level)
        } else {
            val roll = edgeAngle(ax, ay)
            val level = abs(roll) < LEVEL_DEG
            val goal = when (mode) { 3 -> "PLUMB"; 4 -> "45°"; else -> "LEVEL" }
            c.drawText(if (level) goal else String.format(Locale.US, "%+.1f°", roll), x, y, s.big)
            y += s.big.descent() - s.text.ascent()
            c.drawText(String.format(Locale.US, "LEANS BACK %.0f°", Tilt.lean(ax, ay, az)), x, y, s.text)
            top = y + pad * 2
            drawHorizon(c, r, s, top, pad, roll, level)
        }
    }

    /** A round vial: the bubble rises to the high side, reaching the rim at 10 degrees. */
    private fun drawBubble(c: Canvas, r: RectF, s: ToolStyle, top: Float, pad: Float, tx: Float, ty: Float, level: Boolean) {
        val room = min(r.width() - 2 * pad, r.bottom - pad - top)
        if (room < s.text.textSize * 3) return
        val cx = r.centerX()
        val cy = top + room / 2
        val rad = room / 2 - pad
        c.drawCircle(cx, cy, rad, s.line)
        c.drawLine(cx - rad, cy, cx + rad, cy, s.line)
        c.drawLine(cx, cy - rad, cx, cy + rad, s.line)
        val bubble = max(s.text.textSize * 0.7f, rad * 0.14f)
        c.drawCircle(cx, cy, bubble * 1.3f, s.line) // the target ring
        var bx = tx / FULL_DEG
        var by = ty / FULL_DEG
        val d = kotlin.math.sqrt(bx * bx + by * by)
        if (d > 1f) { bx /= d; by /= d }
        val px = cx + bx * (rad - bubble)
        val py = cy - by * (rad - bubble) // canvas y grows down
        if (level) c.drawCircle(px, py, bubble, s.fill) else c.drawCircle(px, py, bubble, stroke)
    }

    /**
     * A disc with a line that stays level with the world, over marks fixed to
     * the screen: the gap between them is the angle.
     */
    private fun drawHorizon(c: Canvas, r: RectF, s: ToolStyle, top: Float, pad: Float, roll: Float, level: Boolean) {
        val room = min(r.width() - 2 * pad, r.bottom - pad - top)
        if (room < s.text.textSize * 3) return
        val cx = r.centerX()
        val cy = top + room / 2
        val rad = room / 2 - pad
        c.drawCircle(cx, cy, rad, s.line)
        // Screen-fixed marks at 0 and every 15 degrees either side.
        for (k in -3..3) {
            val a = Math.toRadians(15.0 * k)
            for (side in intArrayOf(-1, 1)) {
                val ux = (side * cos(a)).toFloat()
                val uy = sin(a).toFloat()
                val r0 = rad * (if (k == 0) 0.82f else 0.9f)
                c.drawLine(cx + ux * r0, cy + uy * r0, cx + ux * rad, cy + uy * rad, s.line)
            }
        }
        // The world's horizon, turned back by the roll.
        val a = Math.toRadians(-roll.toDouble())
        val hx = (cos(a) * rad * 0.8).toFloat()
        val hy = (sin(a) * rad * 0.8).toFloat()
        c.drawLine(cx - hx, cy - hy, cx + hx, cy + hy, stroke)
        c.drawCircle(cx, cy, stroke.strokeWidth * (if (level) 3f else 1.5f), s.fill)
    }

    override fun onDestroy() {
        sensor?.close()
        sensor = null
    }

    private fun round1(v: Float) = Math.round(v * 10f) / 10f

    private companion object {
        val MODES = arrayOf("AUTO", "FLAT", "HORIZONTAL", "VERTICAL", "45 DEGREES")
        const val SMOOTH = 0.08f
        const val LEVEL_DEG = 0.3f
        const val FULL_DEG = 10f
    }
}
