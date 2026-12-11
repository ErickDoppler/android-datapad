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
        if ((flags != drawnFlags || moved || Heading.diff(h, drawnHeading) >= REDRAW_DEG) && ctx.redraw(if (view >= 1) 50L else 33L)) {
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
        com.example.datapad.ui.TextFit.draw(c, "COMPASS  $what  MAG", x, y, rect.width() - 2 * pad, s.dim)
        if (!hasData) {
            drawNote(c, x, y + s.text.fontSpacing * 1.2f, s)
            return
        }
        val h = heading()
        // A small area: the reading in the plain size at the corner, and the picture takes the room under the header.
        val compact = rect.height() < s.big.fontSpacing * 6
        val rp = if (compact) s.text else s.big
        y += s.dim.descent() - rp.ascent()
        com.example.datapad.ui.TextFit.draw(c, String.format(Locale.US, "%03d° %s", Math.round(h) % 360, Heading.cardinal(h)), x, y, rect.width() - 2 * pad, rp)
        if (compact) {
            val t = y + rp.descent() + pad * 0.25f
            when (view) {
                1 -> drawGlobe(c, rect, s, t, pad, h)
                2 -> drawHud(c, rect, s, t, pad, h)
                else -> drawCard(c, rect, s, t, pad, h)
            }
            return
        }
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

    // Lines are gathered here and drawn with one drawLines call per paint: hundreds of separate drawLine
    // calls, and a dash effect on each, were what made the 3D views eat the CPU.
    private var segs = FloatArray(2048)
    private var segN = 0
    private fun seg(x0: Float, y0: Float, x1: Float, y1: Float) {
        if (segN + 4 > segs.size) segs = segs.copyOf(segs.size * 2)
        segs[segN++] = x0; segs[segN++] = y0; segs[segN++] = x1; segs[segN++] = y1
    }
    private fun flushSegs(c: Canvas, p: Paint) {
        if (segN > 0) c.drawLines(segs, 0, segN, p)
        segN = 0
    }

    // Unit-circle and latitude tables, so the draw does no trigonometry for the grid.
    private val sin48 = FloatArray(49) { sin(2.0 * Math.PI * it / 48).toFloat() }
    private val cos48 = FloatArray(49) { cos(2.0 * Math.PI * it / 48).toFloat() }
    private val latS = FloatArray(25) { sin(-Math.PI / 2 + Math.PI * it / 24).toFloat() }
    private val latC = FloatArray(25) { cos(-Math.PI / 2 + Math.PI * it / 24).toFloat() }
    private val pa = FloatArray(3)
    private val pb = FloatArray(3)

    /** A world point (east, north, up) to the screen: x right, y up, z towards the viewer. */
    private fun proj(m: FloatArray, e: Float, n: Float, u: Float, out: FloatArray) {
        dv[0] = m[0] * e + m[3] * n + m[6] * u
        dv[1] = m[1] * e + m[4] * n + m[7] * u
        dv[2] = m[2] * e + m[5] * n + m[8] * u
        ScreenAxes.toScreen(DisplayRotation.rotation, dv[0], dv[1], dv[2], out)
    }

    /** A parallel (or a circle in a plane) as segments; [front] keeps only what faces us, [dashed] every other one. */
    private fun ring(m: FloatArray, cx: Float, cy: Float, rad: Float, sl: Float, cl: Float, front: Boolean, dashed: Boolean) {
        proj(m, sin48[0] * cl, cos48[0] * cl, sl, pa)
        for (k in 1..48) {
            proj(m, sin48[k] * cl, cos48[k] * cl, sl, pb)
            if ((!dashed || k % 2 == 0) && (!front || (pa[2] > 0f && pb[2] > 0f))) seg(cx + pa[0] * rad, cy - pa[1] * rad, cx + pb[0] * rad, cy - pb[1] * rad)
            pa[0] = pb[0]; pa[1] = pb[1]; pa[2] = pb[2]
        }
    }

    /** A meridian from the underfoot pole to the overhead one, in the vertical plane through (se, ce). */
    private fun meridian(m: FloatArray, cx: Float, cy: Float, rad: Float, se: Float, ce: Float, front: Boolean) {
        proj(m, se * latC[0], ce * latC[0], latS[0], pa)
        for (k in 1..24) {
            proj(m, se * latC[k], ce * latC[k], latS[k], pb)
            if (!front || (pa[2] > 0f && pb[2] > 0f)) seg(cx + pa[0] * rad, cy - pa[1] * rad, cx + pb[0] * rad, cy - pb[1] * rad)
            pa[0] = pb[0]; pa[1] = pb[1]; pa[2] = pb[2]
        }
    }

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
        // The ball: dark, lit from the upper left.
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
        // Meridians every 30 degrees (the north one heavy, below) and parallels, all in one batch.
        for (lon in 1 until 12) meridian(m, cx, cy, rad, sin48[lon * 4], cos48[lon * 4], true)
        for (lat in intArrayOf(-60, -30, 0, 30)) {
            val la = Math.toRadians(lat.toDouble())
            ring(m, cx, cy, rad, sin(la).toFloat(), cos(la).toFloat(), true, false)
        }
        flushSegs(c, wire)
        meridian(m, cx, cy, rad, 0f, 1f, true)
        rim.color = 0xFFEFF3F5.toInt()
        rim.strokeWidth = max(3f, s.text.textSize * 0.16f)
        flushSegs(c, rim)
        // The compass rose on the cap: a bright ring at 65 degrees with a tick every 10 degrees.
        val cl = 0.42261827f // cos 65
        val sl = 0.9063078f // sin 65
        ring(m, cx, cy, rad, sl, cl, true, false)
        rim.color = 0xFFD8DEE1.toInt()
        rim.strokeWidth = max(3f, s.text.textSize * 0.14f)
        flushSegs(c, rim)
        val lo = cos(Math.toRadians(72.0)).toFloat()
        val so = sin(Math.toRadians(72.0)).toFloat()
        for (k in 0 until 48 step 4) { // every 30 degrees on the table; the finer ticks cost more than they show
            proj(m, sin48[k] * cl, cos48[k] * cl, sl, pa)
            proj(m, sin48[k] * lo, cos48[k] * lo, so, pb)
            if (pa[2] > 0f && pb[2] > 0f) seg(cx + pa[0] * rad, cy - pa[1] * rad, cx + pb[0] * rad, cy - pb[1] * rad)
        }
        for (k in 2 until 48 step 4) {
            proj(m, sin48[k] * cl, cos48[k] * cl, sl, pa)
            proj(m, sin48[k] * lo, cos48[k] * lo, so, pb)
            if (pa[2] > 0f && pb[2] > 0f) seg(cx + pa[0] * rad, cy - pa[1] * rad, cx + pb[0] * rad, cy - pb[1] * rad)
        }
        wire.color = s.fill.color
        flushSegs(c, wire)
        proj(m, 0f, 0f, 1f, sv)
        if (sv[2] > 0f) c.drawCircle(cx + sv[0] * rad, cy - sv[1] * rad, rad * 0.05f, s.fill)
        // The 16 points on the horizon, lettered along it and turned to follow it. The four main ones are
        // bright and carry their bearing underneath.
        for (k in 0 until 16) {
            val deg = k * 22.5
            val a = Math.toRadians(deg)
            val ea = sin(a).toFloat()
            val na = cos(a).toFloat()
            proj(m, ea, na, 0f, sv)
            if (sv[2] <= 0.12f) continue
            val b = Math.toRadians(deg + 4.0)
            proj(m, sin(b).toFloat(), cos(b).toFloat(), 0f, sv2)
            var ang = Math.toDegrees(atan2((-(sv2[1] - sv[1])).toDouble(), (sv2[0] - sv[0]).toDouble())).toFloat()
            if (ang > 90f) ang -= 180f
            if (ang < -90f) ang += 180f
            val main = k % 4 == 0
            // Sizes in steps of a tenth: a size that changes every frame makes the text engine build new glyphs
            // for sixteen labels every frame, which was most of this view's cost.
            val size = s.text.textSize * (if (main) 1.5f else 0.95f) * (Math.round((0.45f + 0.55f * sv[2]) * 10f) / 10f)
            lab.textSize = size
            lab.color = if (main) (if (k == 0) s.needle.color else s.fill.color) else 0xFFE6EBED.toInt()
            lab.alpha = (255 * sv[2].coerceIn(0.25f, 1f)).toInt()
            c.save()
            c.translate(cx + sv[0] * rad, cy - sv[1] * rad)
            c.rotate(ang)
            c.drawText(points[k], -lab.measureText(points[k]) / 2, -(lab.ascent() + lab.descent()) / 2, lab)
            if (main) {
                lab.textSize = size * 0.55f
                val d = DEGREES[k / 4]
                c.drawText(d, -lab.measureText(d) / 2, size * 0.95f, lab)
            }
            c.restore()
        }
        // The line of sight, and the direction being read, fixed at the top.
        c.drawLine(cx - rad * 0.06f, cy, cx + rad * 0.06f, cy, s.line)
        c.drawLine(cx, cy - rad * 0.06f, cx, cy + rad * 0.06f, s.line)
        c.drawLine(cx, cy - rad - pad * 0.8f, cx, cy - rad * 0.92f, stroke)
    }

    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val needlePath = Path()
    private val faint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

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
        val lw = max(1.5f, s.text.textSize * 0.07f)
        wire.color = s.line.color; wire.strokeWidth = lw
        faint.color = s.line.color; faint.alpha = 140; faint.strokeWidth = lw
        // The bezel: a ring, ticks every 5 degrees and a number every 45, turned to put the heading on top.
        rim.color = s.line.color; rim.strokeWidth = max(3f, s.text.textSize * 0.14f)
        c.drawCircle(cx, cy, rad, rim)
        for (k in 0 until 72) {
            val a = Math.toRadians((k * 5.0 - h - 90.0))
            val len = if (k % 9 == 0) 0.07f else if (k % 2 == 0) 0.04f else 0.025f
            val ux = cos(a).toFloat(); val uy = sin(a).toFloat()
            seg(cx + ux * rad * (1 - len), cy + uy * rad * (1 - len), cx + ux * rad, cy + uy * rad)
        }
        flushSegs(c, wire)
        lab.textSize = s.text.textSize * 0.8f
        lab.color = 0xFFFFFFFF.toInt(); lab.alpha = 200
        for (k in 0 until 8) {
            val a = Math.toRadians((k * 45.0 - h - 90.0))
            val label = BEZEL[k]
            c.drawText(label, cx + cos(a).toFloat() * rad - lab.measureText(label) / 2, cy + sin(a).toFloat() * rad - (lab.ascent() + lab.descent()) / 2, lab)
        }
        // Great circles through the sphere (the north-south and east-west verticals), dashed by skipping
        // every other segment, and the disc's rings.
        for (k in 1..48) {
            // north-south vertical: (0, cos, sin); east-west: (cos, 0, sin)
            if (k % 2 != 0) continue
            for (plane in 0..1) {
                val k0 = k - 1
                val e0 = if (plane == 0) 0f else cos48[k0]; val n0 = if (plane == 0) cos48[k0] else 0f
                val e1 = if (plane == 0) 0f else cos48[k]; val n1 = if (plane == 0) cos48[k] else 0f
                proj(m, e0, n0, sin48[k0], pa); proj(m, e1, n1, sin48[k], pb)
                seg(cx + pa[0] * inner, cy - pa[1] * inner, cx + pb[0] * inner, cy - pb[1] * inner)
            }
        }
        for (f in floatArrayOf(0.74f, 0.48f, 0.22f)) ring(m, cx, cy, inner, 0f, f, false, true)
        flushSegs(c, faint)
        // The disc's rim and its bearing scale.
        ring(m, cx, cy, inner, 0f, 1f, false, false)
        for (k in 0 until 72) {
            val a = Math.toRadians(k * 5.0)
            val r0 = if (k % 9 == 0) 0.9f else 0.95f
            val e = sin(a).toFloat(); val n = cos(a).toFloat()
            proj(m, e * r0, n * r0, 0f, pa); proj(m, e, n, 0f, pb)
            seg(cx + pa[0] * inner, cy - pa[1] * inner, cx + pb[0] * inner, cy - pb[1] * inner)
        }
        flushSegs(c, wire)
        // The cardinal letters, just inside the rim of the disc.
        lab.textSize = s.text.textSize * 1.1f
        for (k in 0 until 4) {
            proj(m, sin48[k * 12] * 0.8f, cos48[k * 12] * 0.8f, 0f, sv)
            lab.color = if (k == 0) 0xFFFF4040.toInt() else 0xFFFFFFFF.toInt()
            lab.alpha = 255
            c.drawText(CARD[k], cx + sv[0] * inner - lab.measureText(CARD[k]) / 2, cy - sv[1] * inner - (lab.ascent() + lab.descent()) / 2, lab)
        }
        // The needle on the disc: red to the north, white to the south.
        for (north in 0..1) {
            val sign = if (north == 0) 1f else -1f
            proj(m, 0f, sign * 0.68f, 0f, pa); proj(m, -0.07f, 0f, 0f, pb); proj(m, 0.07f, 0f, 0f, sv)
            needlePath.reset()
            needlePath.moveTo(cx + pa[0] * inner, cy - pa[1] * inner)
            needlePath.lineTo(cx + pb[0] * inner, cy - pb[1] * inner)
            needlePath.lineTo(cx + sv[0] * inner, cy - sv[1] * inner)
            needlePath.close()
            fillP.color = if (north == 0) 0xFFE02828.toInt() else 0xFFF2F2F2.toInt()
            c.drawPath(needlePath, fillP)
        }
        proj(m, 0f, 0f, 0f, sv)
        c.drawCircle(cx + sv[0] * inner, cy - sv[1] * inner, rad * 0.025f, s.fill)
        // Centre line, and the direction being read at the top.
        c.drawLine(cx, cy - rad, cx, cy + rad, faint)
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
        if (room < s.text.textSize * 2) return
        val cx = rect.centerX()
        val cy = top + room / 2
        val rad = room / 2 - pad * 0.5f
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
            if (k % 18 == 0) c.drawLine(cx + ux * rad * (1 - len), cy + uy * rad * (1 - len), cx + ux * rad, cy + uy * rad, stroke)
            else seg(cx + ux * rad * (1 - len), cy + uy * rad * (1 - len), cx + ux * rad, cy + uy * rad)
        }
        flushSegs(c, s.line)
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
        val DEGREES = arrayOf("0°", "90°", "180°", "270°")
        val BEZEL = arrayOf("0", "45", "90", "135", "180", "225", "270", "315")
        val CARD = arrayOf("N", "E", "S", "W")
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
