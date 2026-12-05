package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.RectF
import android.hardware.Sensor
import android.os.SystemClock
import com.example.datapad.sensors.DisplayRotation
import com.example.datapad.sensors.Mount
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
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sqrt

/**
 * G-force meter. Realtime: it holds the shared accelerometer at 50 Hz only
 * while RUNNING.
 *
 * Unmounted it shows total G, the screen-frame components and the peak, with
 * a ball that rolls to the low side of the screen: the check that the axis
 * mapping is right in every rotation.
 *
 * SET MOUNT (android-yacht-compass's axis switch) captures how the device sits
 * in a vehicle, from the pose it is in: lying flat (forward = the displayed
 * top edge) or standing upright (forward = where the camera looks). From then
 * on it reads the vehicle's loads with gravity taken out: lateral,
 * longitudinal and vertical, and the ball is a g-g plot that swings the way
 * the body is thrown. Pressing again (CLEAR MOUNT) returns to the plain meter.
 *
 * Publishes: g, peak (in g), x, y, z (screen frame, in g); with a mount also
 * lat, lon, vert (in g, gravity removed).
 */
class GForceTool(ctx: ToolContext) : Tool(ctx) {

    private var sensor: AutoCloseable? = null
    private val tmp = FloatArray(3)
    private val proj = FloatArray(3)

    // Written on the sensor thread, read when drawing.
    @Volatile private var gx = 0f
    @Volatile private var gy = 0f
    @Volatile private var gz = 0f
    @Volatile private var g = 0f
    @Volatile private var peak = 0f
    @Volatile private var lat = 0f
    @Volatile private var lon = 0f
    @Volatile private var vert = 0f
    @Volatile private var hasData = false
    @Volatile private var noSensor = false

    /** Smoothed gravity in device axes, for capturing a mount. */
    @Volatile private var dx = 0f
    @Volatile private var dy = 0f
    @Volatile private var dz = 0f

    @Volatile private var mount: Mount? = null

    private var note: String? = null
    private var noteUntil = 0L

    init {
        mount = try { Mount.fromJson(JSONObject(ctx.config).optString("mount")) } catch (_: Exception) { null }
    }

    override fun onState(old: ToolState, new: ToolState) {
        if (new.run == Run.RUNNING && sensor == null) {
            sensor = ctx.sensors.acquire(Sensor.TYPE_ACCELEROMETER, SensorHub.RATE_UI_US) { e ->
                val x = e.values[0]; val y = e.values[1]; val z = e.values[2]
                if (!hasData) { dx = x; dy = y; dz = z }
                dx += (x - dx) * 0.1f; dy += (y - dy) * 0.1f; dz += (z - dz) * 0.1f
                val s = ScreenAxes.toScreen(DisplayRotation.rotation, x, y, z, tmp)
                gx = s[0] / G; gy = s[1] / G; gz = s[2] / G
                val total = sqrt(gx * gx + gy * gy + gz * gz)
                g = total
                val m = mount
                if (m != null) {
                    m.project(x, y, z, proj)
                    lat = proj[0] / G; lon = proj[1] / G; vert = proj[2] / G - 1f
                    val load = hypot(lat, lon)
                    if (load > peak) peak = load
                    ctx.publish("lat", round2(lat)); ctx.publish("lon", round2(lon)); ctx.publish("vert", round2(vert))
                } else if (total > peak) {
                    peak = total
                }
                hasData = true
                ctx.publish("g", round2(total))
                ctx.publish("peak", round2(peak))
                ctx.publish("x", round2(gx)); ctx.publish("y", round2(gy)); ctx.publish("z", round2(gz))
                // Redraw only for a change that shows (0.01 g), and at most 15 times a
                // second: the digits cannot be read faster, and the peak is caught from
                // every reading regardless. At 30 fps for noise this cost a third of a core.
                if (m != null) { shown[0] = lat; shown[1] = lon; shown[2] = vert } else { shown[0] = gx; shown[1] = gy; shown[2] = gz }
                shown[3] = peak
                var moved = false
                for (i in shown.indices) if (!(abs(shown[i] - drawn[i]) < 0.01f)) moved = true
                if (moved && ctx.redraw(REDRAW_MS)) shown.copyInto(drawn)
            }
            noSensor = sensor == null
        } else if (new.run != Run.RUNNING) {
            sensor?.close()
            sensor = null
            drawn.fill(Float.NaN)
        }
    }

    /** The values on screen now and at the last redraw. Sensor thread. */
    private val shown = FloatArray(4)
    private val drawn = FloatArray(4) { Float.NaN }

    override fun menuItems(): List<Pair<String, String>> = listOf(
        "reset_peak" to "RESET PEAK",
        "mount" to (mount?.let { "CLEAR MOUNT (${it.kind.label})" } ?: "SET MOUNT"),
    )

    override fun onMenu(id: String): Boolean {
        when (id) {
            "reset_peak" -> {
                peak = if (mount != null) 0f else g
                ctx.redraw(0)
            }
            "mount" -> toggleMount()
        }
        return false
    }

    /** yacht-compass's long press: capture the pose the device is in, or let go of the one held. */
    private fun toggleMount() {
        if (mount != null) {
            mount = null
            say("MOUNT CLEARED")
        } else if (!hasData) {
            say("START THE METER FIRST")
            return
        } else {
            val top = ScreenAxes.fromScreen(DisplayRotation.rotation, 0f, 1f, FloatArray(3))
            val m = Mount.capture(dx, dy, dz, top[0], top[1])
            mount = m
            say(when (m?.kind) {
                Mount.Kind.FLAT -> "FLAT MOUNT: TOP EDGE = FORWARD"
                Mount.Kind.VERTICAL -> "VERTICAL MOUNT: CAMERA = FORWARD"
                null -> "HOLD FLAT OR UPRIGHT, THEN SET MOUNT"
            })
        }
        peak = 0f
        val o = try { JSONObject(ctx.config) } catch (_: Exception) { JSONObject() }
        val m = mount
        if (m != null) o.put("mount", m.toJson()) else o.remove("mount")
        ctx.saveConfig(o.toString())
    }

    private fun say(text: String) {
        note = text
        noteUntil = SystemClock.uptimeMillis() + NOTE_MS
        ctx.redraw(0)
    }

    override fun onCommand(name: String, args: Map<String, Any?>) {
        if (name == "reset_peak") onMenu(name)
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val pad = s.text.textSize * 0.5f
        val x = r.left + pad
        var y = r.top + pad - s.big.ascent()
        val m = mount
        if (noSensor) {
            c.drawText("G-FORCE", x, y, s.dim)
            c.drawText("NO SENSOR", x, y + s.text.textSize * 1.4f, s.dim)
            return
        }
        if (!hasData) {
            c.drawText("G-FORCE", x, y, s.dim)
            drawNote(c, x, y + s.text.textSize * 1.4f, s)
            return
        }
        val bx: Float
        val by: Float
        if (m == null) {
            c.drawText(String.format(Locale.US, "%.2f G", g), x, y, s.big)
            y += s.big.descent() - s.text.ascent()
            c.drawText(String.format(Locale.US, "PEAK %.2f", peak), x, y, s.text)
            y += s.text.textSize * 1.3f
            c.drawText(String.format(Locale.US, "X%+.2f Y%+.2f Z%+.2f", gx, gy, gz), x, y, s.dim)
            // Accelerometer reads "up"; the ball goes the other way.
            bx = -gx; by = gy
        } else {
            c.drawText(String.format(Locale.US, "%.2f G", hypot(lat, lon)), x, y, s.big)
            val label = "${m.kind.label} MOUNT"
            c.drawText(label, r.right - pad - s.dim.measureText(label), r.top + pad - s.dim.ascent(), s.dim)
            y += s.big.descent() - s.text.ascent()
            c.drawText(String.format(Locale.US, "PEAK %.2f  VERT %+.2f", peak, vert), x, y, s.text)
            y += s.text.textSize * 1.3f
            c.drawText(String.format(Locale.US, "LAT %+.2f  LON %+.2f", lat, lon), x, y, s.dim)
            // The body is thrown against the load: braking swings the ball forward (up).
            bx = -lat; by = lon
        }
        if (drawNote(c, x, y + s.text.textSize * 1.3f, s)) y += s.text.textSize * 1.3f

        // Flat on a table it sits in the middle; it reaches the ring at 1 g.
        val top = y + pad * 2
        val room = min(r.width() - 2 * pad, r.bottom - pad - top)
        if (room > s.text.textSize * 3) {
            val cx = r.centerX()
            val cy = top + room / 2
            val rad = room / 2 - pad
            c.drawCircle(cx, cy, rad, s.line)
            if (m != null) c.drawCircle(cx, cy, rad / 2, s.line) // 0.5 g
            c.drawLine(cx - rad, cy, cx + rad, cy, s.line)
            c.drawLine(cx, cy - rad, cx, cy + rad, s.line)
            // Canvas y grows downwards.
            c.drawCircle(cx + bx.coerceIn(-1f, 1f) * rad, cy + by.coerceIn(-1f, 1f) * rad, s.text.textSize * 0.6f, s.fill)
        }
    }

    /** The answer to SET MOUNT, for a few seconds. True if one was drawn. */
    private fun drawNote(c: Canvas, x: Float, y: Float, s: ToolStyle): Boolean {
        val n = note ?: return false
        if (SystemClock.uptimeMillis() >= noteUntil) {
            note = null
            return false
        }
        c.drawText(n, x, y, s.text)
        ctx.redraw(500) // so it goes away on time even with the meter stopped
        return true
    }

    override fun onDestroy() {
        sensor?.close()
        sensor = null
    }

    private fun round2(v: Float) = Math.round(v * 100f) / 100f

    private companion object {
        const val G = 9.81f
        const val NOTE_MS = 3000L
        const val REDRAW_MS = 66L
    }
}
