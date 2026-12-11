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
 * level and how far the screen leans back. The pose follows the device. Four views, one per area:
 * a round bubble and a tube each across, up the screen and on the diagonal.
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

    /** Which gauge this area is: 0 ROUND bubble, 1 HORIZONTAL tube, 2 VERTICAL tube, 3 45 DEGREES tube. */
    @Volatile private var view = 0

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
            view = if (o.has("view")) o.optInt("view", 0) else intArrayOf(0, 0, 1, 2, 3)[o.optInt("mode", 0).coerceIn(0, 4)]
            view = view.coerceIn(0, VIEWS.size - 1)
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
                    a = Tilt.flatX(gx, gz) - zx; b = Tilt.flatY(gy, gz) - zy; bStep = 0.03f
                    ctx.publish("x", round1(a))
                    ctx.publish("y", round1(b))
                } else {
                    a = edgeAngle(gx, gy); b = Tilt.lean(gx, gy, gz); bStep = 1f
                    ctx.publish("roll", round1(a))
                    ctx.publish("lean", round1(b))
                }
                // Redraw only for a change that shows: at rest the reading wanders by
                // hundredths of a degree, and redrawing for that cost half a core.
                if ((flat != drawnFlat || !(abs(a - drawnA) < 0.03f) || !(abs(b - drawnB) < bStep)) && ctx.redraw()) {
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

    /** Flat or upright: the global HELD switch picks one, or else the pose. The round bubble is always the flat one. */
    private fun flatNow(x: Float, y: Float, z: Float) = if (view == 0) true else when (Units.held) {
        Held.FLAT -> true
        Held.UPRIGHT -> false
        Held.AUTO -> Tilt.isFlat(x, y, z)
    }

    /** The line an edge is read against: level (0), plumb (90) or a slope (45). */
    private fun target() = when (view) { 2 -> 90f; 3 -> 45f; else -> 0f }

    /**
     * An edge of the standing device against a line: how far it is from level (HORIZONTAL and AUTO), from
     * plumb (VERTICAL) or from a 45 degree slope. The screen turned in its own plane gives the roll; the
     * answer is folded to the nearest line of the kind, so it never reads more than 90 (or 45) off.
     */
    private fun edgeAngle(x: Float, y: Float): Float {
        val roll = Tilt.diff(Tilt.roll(x, y), zr)
        val target = target()
        val period = if (view == 3) 90f else 180f
        var d = Tilt.diff(roll, target)
        val half = period / 2
        while (d > half) d -= period
        while (d < -half) d += period
        return d
    }

    /** Double tap: what the device shows now is level, so the bubble goes to the middle. */
    override fun recalibrate(): Boolean {
        if (!hasData) return false
        zeroHere()
        save()
        return true
    }

    private fun zeroHere() {
        if (flatNow(gx, gy, gz)) {
            zx = Tilt.flatX(gx, gz); zy = Tilt.flatY(gy, gz)
        } else {
            zr = Tilt.diff(Tilt.roll(gx, gy), target())
        }
    }

    override fun menuItems(): List<Pair<String, String>> {
        val items = arrayListOf("view" to "VIEW: ${VIEWS[view]} > ${VIEWS[(view + 1) % VIEWS.size]}", "zero" to "ZERO HERE", "held" to Units.heldItem())
        if (zx != 0f || zy != 0f || zr != 0f) items += "unzero" to "CLEAR ZERO"
        return items
    }

    override fun onMenu(id: String): Boolean {
        when (id) {
            "held" -> { Units.setHeld(Units.held.next()); ctx.redraw(0) }
            "view" -> { view = (view + 1) % VIEWS.size; drawnA = Float.NaN; save(); return true }
            "zero" -> if (hasData) {
                zeroHere()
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
        o.put("zx", zx.toDouble()); o.put("zy", zy.toDouble()); o.put("zr", zr.toDouble()); o.put("view", view); o.remove("mode")
        ctx.saveConfig(o.toString())
        ctx.redraw(0)
    }

    private var headerW = 0f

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
        val head = "LEVEL  " + VIEWS[view] + (if (flat) "  FLAT" else "  ON EDGE")
        headerW = s.dim.measureText(head)
        com.example.datapad.ui.TextFit.draw(c, head, x, y, r.width() - 2 * pad, s.dim)
        if (zeroed && s.dim.measureText(head) + s.dim.measureText("ZEROED") + pad * 3 < r.width()) {
            val z = "ZEROED"
            c.drawText(z, r.right - pad - s.dim.measureText(z), y, s.dim)
        }
        // A small area gives the picture the room: the reading in the plain size, and no second line.
        val compact = r.height() < s.big.fontSpacing * 6
        val rp = if (compact) s.text else s.big
        y += s.dim.descent() - rp.ascent()
        // Compact: the reading goes to the left corner and the vial takes the whole space under the header.
        val cy0 = y
        val top: Float
        if (flat) {
            val tx = Tilt.flatX(ax, az) - zx
            val ty = Tilt.flatY(ay, az) - zy
            // The tube views read one direction: across, up the screen or along the diagonal.
            val v = when (view) { 1 -> tx; 2 -> ty; 3 -> (tx + ty) * 0.70710678f; else -> max(abs(tx), abs(ty)) }
            val level = if (view == 0) abs(tx) < LEVEL_DEG && abs(ty) < LEVEL_DEG else abs(v) < LEVEL_DEG
            c.drawText(if (level) "LEVEL" else if (view == 0) String.format(Locale.US, "%.1f°", v) else String.format(Locale.US, "%+.1f°", v), x, y, rp)
            y += rp.descent() - s.text.ascent()
            if (view == 0 && !compact) c.drawText(String.format(Locale.US, "X %+.1f°  Y %+.1f°", tx, ty), x, y, s.text)
            top = if (compact) cy0 + rp.descent() + pad * 0.25f else y + pad * 2
            if (view == 0) drawBubble(c, r, s, top, pad, tx, ty, level) else drawTubeView(c, r, s, top, pad, v)
        } else {
            val roll = edgeAngle(ax, ay)
            val level = abs(roll) < LEVEL_DEG
            val goal = when (view) { 2 -> "PLUMB"; 3 -> "45°"; else -> "LEVEL" }
            c.drawText(if (level) goal else String.format(Locale.US, "%+.1f°", roll), x, y, rp)
            y += rp.descent() - s.text.ascent()
            if (!compact) c.drawText(String.format(Locale.US, "LEANS BACK %.0f°", Tilt.lean(ax, ay, az)), x, y, s.text)
            top = if (compact) cy0 + rp.descent() + pad * 0.25f else y + pad * 2
            if (view == 0) drawHorizon(c, r, s, top, pad, roll, level) else drawTubeView(c, r, s, top, pad, roll)
        }
    }

    /** A round vial: the bubble rises to the high side, reaching the rim at 10 degrees. */
    private fun drawBubble(c: Canvas, r: RectF, s: ToolStyle, top: Float, pad: Float, tx: Float, ty: Float, level: Boolean) {
        val room = min(r.width() - 2 * pad, r.bottom - pad - top)
        if (room < s.text.textSize) return
        val cx = r.centerX()
        val cy = top + room / 2
        val rad = room / 2 - pad * 0.5f
        stroke.strokeWidth = max(2f, s.text.textSize * 0.12f)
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
     * One tube vial filling the area, across, up or on the diagonal by the view, with a fine scale whose
     * range follows the reading, and its range written beside it.
     */
    private fun drawTubeView(c: Canvas, r: RectF, s: ToolStyle, top: Float, pad: Float, value: Float) {
        // The tube lies in the room under the readout: across, up or on the diagonal.
        var w = r.width() - 2 * pad
        var h = r.bottom - pad - top
        if (min(w, h) < s.text.textSize * 2) return
        val thick = min(s.text.textSize * 2.6f, min(w, h) * 0.5f)
        var cx = r.centerX()
        var cy = top + h / 2
        // The vertical and 45 degree tubes take the whole area under the header line, centred; the readout
        // at the top left is narrow enough to clear them.
        if (view == 2 || view == 3) {
            val limit = r.top + pad + s.dim.textSize * 1.8f
            w = r.width() - 2 * pad
            h = r.bottom - pad - limit
            cx = r.centerX(); cy = limit + h / 2
        }
        val len = when (view) {
            2 -> h
            3 -> (min(w, h) - thick * 0.5f) * 1.41f
            else -> min(w, h * 1.6f)
        }.coerceAtLeast(thick * 3)
        val range = scaleRange(abs(value))
        stroke.strokeWidth = max(2f, s.text.textSize * 0.12f)
        c.save()
        c.rotate(when (view) { 2 -> -90f; 3 -> -45f; else -> 0f }, cx, cy)
        drawTube(c, s, RectF(cx - len / 2, cy - thick / 2, cx + len / 2, cy + thick / 2), value, range)
        c.restore()
        val label = String.format(Locale.US, "±%s°", if (range < 2f) "1" else range.toInt().toString())
        c.drawText(label, r.right - pad - s.dim.measureText(label), r.bottom - pad - s.dim.descent(), s.dim)
    }

    /**
     * The tube scale: fixed at +-5 degrees, a tick every half degree, the same on every tube. It used to
     * widen and narrow with the reading, which made the bubble leap each time the range changed.
     */
    private fun scaleRange(@Suppress("UNUSED_PARAMETER") worst: Float) = TUBE_RANGE_DEG

    /**
     * A tube vial, rounded at both ends: ticks every tenth of [range] either side of the middle, the two
     * long marks that bracket the middle, and a bubble that rides to the high side (up the screen, or to
     * the right). Fully inside the marks, within the level tolerance, the bubble is filled.
     */
    private fun drawTube(c: Canvas, s: ToolStyle, b: RectF, value: Float, range: Float) {
        val len = b.width()
        val thick = b.height()
        val mid = b.centerX()
        val axis = b.centerY()
        c.drawRoundRect(b, thick / 2, thick / 2, s.line)
        // Every tube has the same round bubble, the size of the round vial's, kept wholly inside the tube.
        val br = thick * 0.34f
        val travel = len / 2 - thick * 0.5f - br * 0.6f
        for (k in -10..10) {
            if (k == 0) continue
            val pos = mid + k * travel / 10f
            val tick = thick * (if (k % 5 == 0) 0.26f else 0.14f)
            c.drawLine(pos, b.top, pos, b.top + tick, s.line)
            c.drawLine(pos, b.bottom - tick, pos, b.bottom, s.line)
        }
        // The two marks that bracket the bubble when it is centred.
        for (side in intArrayOf(-1, 1)) c.drawLine(mid + side * br * 1.3f, b.top, mid + side * br * 1.3f, b.bottom, s.line)
        val at = mid + (value / range).coerceIn(-1f, 1f) * travel
        if (abs(value) < LEVEL_DEG) c.drawCircle(at, axis, br, s.fill) else c.drawCircle(at, axis, br, stroke)
    }

    /**
     * A disc with a line that stays level with the world, over marks fixed to
     * the screen: the gap between them is the angle.
     */
    private fun drawHorizon(c: Canvas, r: RectF, s: ToolStyle, top: Float, pad: Float, roll: Float, level: Boolean) {
        val room = min(r.width() - 2 * pad, r.bottom - pad - top)
        if (room < s.text.textSize) return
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
        val VIEWS = arrayOf("ROUND", "HORIZONTAL", "VERTICAL", "45 DEGREES")
        const val TUBE_RANGE_DEG = 5f
        const val SMOOTH = 0.05f
        const val LEVEL_DEG = 0.3f
        const val FULL_DEG = 10f
    }
}
