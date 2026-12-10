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

    /** 0 = the flat card, 1 = the 3D globe, 2 = the HUD sphere. In the area's config. */
    @Volatile private var view = 0

    init {
        mount = try { Mount.fromJson(JSONObject(ctx.config).optString("mount")) } catch (_: Exception) { null }
        view = try { JSONObject(ctx.config).optInt("view", 0).coerceIn(0, 2) } catch (_: Exception) { 0 }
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
        if (view >= 1) for (i in 0 until 9) if (abs(r[i] - shownM[i]) > 0.006f) { moved = true; break }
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
        "view" to "VIEW: " + VIEWS[view] + " > " + VIEWS[(view + 1) % VIEWS.size],
        "held" to Units.heldItem(),
        "mount" to (mount?.let { "CLEAR MOUNT (${it.kind.label})" } ?: "SET MOUNT"),
    )

    override fun onMenu(id: String): Boolean {
        if (id == "view") {
            view = (view + 1) % VIEWS.size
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
        when (view) {
            1 -> drawGlobe(c, rect, s, y + pad, pad, h)
            2 -> drawHud(c, rect, s, y + pad, pad, h)
            else -> drawCard(c, rect, s, y + pad, pad, h)
        }
    }

    private val ghost = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = android.graphics.Typeface.MONOSPACE }
    private val ball = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val lab = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD) }
    private val wire = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val dv = FloatArray(3)
    private val sv = FloatArray(3)
    private val sv2 = FloatArray(3)
    private var shaderFor = 0f
    private var shaderAt = 0f
    private val points = arrayOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")

    /**
     * The world as a solid dark ball seen from the device, in the manner of a compass sphere: the
     * horizon runs round its middle lettered with the 16 points of the compass, the north meridian is
     * drawn heavy, and a compass rose sits on top where the ball points at the sky. It turns as the
     * device tilts. Only the near side is drawn; a label shrinks as it turns away.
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
        // The ball: dark, lit from the upper left, in the desktop's own colour at the rim.
        if (shaderFor != rad || shaderAt != cx + cy) {
            shaderFor = rad; shaderAt = cx + cy
            ball.shader = android.graphics.RadialGradient(cx - rad * 0.35f, cy - rad * 0.4f, rad * 1.5f,
                intArrayOf(0xFF4A4F52.toInt(), 0xFF202427.toInt(), 0xFF060809.toInt()), floatArrayOf(0f, 0.55f, 1f), android.graphics.Shader.TileMode.CLAMP)
        }
        c.drawCircle(cx, cy, rad, ball)
        rim.color = s.line.color
        rim.strokeWidth = max(2f, s.text.textSize * 0.1f)
        c.drawCircle(cx, cy, rad, rim)
        wire.color = 0xFF8A9499.toInt()
        wire.strokeWidth = max(1.5f, s.text.textSize * 0.07f)
        // A great-circle arc, drawn only where it faces us.
        val a0 = FloatArray(3)
        val a1 = FloatArray(3)
        fun arc(f: (Double, FloatArray) -> Unit, from: Double, to: Double, n: Int, paint: Paint) {
            f(from, a0)
            for (k in 1..n) {
                f(from + (to - from) * k / n, a1)
                if (a0[2] > 0f && a1[2] > 0f) c.drawLine(cx + a0[0] * rad, cy - a0[1] * rad, cx + a1[0] * rad, cy - a1[1] * rad, paint)
                System.arraycopy(a1, 0, a0, 0, 3)
            }
        }
        // Meridians every 30 degrees, from the underfoot pole to the overhead one; the north one heavy.
        for (lon in 0 until 12) {
            val lo = Math.toRadians(lon * 30.0)
            val se = sin(lo).toFloat()
            val ce = cos(lo).toFloat()
            val heavy = lon == 0
            val paint = if (heavy) rim.also { it.color = 0xFFEFF3F5.toInt(); it.strokeWidth = max(3f, s.text.textSize * 0.16f) } else wire
            arc({ a, out -> project(se * cos(a).toFloat(), ce * cos(a).toFloat(), sin(a).toFloat(), out) }, -Math.PI / 2, Math.PI / 2, 32, paint)
        }
        rim.color = s.line.color
        rim.strokeWidth = max(2f, s.text.textSize * 0.1f)
        // Parallels at 30 and 60 degrees both sides, and the horizon.
        for (lat in intArrayOf(-60, -30, 0, 30)) {
            val la = Math.toRadians(lat.toDouble())
            val cl = cos(la).toFloat()
            val sl = sin(la).toFloat()
            arc({ a, out -> project(sin(a).toFloat() * cl, cos(a).toFloat() * cl, sl, out) }, 0.0, 2 * Math.PI, 72, wire)
        }
        // The compass rose on the cap: a bright ring at 65 degrees with a tick every 10 degrees.
        run {
            val la = Math.toRadians(65.0)
            val cl = cos(la).toFloat(); val sl = sin(la).toFloat()
            val ring = rim.also { it.color = 0xFFD8DEE1.toInt(); it.strokeWidth = max(3f, s.text.textSize * 0.14f) }
            arc({ a, out -> project(sin(a).toFloat() * cl, cos(a).toFloat() * cl, sl, out) }, 0.0, 2 * Math.PI, 72, ring)
            val lo = Math.toRadians(72.0)
            val tick = wire.also { it.color = s.fill.color }
            for (k in 0 until 36) {
                val a = Math.toRadians(k * 10.0)
                project(sin(a).toFloat() * cl, cos(a).toFloat() * cl, sl, sv)
                project(sin(a).toFloat() * cos(lo).toFloat(), cos(a).toFloat() * cos(lo).toFloat(), sin(lo).toFloat(), sv2)
                if (sv[2] > 0f && sv2[2] > 0f) c.drawLine(cx + sv[0] * rad, cy - sv[1] * rad, cx + sv2[0] * rad, cy - sv2[1] * rad, tick)
            }
            project(0f, 0f, 1f, sv)
            if (sv[2] > 0f) {
                c.drawCircle(cx + sv[0] * rad, cy - sv[1] * rad, rad * 0.05f, s.fill)
            }
            wire.color = 0xFF8A9499.toInt()
        }
        // The 16 points on the horizon, lettered along it and turned to follow it. The four main ones are
        // bright and carry their bearing underneath.
        for (k in 0 until 16) {
            val deg = k * 22.5
            val a = Math.toRadians(deg)
            project(sin(a).toFloat(), cos(a).toFloat(), 0f, sv)
            if (sv[2] <= 0.12f) continue
            // The way the horizon runs here, on the screen.
            val b = Math.toRadians(deg + 4.0)
            project(sin(b).toFloat(), cos(b).toFloat(), 0f, sv2)
            var ang = Math.toDegrees(atan2((-(sv2[1] - sv[1])).toDouble(), (sv2[0] - sv[0]).toDouble())).toFloat()
            if (ang > 90f) ang -= 180f
            if (ang < -90f) ang += 180f
            val main = k % 4 == 0
            val size = s.text.textSize * (if (main) 1.5f else 0.95f) * (0.45f + 0.55f * sv[2])
            lab.textSize = size
            lab.color = if (main) (if (k == 0) s.needle.color else s.fill.color) else 0xFFE6EBED.toInt()
            lab.alpha = (255 * sv[2].coerceIn(0.25f, 1f)).toInt()
            val lx = cx + sv[0] * rad
            val ly = cy - sv[1] * rad
            c.save()
            c.translate(lx, ly)
            c.rotate(ang)
            c.drawText(points[k], -lab.measureText(points[k]) / 2, -(lab.ascent() + lab.descent()) / 2, lab)
            if (main) {
                lab.textSize = size * 0.55f
                val d = String.format(Locale.US, "%d°", k * 90 / 4)
                c.drawText(d, -lab.measureText(d) / 2, size * 0.95f, lab)
            }
            c.restore()
        }
        // The line of sight, and the direction being read, fixed at the top.
        c.drawLine(cx - rad * 0.06f, cy, cx + rad * 0.06f, cy, s.line)
        c.drawLine(cx, cy - rad * 0.06f, cx, cy + rad * 0.06f, s.line)
        c.drawLine(cx, cy - rad - pad * 0.8f, cx, cy - rad * 0.92f, stroke)
    }

    private val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(10f, 9f), 0f)
    }
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val needlePath = Path()

    /**
     * A HUD armillary: a see-through sphere with a lettered horizon disc inside it and a needle lying on
     * the disc, red to the north and white to the south. The disc stays level with the world however the
     * device is tilted, so you see the tilt as the disc's. Round it, a fixed bezel with a bearing scale
     * that turns to put the heading at the top.
     */
    private fun drawHud(c: Canvas, rect: RectF, s: ToolStyle, top: Float, pad: Float, h: Float) {
        val room = min(rect.width() - 2 * pad, rect.bottom - pad - top)
        if (room < s.text.textSize * 4) return
        val cx = rect.centerX()
        val cy = top + room / 2
        val rad = room / 2 - pad
        val inner = rad * 0.9f
        val m = gm
        fun project(e: Float, n: Float, u: Float, out: FloatArray) {
            dv[0] = m[0] * e + m[3] * n + m[6] * u
            dv[1] = m[1] * e + m[4] * n + m[7] * u
            dv[2] = m[2] * e + m[5] * n + m[8] * u
            ScreenAxes.toScreen(DisplayRotation.rotation, dv[0], dv[1], dv[2], out)
        }
        val lw = max(1.5f, s.text.textSize * 0.07f)
        wire.color = s.line.color; wire.strokeWidth = lw
        dash.color = s.line.color; dash.alpha = 140; dash.strokeWidth = lw
        // The bezel: a ring, ticks every 5 degrees and a number every 45, turned to put the heading on top.
        rim.color = s.line.color; rim.strokeWidth = max(3f, s.text.textSize * 0.14f)
        c.drawCircle(cx, cy, rad, rim)
        for (k in 0 until 72) {
            val deg = k * 5f
            val a = Math.toRadians((deg - h - 90f).toDouble())
            val len = if (k % 9 == 0) 0.07f else if (k % 2 == 0) 0.04f else 0.025f
            val ux = cos(a).toFloat(); val uy = sin(a).toFloat()
            c.drawLine(cx + ux * rad * (1 - len), cy + uy * rad * (1 - len), cx + ux * rad, cy + uy * rad, wire)
        }
        lab.textSize = s.text.textSize * 0.8f
        lab.color = s.dim.color; lab.alpha = 255
        for (k in 0 until 8) {
            val deg = k * 45
            val a = Math.toRadians((deg - h - 90f).toDouble())
            val tx = cx + cos(a).toFloat() * rad * 1.0f
            val ty = cy + sin(a).toFloat() * rad * 1.0f
            val label = deg.toString()
            c.drawText(label, tx - lab.measureText(label) / 2, ty - (lab.ascent() + lab.descent()) / 2, lab.also { it.color = 0xFFFFFFFF.toInt(); it.alpha = 200 })
        }
        // Great circles through the sphere: the north-south and east-west verticals, dashed.
        val a0 = FloatArray(3); val a1 = FloatArray(3)
        fun arc(f: (Double, FloatArray) -> Unit, n: Int, paint: Paint, close: Boolean = true) {
            f(0.0, a0)
            for (k in 1..n) {
                f(2 * Math.PI * k / n, a1)
                c.drawLine(cx + a0[0] * inner, cy - a0[1] * inner, cx + a1[0] * inner, cy - a1[1] * inner, paint)
                System.arraycopy(a1, 0, a0, 0, 3)
            }
        }
        arc({ a, o -> project(0f, cos(a).toFloat(), sin(a).toFloat(), o) }, 72, dash)
        arc({ a, o -> project(cos(a).toFloat(), 0f, sin(a).toFloat(), o) }, 72, dash)
        // The horizon disc: concentric rings, and a bearing scale on its rim.
        for (f in floatArrayOf(1f, 0.74f, 0.48f, 0.22f)) {
            arc({ a, o -> project(sin(a).toFloat() * f, cos(a).toFloat() * f, 0f, o) }, 72, if (f == 1f) wire else dash)
        }
        wire.color = s.line.color
        for (k in 0 until 72) {
            val a = Math.toRadians(k * 5.0)
            val long = k % 9 == 0
            val r0 = if (long) 0.9f else 0.95f
            project(sin(a).toFloat() * r0, cos(a).toFloat() * r0, 0f, sv)
            project(sin(a).toFloat(), cos(a).toFloat(), 0f, sv2)
            c.drawLine(cx + sv[0] * inner, cy - sv[1] * inner, cx + sv2[0] * inner, cy - sv2[1] * inner, wire)
        }
        // The cardinal letters, just inside the rim of the disc.
        val names = arrayOf("N", "E", "S", "W")
        lab.textSize = s.text.textSize * 1.1f
        for (k in 0 until 4) {
            val a = Math.toRadians(k * 90.0)
            project(sin(a).toFloat() * 0.8f, cos(a).toFloat() * 0.8f, 0f, sv)
            lab.color = if (k == 0) 0xFFFF4040.toInt() else 0xFFFFFFFF.toInt()
            lab.alpha = 255
            c.drawText(names[k], cx + sv[0] * inner - lab.measureText(names[k]) / 2, cy - sv[1] * inner - (lab.ascent() + lab.descent()) / 2, lab)
        }
        // The needle on the disc: red to the north, white to the south.
        fun tri(tipN: Float, color: Int) {
            val tip = FloatArray(3); val l = FloatArray(3); val r = FloatArray(3)
            project(0f, tipN * 0.68f, 0f, tip); project(-0.07f, 0f, 0f, l); project(0.07f, 0f, 0f, r)
            needlePath.reset()
            needlePath.moveTo(cx + tip[0] * inner, cy - tip[1] * inner)
            needlePath.lineTo(cx + l[0] * inner, cy - l[1] * inner)
            needlePath.lineTo(cx + r[0] * inner, cy - r[1] * inner)
            needlePath.close()
            fillP.color = color
            c.drawPath(needlePath, fillP)
        }
        tri(1f, 0xFFE02828.toInt())
        tri(-1f, 0xFFF2F2F2.toInt())
        project(0f, 0f, 0f, sv)
        c.drawCircle(cx + sv[0] * inner, cy - sv[1] * inner, rad * 0.025f, s.fill)
        // Centre line, and the direction being read at the top.
        c.drawLine(cx, cy - rad, cx, cy + rad, dash)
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
        val VIEWS = arrayOf("CARD", "GLOBE", "HUD")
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
