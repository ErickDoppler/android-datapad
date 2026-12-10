package com.example.datapad.tools

import com.example.datapad.nav.Held
import com.example.datapad.nav.Units
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.hardware.Sensor
import android.hardware.SensorManager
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
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Magnetic compass. The card turns so north on it is north in the world.
 *
 * What the heading is the heading OF:
 *  - unmounted, lying flat: where the displayed top edge points;
 *  - unmounted, upright: where the camera looks, out of the back;
 *  - with SET MOUNT (android-yacht-compass's axis switch, as in G-FORCE):
 *    the forward axis captured from the pose at the time, flat (top edge) or
 *    vertical (camera), fixed until CLEAR MOUNT. For a device fixed in a
 *    vehicle, so a bump past 45 degrees cannot flip the reference.
 *
 * Every case is the bearing of one device axis through the rotation matrix,
 * so it needs no per-rotation remap table and holds in every screen turn.
 *
 * Uses the fused rotation vector where there is a gyroscope behind it, and
 * the accelerometer with the magnetometer where not. Magnetic north only: true
 * north needs a position, and this tool asks for none.
 *
 * Publishes: heading (deg, magnetic), upright (1/0).
 */
class CompassTool(ctx: ToolContext) : Tool(ctx) {

    private val leases = ArrayList<AutoCloseable>()
    private val r = FloatArray(9)
    private val axis = FloatArray(3)
    private val grav = FloatArray(3)
    private val geo = FloatArray(3)
    private var haveGrav = false
    private var haveGeo = false

    // Smoothed heading as a unit vector, so 359 -> 1 does not swing through 180.
    @Volatile private var hx = 0f
    @Volatile private var hy = 1f
    @Volatile private var hasData = false
    @Volatile private var upright = false
    @Volatile private var accuracy = SensorManager.SENSOR_STATUS_ACCURACY_HIGH
    @Volatile private var noSensor = false

    // World "up" in device axes, for capturing a mount.
    @Volatile private var upX = 0f
    @Volatile private var upY = 0f
    @Volatile private var upZ = 0f

    @Volatile private var mount: Mount? = null
    private var note: String? = null
    private var noteUntil = 0L

    /** 0 = the flat card, 1 = the 3D globe. In the area's config. */
    @Volatile private var view = 0

    init {
        mount = try { Mount.fromJson(JSONObject(ctx.config).optString("mount")) } catch (_: Exception) { null }
        view = try { JSONObject(ctx.config).optInt("view", 0).coerceIn(0, 1) } catch (_: Exception) { 0 }
    }

    override fun onState(old: ToolState, new: ToolState) {
        if (new.run == Run.RUNNING && leases.isEmpty()) start()
        else if (new.run != Run.RUNNING) stop()
    }

    private fun start() {
        val hub = ctx.sensors
        // The magnetometer is held either way: its accuracy is what says "calibrate me".
        val mag = hub.acquire(Sensor.TYPE_MAGNETIC_FIELD, SensorHub.RATE_UI_US) { e ->
            accuracy = e.accuracy
            if (!hub.has(Sensor.TYPE_ROTATION_VECTOR)) {
                e.values.copyInto(geo, 0, 0, 3)
                haveGeo = true
                fromAccelMag()
            }
        }
        if (mag == null) {
            noSensor = true
            ctx.redraw(0)
            return
        }
        leases += mag
        val rv = hub.acquire(Sensor.TYPE_ROTATION_VECTOR, SensorHub.RATE_UI_US) { e ->
            SensorManager.getRotationMatrixFromVector(r, e.values)
            fromMatrix()
        }
        if (rv != null) {
            leases += rv
        } else {
            hub.acquire(Sensor.TYPE_ACCELEROMETER, SensorHub.RATE_UI_US) { e ->
                e.values.copyInto(grav, 0, 0, 3)
                haveGrav = true
            }?.let { leases += it }
        }
    }

    private fun stop() {
        for (l in leases) l.close()
        leases.clear()
        haveGrav = false
        haveGeo = false
        drawnHeading = Float.NaN
        drawnFlags = -1
    }

    private var lastNs = 0L

    /** The attitude as the last fix left it (device to world), for the globe to draw from. */
    private val gm = FloatArray(9)
    private val shownM = FloatArray(9)

    private fun fromAccelMag() {
        if (!haveGrav || !haveGeo) return
        if (SensorManager.getRotationMatrix(r, null, grav, geo)) fromMatrix()
    }

    /** [r] maps device to world (east, north, up); its last row is "up" in device axes. */
    private fun fromMatrix() {
        upX = r[6]; upY = r[7]; upZ = r[8]
        System.arraycopy(r, 0, gm, 0, 9)
        val m = mount
        if (m != null) {
            m.forward(axis)
            upright = m.kind == Mount.Kind.VERTICAL
        } else {
            val flatness = abs(r[8])
            val side = sqrt(r[6] * r[6] + r[7] * r[7])
            // Hysteresis around 45 degrees so the reading does not flicker between modes.
            val up = when (Units.held) {
                Held.FLAT -> false
                Held.UPRIGHT -> true
                Held.AUTO -> if (upright) flatness < side * 1.2f else flatness < side * 0.8f
            }
            upright = up
            if (up) {
                axis[0] = 0f; axis[1] = 0f; axis[2] = -1f // the camera
            } else {
                ScreenAxes.fromScreen(DisplayRotation.rotation, 0f, 1f, axis) // the displayed top edge
            }
        }
        // The axis in world coordinates; its bearing is the heading.
        val e = r[0] * axis[0] + r[1] * axis[1] + r[2] * axis[2]
        val n = r[3] * axis[0] + r[4] * axis[1] + r[5] * axis[2]
        val now = SystemClock.elapsedRealtimeNanos()
        val len = sqrt(e * e + n * n)
        if (len < 0.1f) return // the axis points at the sky: no bearing
        val nx = e / len
        val ny = n / len
        if (!hasData) {
            hx = nx; hy = ny
            hasData = true
        } else {
            // Smoothed over half a second of time, as the F16 HUD's heading damper is.
            val a = ((now - lastNs) / 1e9f / WINDOW_S).coerceIn(0f, 1f)
            hx += (nx - hx) * a
            hy += (ny - hy) * a
        }
        lastNs = now
        val h = heading()
        ctx.publish("heading", Math.round(h) % 360)
        ctx.publish("upright", if (upright) 1 else 0)
        // Redraw only for a change that shows: a compass at rest jitters by
        // tenths of a degree, and redrawing for that kept a core busy.
        val flags = (if (upright) 1 else 0) or (if (accuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW) 2 else 0)
        var moved = false
        if (view == 1) for (i in 0 until 9) if (abs(r[i] - shownM[i]) > 0.006f) { moved = true; break }
        if ((flags != drawnFlags || moved || Heading.diff(h, drawnHeading) >= REDRAW_DEG) && ctx.redraw()) {
            drawnHeading = h
            drawnFlags = flags
            System.arraycopy(r, 0, shownM, 0, 9)
        }
    }

    /** What the last redraw showed. Sensor thread. */
    private var drawnHeading = Float.NaN
    private var drawnFlags = -1

    override fun recalibrate(): Boolean {
        mount = null
        Units.setHeld(Held.AUTO)
        upright = false
        say("RECALIBRATED: ORIENTATION DETECTED AGAIN")
        return true
    }

    override fun menuItems(): List<Pair<String, String>> = listOf(
        "view" to "VIEW: " + (if (view == 0) "CARD > GLOBE" else "GLOBE > CARD"),
        "held" to Units.heldItem(),
        "mount" to (mount?.let { "CLEAR MOUNT (${it.kind.label})" } ?: "SET MOUNT"),
    )

    override fun onMenu(id: String): Boolean {
        if (id == "view") {
            view = 1 - view
            val o = try { JSONObject(ctx.config) } catch (_: Exception) { JSONObject() }
            o.put("view", view)
            ctx.saveConfig(o.toString())
            drawnFlags = -1
            ctx.redraw(0)
        } else if (id == "mount") toggleMount()
        else if (id == "held") { Units.setHeld(Units.held.next()); say("HELD " + Units.held.label) }
        return false
    }

    /** yacht-compass's long press: capture the pose the device is in, or let go of the one held. */
    private fun toggleMount() {
        if (mount != null) {
            mount = null
            say("MOUNT CLEARED")
        } else if (!hasData) {
            say("START THE COMPASS FIRST")
            return
        } else {
            val top = ScreenAxes.fromScreen(DisplayRotation.rotation, 0f, 1f, FloatArray(3))
            val m = Mount.capture(upX, upY, upZ, top[0], top[1])
            mount = m
            say(when (m?.kind) {
                Mount.Kind.FLAT -> "FLAT MOUNT: TOP EDGE = FORWARD"
                Mount.Kind.VERTICAL -> "VERTICAL MOUNT: CAMERA = FORWARD"
                null -> "HOLD FLAT OR UPRIGHT, THEN SET MOUNT"
            })
        }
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

    /** 0..360, 0 = magnetic north. */
    private fun heading(): Float {
        val d = Math.toDegrees(atan2(hx, hy).toDouble()).toFloat()
        return (d + 360f) % 360f
    }

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val tri = Path()

    override fun draw(c: Canvas, rect: RectF, s: ToolStyle) {
        val pad = s.text.textSize * 0.5f
        val x = rect.left + pad
        var y = rect.top + pad - s.dim.ascent()
        if (noSensor) {
            c.drawText("COMPASS", x, y, s.dim)
            c.drawText("NO SENSOR", x, y + s.text.textSize * 1.4f, s.text)
            return
        }
        val m = mount
        val what = when {
            m != null -> "${m.kind.label} MOUNT"
            upright -> "FACING"
            else -> "FLAT"
        }
        c.drawText("COMPASS  $what  MAG", x, y, s.dim)
        if (!hasData) {
            drawNote(c, x, y + s.text.fontSpacing * 1.2f, s)
            return
        }
        val h = heading()
        y += s.dim.descent() - s.big.ascent()
        c.drawText(String.format(Locale.US, "%03d° %s", Math.round(h) % 360, Heading.cardinal(h)), x, y, s.big)
        y += s.big.descent()
        if (accuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW) {
            y -= s.text.ascent()
            c.drawText("CALIBRATE: WAVE IN A FIGURE 8", x, y, s.text)
            y += s.text.descent()
        }
        if (drawNote(c, x, y - s.text.ascent(), s)) y += s.text.fontSpacing
        if (view == 1) drawGlobe(c, rect, s, y + pad, pad, h) else drawCard(c, rect, s, y + pad, pad, h)
    }

    private val front = FloatArray(4 * 64 * 14)
    private val back = FloatArray(4 * 64 * 14)
    private val faint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ghost = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = android.graphics.Typeface.MONOSPACE }
    private val dv = FloatArray(3)
    private val sv = FloatArray(3)

    /**
     * The world as a wire globe seen from the device: the equator is the horizon with N, E, S and W on
     * it, the meridians meet overhead and underfoot. It turns as the device does, so tilting it shows
     * which way is north in three dimensions. Near lines are bright, far ones faint.
     */
    private fun drawGlobe(c: Canvas, rect: RectF, s: ToolStyle, top: Float, pad: Float, h: Float) {
        val room = min(rect.width() - 2 * pad, rect.bottom - pad - top)
        if (room < s.text.textSize * 4) return
        val cx = rect.centerX()
        val cy = top + room / 2
        val rad = room / 2 - pad
        val m = gm
        // A world point (east, north, up) to the screen: x right, y up, z towards the viewer.
        fun project(e: Float, n: Float, u: Float, out: FloatArray) {
            dv[0] = m[0] * e + m[3] * n + m[6] * u
            dv[1] = m[1] * e + m[4] * n + m[7] * u
            dv[2] = m[2] * e + m[5] * n + m[8] * u
            ScreenAxes.toScreen(DisplayRotation.rotation, dv[0], dv[1], dv[2], out)
        }
        var nf = 0
        var nb = 0
        fun seg(ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float) {
            val near = az + bz > 0f
            val a = if (near) front else back
            val n = if (near) nf else nb
            if (n + 4 > a.size) return
            a[n] = cx + ax * rad; a[n + 1] = cy - ay * rad; a[n + 2] = cx + bx * rad; a[n + 3] = cy - by * rad
            if (near) nf += 4 else nb += 4
        }
        val steps = 48
        val px = FloatArray(3)
        val qx = FloatArray(3)
        // Parallels: the equator (the horizon) and 30 and 60 degrees above and below it.
        for (lat in intArrayOf(-60, -30, 0, 30, 60)) {
            val la = Math.toRadians(lat.toDouble())
            val cl = cos(la).toFloat()
            val sl = sin(la).toFloat()
            for (k in 0 until steps) {
                val a0 = 2 * Math.PI * k / steps
                val a1 = 2 * Math.PI * (k + 1) / steps
                project(sin(a0).toFloat() * cl, cos(a0).toFloat() * cl, sl, px)
                project(sin(a1).toFloat() * cl, cos(a1).toFloat() * cl, sl, qx)
                seg(px[0], px[1], px[2], qx[0], qx[1], qx[2])
            }
        }
        // Meridians every 30 degrees, from the underfoot pole to the overhead one.
        for (lon in 0 until 12) {
            val lo = Math.toRadians(lon * 30.0)
            val se = sin(lo).toFloat()
            val ce = cos(lo).toFloat()
            for (k in 0 until steps / 2) {
                val a0 = -Math.PI / 2 + Math.PI * k / (steps / 2)
                val a1 = -Math.PI / 2 + Math.PI * (k + 1) / (steps / 2)
                project(se * cos(a0).toFloat(), ce * cos(a0).toFloat(), sin(a0).toFloat(), px)
                project(se * cos(a1).toFloat(), ce * cos(a1).toFloat(), sin(a1).toFloat(), qx)
                seg(px[0], px[1], px[2], qx[0], qx[1], qx[2])
            }
        }
        faint.set(s.line)
        faint.alpha = 55
        c.drawLines(back, 0, nb, faint)
        c.drawLines(front, 0, nf, s.line)
        c.drawCircle(cx, cy, rad, s.line)
        // The cardinal points on the horizon; the far ones are dim.
        val names = arrayOf("N", "E", "S", "W")
        for (k in 0 until 4) {
            val a = Math.toRadians(k * 90.0)
            project(sin(a).toFloat(), cos(a).toFloat(), 0f, sv)
            val near = sv[2] >= 0f
            val p = if (k == 0) s.text else s.dim
            val lx = cx + sv[0] * rad * 1.0f
            val ly = cy - sv[1] * rad * 1.0f
            if (k == 0) {
                c.drawCircle(lx, ly, rad * (if (near) 0.07f else 0.045f), if (near) s.needle else s.line)
            }
            val ox = lx + (if (sv[0] >= 0) 1 else -1) * s.text.textSize * 0.2f
            c.drawText(names[k], if (sv[0] >= 0) ox else ox - p.measureText(names[k]), ly - (p.ascent() + p.descent()) / 2, if (near) p else ghost.also { it.color = p.color; it.alpha = 90; it.textSize = p.textSize })
        }
        // Overhead, and the line of sight.
        project(0f, 0f, 1f, sv)
        if (sv[2] > 0f) c.drawCircle(cx + sv[0] * rad, cy - sv[1] * rad, rad * 0.025f, s.fill)
        c.drawLine(cx - rad * 0.08f, cy, cx + rad * 0.08f, cy, s.line)
        c.drawLine(cx, cy - rad * 0.08f, cx, cy + rad * 0.08f, s.line)
        // The direction being read, fixed at the top.
        c.drawLine(cx, cy - rad - pad * 0.8f, cx, cy - rad * 0.9f, stroke)
    }

    /** The answer to SET MOUNT, for a few seconds. True if one was drawn. */
    private fun drawNote(c: Canvas, x: Float, y: Float, s: ToolStyle): Boolean {
        val n = note ?: return false
        if (SystemClock.uptimeMillis() >= noteUntil) {
            note = null
            return false
        }
        c.drawText(n, x, y, s.text)
        return true
    }

    /** The card turned by the heading, under a fixed lubber line at the top. */
    private fun drawCard(c: Canvas, rect: RectF, s: ToolStyle, top: Float, pad: Float, h: Float) {
        val room = min(rect.width() - 2 * pad, rect.bottom - pad - top)
        if (room < s.text.textSize * 4) return
        val cx = rect.centerX()
        val cy = top + room / 2
        val rad = room / 2 - pad
        stroke.color = s.fill.color
        stroke.strokeWidth = max(2f, s.text.textSize * 0.12f)
        c.drawCircle(cx, cy, rad, s.line)
        for (k in 0 until 72) {
            val deg = k * 5f
            val a = Math.toRadians((deg - h - 90f).toDouble())
            val len = when {
                k % 18 == 0 -> 0.16f
                k % 2 == 0 -> 0.09f
                else -> 0.05f
            }
            val ux = cos(a).toFloat()
            val uy = sin(a).toFloat()
            c.drawLine(cx + ux * rad * (1 - len), cy + uy * rad * (1 - len), cx + ux * rad, cy + uy * rad,
                if (k % 18 == 0) stroke else s.line)
        }
        val labels = arrayOf("N", "E", "S", "W")
        for (k in 0 until 4) {
            val a = Math.toRadians((k * 90f - h - 90f).toDouble())
            val lr = rad * 0.68f
            val lx = cx + cos(a).toFloat() * lr
            val ly = cy + sin(a).toFloat() * lr
            val p = if (k == 0) s.text else s.dim
            c.drawText(labels[k], lx - p.measureText(labels[k]) / 2, ly - (p.ascent() + p.descent()) / 2, p)
        }
        // The north end of the needle, a filled triangle pointing at N on the card.
        val an = Math.toRadians((-h - 90f).toDouble())
        val ux = cos(an).toFloat()
        val uy = sin(an).toFloat()
        val w = rad * 0.08f
        tri.reset()
        tri.moveTo(cx + ux * rad * 0.45f, cy + uy * rad * 0.45f)
        tri.lineTo(cx - uy * w, cy + ux * w)
        tri.lineTo(cx + uy * w, cy - ux * w)
        tri.close()
        c.drawPath(tri, s.needle)
        c.drawLine(cx, cy, cx - ux * rad * 0.45f, cy - uy * rad * 0.45f, s.line)
        // Lubber line: the direction being read.
        c.drawLine(cx, cy - rad - pad * 0.8f, cx, cy - rad * 0.8f, stroke)
    }

    override fun onDestroy() = stop()

    private companion object {
        const val WINDOW_S = 0.5f
        const val NOTE_MS = 3000L
        /** Half a degree: the card moves a few pixels at the rim of a full screen. */
        const val REDRAW_DEG = 0.5f
    }
}

/** Names for directions. Pure, unit-tested. */
object Heading {
    private val POINTS = arrayOf(
        "N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE",
        "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW",
    )

    /** The nearest of the 16 compass points. */
    fun cardinal(deg: Float): String {
        val d = ((deg % 360f) + 360f) % 360f
        return POINTS[((d + 11.25f) / 22.5f).toInt() % 16]
    }

    /** The angle between two headings, 0..180, across north as well. NaN counts as far apart. */
    fun diff(a: Float, b: Float): Float {
        if (a.isNaN() || b.isNaN()) return 180f
        val d = abs(a - b) % 360f
        return if (d > 180f) 360f - d else d
    }
}
