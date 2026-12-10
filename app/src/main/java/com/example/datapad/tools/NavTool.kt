package com.example.datapad.tools

import com.example.datapad.nav.Held
import com.example.datapad.nav.Units
import android.Manifest
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.Location
import android.os.SystemClock
import com.example.datapad.nav.Nav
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
import kotlin.math.hypot
import kotlin.math.min

/**
 * What the aviation and marine instruments share: the sensors they ask for (opened only
 * while the tool runs), the mount (how the device sits in the vehicle: lying flat or
 * upright, captured from the menu), and the rule that a missing sensor is said, never
 * replaced by a made-up number.
 *
 * Sensor callbacks run on the sensor thread and write volatile fields; [draw] reads them.
 */
abstract class NavTool(ctx: ToolContext, private val title: String) : Tool(ctx) {

    protected open val wantAccel = true
    protected open val wantGps = false
    protected open val wantBaro = false
    protected open val wantRotation = false
    protected open val wantGyro = false

    /** How often a changed sample may redraw, ms. */
    protected open val redrawMs = 66L

    private val leases = ArrayList<AutoCloseable>()
    private val hub get() = ctx.sensors

    // Gravity in device axes, smoothed.
    @Volatile protected var dx = 0f
    @Volatile protected var dy = 0f
    @Volatile protected var dz = 0f
    @Volatile protected var haveAccel = false

    @Volatile protected var loc: Location? = null
    @Volatile protected var hpa = Float.NaN
    @Volatile protected var haveRot = false
    protected val rm = FloatArray(9)
    @Volatile protected var gyroX = 0f
    @Volatile protected var gyroY = 0f
    @Volatile protected var gyroZ = 0f
    @Volatile protected var haveGyro = false

    @Volatile protected var mount: Mount? = null
    protected var cfg: JSONObject = try { JSONObject(ctx.config) } catch (_: Exception) { JSONObject() }

    private var note: String? = null
    private var noteUntil = 0L
    private val tmp = FloatArray(3)
    private val rotTmp = FloatArray(9)

    init {
        mount = Mount.fromJson(cfg.optString("mount"))
    }

    protected fun save(key: String, value: Any?) {
        if (value == null) cfg.remove(key) else cfg.put(key, value)
        ctx.saveConfig(cfg.toString())
        ctx.redraw(0)
    }

    // ------------------------------------------------------------------ sensors

    private val gpsUsable get() = hub.gps.present && hub.gps.permitted

    override fun onState(old: ToolState, new: ToolState) {
        if (new.run == Run.RUNNING && leases.isEmpty()) open()
        else if (new.run != Run.RUNNING) close()
    }

    override fun onPermissionsChanged() {
        if (state.run == Run.RUNNING) { close(); open() }
        ctx.redraw(0)
    }

    private fun open() {
        if (wantAccel) hub.acquire(Sensor.TYPE_ACCELEROMETER, SensorHub.RATE_UI_US) { e ->
            val x = e.values[0]; val y = e.values[1]; val z = e.values[2]
            if (!haveAccel) { dx = x; dy = y; dz = z; haveAccel = true }
            dx += (x - dx) * SMOOTH; dy += (y - dy) * SMOOTH; dz += (z - dz) * SMOOTH
            onAccel()
            ctx.redraw(redrawMs)
        }?.let { leases += it }
        if (wantBaro) hub.acquire(Sensor.TYPE_PRESSURE, SensorHub.RATE_SLOW_US) { e ->
            hpa = e.values[0]
            onBaro()
            ctx.redraw(250)
        }?.let { leases += it }
        if (wantRotation) hub.acquire(Sensor.TYPE_ROTATION_VECTOR, SensorHub.RATE_UI_US) { e ->
            SensorManager.getRotationMatrixFromVector(rotTmp, e.values)
            System.arraycopy(rotTmp, 0, rm, 0, 9)
            haveRot = true
            ctx.redraw(redrawMs)
        }?.let { leases += it }
        if (wantGyro) hub.acquire(Sensor.TYPE_GYROSCOPE, SensorHub.RATE_UI_US) { e ->
            gyroX = e.values[0]; gyroY = e.values[1]; gyroZ = e.values[2]
            haveGyro = true
            onGyro(e.timestamp)
            ctx.redraw(redrawMs)
        }?.let { leases += it }
        if (wantGps && gpsUsable) leases += hub.gps.acquire(1_000_000) { f ->
            f.location?.let { loc = it; onFix(it) }
            ctx.redraw(250)
        }
    }

    private fun close() {
        for (l in leases) l.close()
        leases.clear()
    }

    protected open fun onAccel() {}
    protected open fun onGyro(tsNs: Long) {}
    protected open fun onBaro() {}
    protected open fun onFix(l: Location) {}

    override fun onDestroy() = close()

    // ------------------------------------------------------------------ vehicle frame

    /** The sky's direction in vehicle axes (right, forward, up), from the mount or, with none, from the pose. */
    protected fun up(out: FloatArray): FloatArray {
        val m = mount
        if (m != null) return m.project(dx, dy, dz, out)
        val s = ScreenAxes.toScreen(DisplayRotation.rotation, dx, dy, dz, tmp)
        return Nav.unmounted(s[0], s[1], s[2], out, Units.held)
    }

    /** The vehicle's forward axis in device axes, or null when the pose is neither flat nor upright. */
    protected fun forward(out: FloatArray): FloatArray? {
        val m = mount ?: run {
            when (Units.held) {
                Held.FLAT -> return ScreenAxes.fromScreen(DisplayRotation.rotation, 0f, 1f, out)
                Held.UPRIGHT -> { out[0] = 0f; out[1] = 0f; out[2] = -1f; return out }
                Held.AUTO -> Unit
            }
            val top = ScreenAxes.fromScreen(DisplayRotation.rotation, 0f, 1f, FloatArray(3))
            Mount.capture(dx, dy, dz, top[0], top[1])
        } ?: return null
        return m.forward(out)
    }

    /** GPS speed in m/s, or NaN when there is no fix or it is stale. */
    protected fun speedMs(): Float {
        val l = loc ?: return Float.NaN
        if (!l.hasSpeed() || ageMs(l) > STALE_MS) return Float.NaN
        return l.speed
    }

    protected fun trackDeg(): Float {
        val l = loc ?: return Float.NaN
        if (!l.hasBearing() || ageMs(l) > STALE_MS) return Float.NaN
        return l.bearing
    }

    protected fun ageMs(l: Location): Long = (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000L

    // ------------------------------------------------------------------ menu

    /** What a triple tap resets beyond the shared part: a gyro bias, for one. */
    protected open fun onRecalibrate() {}

    override fun recalibrate(): Boolean {
        mount = null
        Units.setHeld(Held.AUTO)
        onRecalibrate()
        say("RECALIBRATED: ORIENTATION DETECTED AGAIN")
        return true
    }

    protected open fun usesMount() = true
    protected open fun toolItems(): List<Pair<String, String>> = emptyList()
    protected open fun onItem(id: String): Boolean = false

    override fun menuItems(): List<Pair<String, String>> {
        val items = ArrayList<Pair<String, String>>()
        items += toolItems()
        items += "held" to Units.heldItem() // on every gauge, whether or not it needs it, so it is always in the same place
        if (usesMount()) items += "mount" to (mount?.let { "CLEAR MOUNT (${it.kind.label})" } ?: "SET MOUNT (FLAT / UPRIGHT)")
        if (wantGps && hub.gps.present && !hub.gps.permitted) items += "allow" to "ALLOW LOCATION"
        return items
    }

    override fun onMenu(id: String): Boolean {
        when (id) {
            "held" -> { Units.setHeld(Units.held.next()); say("HELD " + Units.held.label) }
            "mount" -> toggleMount()
            "allow" -> if (!ctx.askPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) {
                say("OPEN THE DESKTOP TO ALLOW")
            }
            else -> return onItem(id)
        }
        return false
    }

    private fun toggleMount() {
        if (mount != null) {
            mount = null
            say("MOUNT CLEARED")
        } else if (!haveAccel) {
            say("START THE TOOL FIRST")
        } else {
            val top = ScreenAxes.fromScreen(DisplayRotation.rotation, 0f, 1f, FloatArray(3))
            val m = Mount.capture(dx, dy, dz, top[0], top[1])
            mount = m
            say(when (m?.kind) {
                Mount.Kind.FLAT -> "FLAT MOUNT: TOP EDGE = FORWARD"
                Mount.Kind.VERTICAL -> "UPRIGHT MOUNT: CAMERA = FORWARD"
                null -> "HOLD FLAT OR UPRIGHT, THEN SET MOUNT"
            })
        }
        save("mount", mount?.toJson())
        onMountChanged()
    }

    protected open fun onMountChanged() {}

    protected fun say(text: String) {
        note = text
        noteUntil = SystemClock.uptimeMillis() + NOTE_MS
        ctx.redraw(0)
    }

    // ------------------------------------------------------------------ drawing

    /** Why the tool cannot work here, or null. Said instead of a number. */
    protected open fun problem(): String? = null

    protected abstract fun body(c: Canvas, b: RectF, s: ToolStyle)

    /** Lines of text the layout needs the height of: the text size is scaled so they fit. */
    protected open val rows = 8f

    private val tp = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Centred text shrunk to fit [maxW]. [base] is the baseline. */
    protected fun fit(c: Canvas, text: String, cx: Float, base: Float, maxW: Float, from: Paint, size: Float) =
        put(c, text, cx, base, maxW, from, size, Paint.Align.CENTER)

    /** Text starting at [x], shrunk so it is never wider than [maxW]. */
    protected fun left(c: Canvas, text: String, x: Float, base: Float, maxW: Float, from: Paint) =
        put(c, text, x, base, maxW, from, from.textSize, Paint.Align.LEFT)

    /** Text ending at [x], shrunk so it is never wider than [maxW]. */
    protected fun right(c: Canvas, text: String, x: Float, base: Float, maxW: Float, from: Paint) =
        put(c, text, x, base, maxW, from, from.textSize, Paint.Align.RIGHT)

    private fun put(c: Canvas, text: String, x: Float, base: Float, maxW: Float, from: Paint, size: Float, align: Paint.Align) {
        if (maxW < 2f || text.isEmpty()) return
        tp.set(from)
        tp.textSize = size
        tp.textAlign = align
        val w = tp.measureText(text)
        if (w > maxW) tp.textSize = size * maxW / w
        c.drawText(text, x, base, tp)
    }

    // The scaled copies of the style the body draws with.
    private val sText = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sBig = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sDim = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sLine = Paint(Paint.ANTI_ALIAS_FLAG)

    /**
     * The style at the size this area can hold: the global text size, grown or shrunk until the
     * layout's [rows] lines of text fit the height and [COLS] letters fit the width.
     * Text then fits by construction; [fit], [left] and [right] guarantee the widths.
     */
    private fun scaled(s: ToolStyle, w: Float, h: Float): ToolStyle {
        val base = s.text.textSize
        val k = min(MAX_GROW, min(h / (rows + HEADER_ROWS) / base, w / COLS / base)).coerceAtLeast(MIN_SHRINK)
        sText.set(s.text); sText.textSize = base * k
        sBig.set(s.big); sBig.textSize = s.big.textSize * k
        sDim.set(s.dim); sDim.textSize = s.dim.textSize * k
        sLine.set(s.line); sLine.strokeWidth = s.line.strokeWidth * k.coerceIn(0.6f, 1.5f)
        return ToolStyle(sText, sBig, sDim, sLine, s.fill, s.needle)
    }

    final override fun draw(c: Canvas, r: RectF, s0: ToolStyle) {
        val s = scaled(s0, r.width(), r.height())
        val pad = s.text.textSize * 0.5f
        val x = r.left + pad
        // The title is no bigger than the global size, however much room there is.
        val hd = if (s.dim.textSize > s0.dim.textSize) Paint(s.dim).also { it.textSize = s0.dim.textSize } else s.dim
        val y = r.top + pad - hd.ascent()
        val inner = r.width() - pad * 2
        c.save()
        c.clipRect(r)
        // The title keeps its place; the note or mount label takes what is left of the line, shrinking to it.
        val n = note
        val tag = if (n != null && SystemClock.uptimeMillis() < noteUntil) n
        else mount?.let { m -> if (usesMount()) m.kind.label else null }
        val titleW = min(hd.measureText(title), if (tag == null) inner else inner * 0.6f)
        left(c, title, x, y, titleW, hd)
        if (tag != null) right(c, tag, r.right - pad, y, inner - titleW - pad, hd)
        val body = RectF(r.left + pad, y + hd.descent() + pad * 0.5f, r.right - pad, r.bottom - pad)
        if (body.width() >= s.text.textSize * 3 && body.height() >= s.text.textSize * 3) {
            c.clipRect(body)
            val p = problem()
            if (p != null) left(c, p, body.left, body.top - s.text.ascent(), body.width(), s.text)
            else body(c, body, s)
        }
        c.restore()
    }

    /** Common reasons: no sensor, no GPS, no permission. */
    protected fun gpsProblem(): String? = when {
        !hub.gps.present -> "NO GPS"
        !hub.gps.permitted -> "NO PERMISSION - MENU: ALLOW LOCATION"
        else -> null
    }

    protected fun lacks(type: Int) = !hub.has(type)

    protected fun hypot2(a: Float, b: Float) = hypot(a, b)

    companion object {
        const val SMOOTH = 0.1f
        const val STALE_MS = 6000L
        const val NOTE_MS = 3000L
        const val COLS = 10f
        const val MAX_GROW = 1.3f
        const val HEADER_ROWS = 3f
        const val MIN_SHRINK = 0.3f
    }
}
