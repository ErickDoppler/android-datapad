package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.location.Location
import com.example.datapad.nav.DistanceUnit
import com.example.datapad.nav.Nav
import com.example.datapad.nav.Units
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private fun f(fmt: String, vararg a: Any) = String.format(Locale.US, fmt, *a)

/** Draws a needle and tick dial helper shared by the round instruments. */
private fun tick(c: Canvas, cx: Float, cy: Float, deg: Float, r0: Float, r1: Float, p: Paint) {
    val a = Math.toRadians(deg.toDouble())
    c.drawLine(cx + (sin(a) * r0).toFloat(), cy - (cos(a) * r0).toFloat(), cx + (sin(a) * r1).toFloat(), cy - (cos(a) * r1).toFloat(), p)
}

private fun sunny(p: Paint, alpha: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = p.color; style = Paint.Style.FILL; this.alpha = alpha
}

private fun stroked(p: Paint, w: Float) = Paint(p).apply { style = Paint.Style.STROKE; strokeWidth = w; strokeCap = Paint.Cap.ROUND }

// ====================================================================== HORIZON

/**
 * Artificial horizon: pitch and roll from gravity, in the vehicle's frame (see SET MOUNT).
 * CLASSIC is the round gauge; MODERN fills the area, the way a glass cockpit does. Gravity
 * reads wrong while accelerating: in a turn or a bump the horizon leans with the push.
 */
class HorizonTool(ctx: ToolContext) : NavTool(ctx, "HORIZON") {
    private val modern get() = cfg.optInt("style", 0) == 1
    private val u = FloatArray(3)
    override val rows = 6f

    override fun toolItems() = listOf("style" to (if (modern) "STYLE: MODERN > CLASSIC" else "STYLE: CLASSIC > MODERN"))
    override fun onItem(id: String): Boolean { if (id == "style") save("style", if (modern) 0 else 1); return false }
    override fun problem() = if (!haveAccel && lacks(Sensor.TYPE_ACCELEROMETER)) "NO SENSOR" else null

    override fun body(c: Canvas, b: RectF, s: ToolStyle) {
        if (!haveAccel) return
        up(u)
        val (heel, trim) = Nav.heelTrim(u[0], u[1], u[2]) ?: return
        val cx = b.centerX(); val cy = b.centerY()
        val classic = !modern
        val rad = min(b.width(), b.height()) / 2f
        val span = if (classic) rad * 2f else b.height()
        val ppd = span / 60f // pixels per degree of pitch: 30 degrees either way
        val lw = max(2f, s.text.textSize * 0.1f)
        val sky = sunny(s.fill, 45); val ground = sunny(s.fill, 120)
        val ln = stroked(s.fill, lw)
        c.save()
        if (classic) { val p = Path(); p.addCircle(cx, cy, rad, Path.Direction.CW); c.clipPath(p) } else c.clipRect(b)
        c.translate(cx, cy)
        c.rotate(-heel)
        val big = max(b.width(), b.height()) * 2f
        val hy = trim * ppd // nose up: the horizon drops
        c.drawRect(-big, -big, big, hy, sky)
        c.drawRect(-big, hy, big, big, ground)
        c.drawLine(-big, hy, big, hy, ln)
        var d = -60
        while (d <= 60) {
            if (d != 0) {
                val y = hy - d * ppd
                val half = if (d % 10 == 0) span * 0.18f else span * 0.09f
                c.drawLine(-half, y, half, y, s.line)
                if (d % 10 == 0 && (modern || abs(d) <= 30)) {
                    val t = abs(d).toString()
                    c.drawText(t, half + lw * 2, y - (s.dim.ascent() + s.dim.descent()) / 2, s.dim)
                    c.drawText(t, -half - lw * 2 - s.dim.measureText(t), y - (s.dim.ascent() + s.dim.descent()) / 2, s.dim)
                }
            }
            d += 5
        }
        // The roll scale turns with the world.
        val rr = (if (classic) rad else min(b.width(), b.height()) / 2f) * 0.94f
        for (a in intArrayOf(-60, -45, -30, -20, -10, 0, 10, 20, 30, 45, 60)) {
            tick(c, 0f, 0f, a.toFloat(), rr * (if (a % 30 == 0) 0.88f else 0.93f), rr, s.line)
        }
        c.restore()
        // Fixed: the aircraft, and the index at the top.
        c.save()
        c.translate(cx, cy)
        val w = span * 0.22f
        c.drawLine(-w, 0f, -w * 0.35f, 0f, ln); c.drawLine(w * 0.35f, 0f, w, 0f, ln)
        c.drawLine(-w * 0.35f, 0f, -w * 0.35f, lw * 2.5f, ln); c.drawLine(w * 0.35f, 0f, w * 0.35f, lw * 2.5f, ln)
        c.drawCircle(0f, 0f, lw, s.fill)
        val top = (if (classic) rad else min(b.width(), b.height()) / 2f) * 0.94f
        val tri = Path().apply { moveTo(0f, -top + lw); lineTo(-lw * 2f, -top + lw * 4.5f); lineTo(lw * 2f, -top + lw * 4.5f); close() }
        c.drawPath(tri, s.fill)
        c.restore()
        if (classic) c.drawCircle(cx, cy, rad, ln)
        if (modern) {
            left(c, f("ROLL %+.0f°", heel), b.left, b.bottom - s.text.descent(), b.width() * 0.48f, s.text)
            right(c, f("PITCH %+.0f°", trim), b.right, b.bottom - s.text.descent(), b.width() * 0.48f, s.text)
        }
        ctx.publish("roll", Math.round(heel * 10f) / 10f)
        ctx.publish("pitch", Math.round(trim * 10f) / 10f)
    }
}

// ====================================================================== SPEEDOMETER

/** GPS speed (not wheel or log speed) with track and top speed. KT, KM/H, MPH or M/S from the menu. */
class SpeedoTool(ctx: ToolContext) : NavTool(ctx, "SPEED") {
    override val wantAccel = false
    override val wantGps = true
    override val redrawMs = 250L
    override val rows = 9f
    override fun usesMount() = false
    private var maxMs = 0f
    private val unit get() = Units.speed

    override fun onFix(l: Location) { if (l.hasSpeed() && l.speed > maxMs) maxMs = l.speed }
    override fun problem() = gpsProblem()
    override fun toolItems() = listOf("unit" to Units.speedItem(), "reset" to "RESET TOP SPEED")
    override fun onItem(id: String): Boolean {
        if (id == "unit") { Units.setSpeed(unit.next()); ctx.redraw(0) } else if (id == "reset") { maxMs = 0f; ctx.redraw(0) }
        return false
    }

    override fun body(c: Canvas, b: RectF, s: ToolStyle) {
        val v = speedMs()
        val u = unit
        val cx = b.centerX()
        if (v.isNaN()) {
            left(c, if (loc == null) "SEARCHING FOR A FIX" else "NO CURRENT FIX", b.left, b.top - s.text.ascent(), b.width(), s.text)
            return
        }
        val shown = v * u.perMs
        val scale = Nav.niceScale(max(shown, maxMs * u.perMs) * 1.05f)
        val rad = min(b.width() * 0.5f, (b.height() - s.text.textSize * 1.8f) / 1.85f) * 0.95f
        val cy = b.top + rad + s.text.textSize * 0.2f
        val lw = max(2f, s.text.textSize * 0.12f)
        val arc = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
        c.drawArc(arc, 135f, 270f, false, s.line)
        for (i in 0..10) tick(c, cx, cy, -135f + 27f * i, rad * (if (i % 5 == 0) 0.85f else 0.92f), rad, s.line)
        val a = -135f + 270f * (shown / scale).coerceIn(0f, 1f)
        tick(c, cx, cy, a, rad * 0.2f, rad * 0.9f, stroked(s.needle, lw))
        c.drawCircle(cx, cy, lw * 1.6f, s.fill)
        left(c, "0", cx - rad * 0.8f, cy + rad * 0.85f, rad * 0.4f, s.dim)
        right(c, f("%.0f", scale), cx + rad * 0.8f, cy + rad * 0.85f, rad * 0.5f, s.dim)
        val y = cy + rad * 0.5f
        fit(c, f(if (shown < 100f) "%.1f" else "%.0f", shown), cx, y, rad * 1.2f, s.big, min(rad * 0.4f, s.big.textSize))
        fit(c, u.label, cx, y + s.text.textSize * 1.1f, rad, s.dim, s.text.textSize)
        val t = trackDeg()
        val line = (if (t.isNaN()) "TRK ---" else f("TRK %03.0f %s", t, Heading.cardinal(t))) + f("   TOP %.1f", maxMs * u.perMs)
        left(c, line, b.left, b.bottom - s.text.descent(), b.width(), s.text)
        ctx.publish("speed", Math.round(shown * 10f) / 10f)
    }
}

// ====================================================================== ALTIMETER

/**
 * Pressure altitude from the barometer against a QNH you set, beside the GPS height. Set QNH from
 * the airfield or the weather report, or put QNH = GPS to calibrate on a known height. GPS height
 * is WGS84, which differs from sea level by up to 100 m.
 */
class AltimeterTool(ctx: ToolContext) : NavTool(ctx, "ALTIMETER") {
    override val wantAccel = false
    override val wantGps = true
    override val wantBaro = true
    override val rows = 11f
    override fun usesMount() = false
    private val feet get() = Units.distance != DistanceUnit.METRIC
    private val qnh get() = cfg.optDouble("qnh", 1013.25).toFloat()

    override fun problem() = if (lacks(Sensor.TYPE_PRESSURE) && gpsProblem() != null) "NO BAROMETER AND ${gpsProblem()}" else null
    override fun toolItems() = listOf(
        "unit" to Units.distanceItem(),
        "up" to "QNH +1", "down" to "QNH -1", "gps" to "QNH FROM GPS HEIGHT",
    )

    override fun onItem(id: String): Boolean {
        when (id) {
            "unit" -> { Units.setDistance(Units.distance.next()); ctx.redraw(0) }
            "up" -> save("qnh", (qnh + 1f).coerceAtMost(1100f).toDouble())
            "down" -> save("qnh", (qnh - 1f).coerceAtLeast(900f).toDouble())
            "gps" -> {
                val l = loc
                if (!hpa.isNaN() && l != null && l.hasAltitude() && ageMs(l) < STALE_MS) save("qnh", Nav.qnhFor(hpa, l.altitude.toFloat()).toDouble())
                else say("NEEDS BAROMETER AND A GPS FIX")
            }
        }
        return true
    }

    override fun body(c: Canvas, b: RectF, s: ToolStyle) {
        val k = if (feet) Nav.M_TO_FT else 1f
        val unit = if (feet) "FT" else "M"
        val baro = if (hpa.isNaN()) Float.NaN else Nav.pressureAltitude(hpa, qnh) * k
        val l = loc
        val gpsAlt = if (l != null && l.hasAltitude() && ageMs(l) < STALE_MS) l.altitude.toFloat() * k else Float.NaN
        val cx = b.centerX()
        val rad = min(b.width() * 0.5f, (b.height() - s.text.textSize * 1.8f) / 2f) * 0.95f
        val cy = b.top + rad + s.text.textSize * 0.2f
        val lw = max(2f, s.text.textSize * 0.12f)
        c.drawCircle(cx, cy, rad, s.line)
        for (i in 0 until 10) {
            tick(c, cx, cy, i * 36f, rad * 0.85f, rad, s.line)
            val a = Math.toRadians(i * 36.0)
            val t = i.toString()
            fit(c, t, cx + (sin(a) * rad * 0.7f).toFloat(), cy - (cos(a) * rad * 0.7f).toFloat() - (s.dim.ascent() + s.dim.descent()) / 2, rad * 0.2f, s.dim, s.dim.textSize)
        }
        val main = if (!baro.isNaN()) baro else gpsAlt
        if (!main.isNaN()) {
            val per = if (feet) 1000f else 300f // one turn of the hand
            val a = ((main % per) + per) % per / per * 360f
            tick(c, cx, cy, a, 0f, rad * 0.75f, stroked(s.needle, lw))
        }
        val y = cy + rad * 0.3f
        fit(c, if (main.isNaN()) "---" else f("%.0f", main), cx, y, rad * 0.9f, s.big, min(rad * 0.3f, s.big.textSize))
        fit(c, unit + (if (baro.isNaN()) " GPS" else " BARO"), cx, y + s.text.textSize * 1.1f, rad * 0.5f, s.dim, s.dim.textSize)
        val line = f("QNH %.1f", qnh) + (if (!baro.isNaN() && !gpsAlt.isNaN()) f("  GPS %.0f", gpsAlt) else "")
        left(c, line, b.left, b.bottom - s.text.descent(), b.width(), s.text)
        if (!main.isNaN()) ctx.publish("alt", main.roundToInt())
    }
}

// ====================================================================== VERTICAL SPEED

/** Climb and descent from the barometer (or GPS height without one), as the slope over the last few seconds. */
class VsiTool(ctx: ToolContext) : NavTool(ctx, "VERTICAL SPEED") {
    override val wantAccel = false
    override val wantGps = true
    override val wantBaro = true
    override val rows = 6f
    override fun usesMount() = false
    private val t = DoubleArray(N)
    private val a = DoubleArray(N)
    private var n = 0
    private var lastAt = 0.0
    @Volatile private var vs = Float.NaN
    @Volatile private var fromGps = false
    private val fpm get() = !Units.distance.metricVertical

    private fun sample(altM: Double, fromGpsHeight: Boolean) {
        val now = System.nanoTime() / 1e9
        if (now - lastAt < MIN_GAP) return
        lastAt = now
        fromGps = fromGpsHeight
        if (n == N) { System.arraycopy(t, 1, t, 0, N - 1); System.arraycopy(a, 1, a, 0, N - 1); n-- }
        t[n] = now; a[n] = altM; n++
        var first = 0
        while (first < n && now - t[first] > WINDOW) first++
        if (first > 0) { System.arraycopy(t, first, t, 0, n - first); System.arraycopy(a, first, a, 0, n - first); n -= first }
        vs = Nav.slope(t, a, n)
    }

    override fun onBaro() = sample(Nav.pressureAltitude(hpa, 1013.25f).toDouble(), false)
    override fun onFix(l: Location) { if (lacks(Sensor.TYPE_PRESSURE) && l.hasAltitude()) sample(l.altitude, true) }
    override fun problem() = if (lacks(Sensor.TYPE_PRESSURE)) gpsProblem() else null
    override fun toolItems() = listOf("unit" to Units.distanceItem())
    override fun onItem(id: String): Boolean { if (id == "unit") { Units.setDistance(Units.distance.next()); ctx.redraw(0) }; return false }

    override fun body(c: Canvas, b: RectF, s: ToolStyle) {
        val v = vs
        if (v.isNaN() || n < 3) { left(c, "MEASURING...", b.left, b.top - s.text.ascent(), b.width(), s.text); return }
        val shown = if (fpm) v * Nav.M_TO_FT * 60f else v
        val full = if (fpm) 2000f else 10f
        val barW = s.text.textSize * 2f
        val bar = RectF(b.right - barW, b.top + s.dim.textSize * 0.6f, b.right, b.bottom - s.dim.textSize * 0.6f)
        val mid = bar.centerY()
        c.drawRect(bar, s.line)
        val h = (shown / full).coerceIn(-1f, 1f) * bar.height() / 2f
        c.drawRect(bar.left, min(mid, mid - h), bar.right, max(mid, mid - h), sunny(s.fill, 160))
        c.drawLine(bar.left - 6f, mid, bar.right, mid, stroked(s.needle, 3f))
        val scaleW = s.dim.measureText("+1000")
        for (i in -2..2) right(c, if (i == 0) "0" else f("%+.0f", full / 2f * i), bar.left - 6f, mid - i * bar.height() / 4f - (s.dim.ascent() + s.dim.descent()) / 2f, scaleW, s.dim)
        val w = bar.left - scaleW - b.left - 12f
        val cx = b.left + w / 2f
        val y = b.centerY()
        fit(c, f(if (fpm) "%+.0f" else "%+.1f", shown), cx, y, w, s.big, min(b.height() * 0.4f, s.big.textSize))
        fit(c, (if (fpm) "FT/MIN " else "M/S ") + (if (shown > 0.05f * full) "CLIMB" else if (shown < -0.05f * full) "DESCENT" else "LEVEL"), cx, y + s.text.textSize * 1.4f, w, s.text, s.text.textSize)
        fit(c, if (fromGps) "FROM GPS HEIGHT" else "FROM BAROMETER", cx, b.bottom - s.dim.descent(), w, s.dim, s.dim.textSize)
        ctx.publish("vs", Math.round(shown * 10f) / 10f)
    }

    private companion object {
        const val N = 64
        const val WINDOW = 8.0
        const val MIN_GAP = 0.25
    }
}

// ====================================================================== DRIFT

/**
 * Where the vehicle points against where it goes: the angle between heading (rotation sensor, with the
 * mount's forward axis, corrected to true north when GPS knows where it is) and the GPS track. On a
 * boat that is leeway plus set; in the air, the crab angle. Needs motion: under 1.5 m/s the track is noise.
 */
class DriftTool(ctx: ToolContext) : NavTool(ctx, "DRIFT") {
    override val wantGps = true
    override val wantRotation = true
    override val rows = 9f
    private val fwd = FloatArray(3)

    override fun problem() = when {
        lacks(Sensor.TYPE_ROTATION_VECTOR) -> "NO ROTATION SENSOR"
        else -> gpsProblem()
    }

    override fun body(c: Canvas, b: RectF, s: ToolStyle) {
        val v = speedMs(); val trk = trackDeg()
        val fw = if (haveRot && haveAccel) forward(fwd) else null
        if (fw == null) { left(c, if (haveRot) "HOLD FLAT OR UPRIGHT, OR SET MOUNT" else "WAITING FOR SENSORS", b.left, b.top - s.text.ascent(), b.width(), s.text); return }
        var hdg = Nav.heading(rm, fw[0], fw[1], fw[2])
        val l = loc
        var ref = "MAG"
        if (l != null) {
            hdg = Nav.wrap360(hdg + GeomagneticField(l.latitude.toFloat(), l.longitude.toFloat(), l.altitude.toFloat(), System.currentTimeMillis()).declination)
            ref = "TRUE"
        }
        val moving = !v.isNaN() && v > 1.5f && !trk.isNaN()
        val drift = if (moving) Nav.diff(trk, hdg) else Float.NaN
        val rad = min(b.width() * 0.5f, (b.height() - s.text.textSize * 3.4f) / 2f) * 0.95f
        val cx = b.centerX(); val cy = b.top + rad + s.text.textSize * 0.2f
        val lw = max(2f, s.text.textSize * 0.12f)
        c.drawCircle(cx, cy, rad, s.line)
        for (a in -90..90 step 15) tick(c, cx, cy, a.toFloat(), rad * 0.9f, rad, s.line) // the heading is always up
        tick(c, cx, cy, 0f, 0f, rad * 0.85f, s.line)
        if (moving) tick(c, cx, cy, drift, 0f, rad * 0.8f, stroked(s.needle, lw))
        c.drawCircle(cx, cy, lw * 1.5f, s.fill)
        val head = f("HDG %03.0f %s", hdg, ref) + (if (trk.isNaN()) "" else f("  TRK %03.0f", trk))
        left(c, head, b.left, b.bottom - s.text.textSize * 1.3f, b.width(), s.text)
        val d = if (moving) f("DRIFT %.0f° %s", abs(drift), if (drift > 0) "STBD" else "PORT") else f("DRIFT - NEEDS MOTION OVER %.1f %s", 1.5f * Units.speed.perMs, Units.speed.label)
        left(c, d, b.left, b.bottom - s.text.descent(), b.width(), s.text)
        if (moving) ctx.publish("drift", Math.round(drift))
    }
}

// ====================================================================== CLINOMETER

/** Marine heel and trim (list and pitch), with the worst of each since reset. */
class HeelTool(ctx: ToolContext) : NavTool(ctx, "HEEL AND TRIM") {
    override val rows = 11f
    private val u = FloatArray(3)
    private var maxPort = 0f
    private var maxStbd = 0f

    override fun onAccel() {
        up(u)
        val (h, _) = Nav.heelTrim(u[0], u[1], u[2]) ?: return
        if (h > maxStbd) maxStbd = h
        if (-h > maxPort) maxPort = -h
    }

    override fun toolItems() = listOf("reset" to "RESET MAX")
    override fun onItem(id: String): Boolean { maxPort = 0f; maxStbd = 0f; ctx.redraw(0); return false }
    override fun problem() = if (!haveAccel && lacks(Sensor.TYPE_ACCELEROMETER)) "NO SENSOR" else null

    override fun body(c: Canvas, b: RectF, s: ToolStyle) {
        if (!haveAccel) return
        up(u)
        val (heel, trim) = Nav.heelTrim(u[0], u[1], u[2]) ?: return
        val rad = min(b.width() * 0.45f, (b.height() - s.text.textSize * 5f) / 1.55f)
        val cx = b.centerX(); val cy = b.top + rad
        val lw = max(2f, s.text.textSize * 0.12f)
        // An arc from -50 to +50 degrees about the top, ticks every 10, pointer for the heel.
        val box = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
        c.drawArc(box, -140f, 100f, false, s.line)
        for (a in -50..50 step 10) tick(c, cx, cy, a.toFloat(), rad * (if (a % 30 == 0) 0.88f else 0.93f), rad, s.line)
        tick(c, cx, cy, heel.coerceIn(-55f, 55f), rad * 0.55f, rad * 0.97f, stroked(s.needle, lw))
        // The hull, seen from astern, heeling with the boat.
        c.save()
        c.rotate(heel, cx, cy)
        val hw = rad * 0.45f
        val hull = Path().apply {
            moveTo(cx - hw, cy - rad * 0.12f); lineTo(cx + hw, cy - rad * 0.12f)
            lineTo(cx + hw * 0.55f, cy + rad * 0.12f); lineTo(cx - hw * 0.55f, cy + rad * 0.12f); close()
        }
        c.drawPath(hull, s.line)
        c.drawLine(cx, cy - rad * 0.12f, cx, cy - rad * 0.5f, s.line)
        c.restore()
        left(c, "PORT", cx - rad, cy - rad * 0.55f, rad * 0.5f, s.dim)
        right(c, "STBD", cx + rad, cy - rad * 0.55f, rad * 0.5f, s.dim)
        val y = cy + rad * 0.12f + s.text.textSize + rad * 0.4f
        fit(c, f("%.0f° %s", abs(heel), if (abs(heel) < 0.5f) "" else if (heel > 0) "STBD" else "PORT"), cx, y, b.width(), s.big, min(rad * 0.4f, s.big.textSize))
        left(c, f("TRIM %.0f° %s", abs(trim), if (abs(trim) < 0.5f) "" else if (trim > 0) "BOW UP" else "BOW DOWN"), b.left, b.bottom - s.text.textSize * 1.3f, b.width(), s.text)
        left(c, f("MAX PORT %.0f°  STBD %.0f°", maxPort, maxStbd), b.left, b.bottom - s.text.descent(), b.width(), s.text)
        ctx.publish("heel", Math.round(heel * 10f) / 10f)
        ctx.publish("trim", Math.round(trim * 10f) / 10f)
    }
}

// ====================================================================== TURN

/**
 * Rate of turn from the gyroscope about the vertical (so it holds in a banked boat or aeroplane),
 * with the slip ball: a turn coordinator. A standard-rate turn is 3 degrees a second, a full
 * circle in 2 minutes. Marine rate of turn is the same number, in degrees per minute.
 */
class TurnTool(ctx: ToolContext) : NavTool(ctx, "TURN RATE") {
    override val wantGyro = true
    override val rows = 14f
    private val u = FloatArray(3)
    private val damper = com.example.datapad.nav.ValueDamper(1.0f)
    @Volatile private var rateDps = 0f // damped rate about the vertical, deg/s, turn right positive

    override fun problem() = if (lacks(Sensor.TYPE_GYROSCOPE)) "NO GYROSCOPE" else null

    // A gyroscope at rest reads a little on every axis, and more on some than others (an upright phone
    // can show -1.5 deg/s about its long axis). The bias per axis is learned whenever the device is still.
    private val bias = FloatArray(3)
    private val rawSlow = FloatArray(3) // the reading over about a second, to tell still from moving
    private var lastGyroNs = 0L
    private var lastDx = 0f
    private var lastDy = 0f
    private var lastDz = 0f
    private var biasKnown = false

    private fun zeroNow() {
        for (i in 0..2) bias[i] = rawSlow[i]
        biasKnown = true
    }

    override fun onRecalibrate() { zeroNow(); say("RATE ZEROED - KEEP STILL") }

    override fun toolItems() = listOf("zero" to "ZERO RATE (HOLD STILL)")
    override fun onItem(id: String): Boolean { if (id == "zero") { zeroNow(); say("RATE ZEROED - KEEP STILL") }; return false }

    /** Every gyro sample, on the sensor thread: the rate about gravity, damped over a second. */
    override fun onGyro(tsNs: Long) {
        if (!haveAccel) return
        val g = hypot2(hypot2(dx, dy), dz)
        if (g < 1f) return
        val dt = if (lastGyroNs == 0L) 0f else ((tsNs - lastGyroNs) / 1e9f).coerceIn(0f, 0.5f)
        lastGyroNs = tsNs
        val raw = floatArrayOf(gyroX, gyroY, gyroZ)
        val a1 = if (dt == 0f) 1f else (dt / 1f).coerceIn(0f, 1f)
        for (i in 0..2) rawSlow[i] += (raw[i] - rawSlow[i]) * a1
        val still = abs(dx - lastDx) + abs(dy - lastDy) + abs(dz - lastDz) < 0.03f &&
            abs(rawSlow[0] - raw[0]) + abs(rawSlow[1] - raw[1]) + abs(rawSlow[2] - raw[2]) < 0.02f
        lastDx = dx; lastDy = dy; lastDz = dz
        if (!biasKnown && still) { zeroNow() } // the first still moment sets it at once
        else if (still && hypot2(hypot2(rawSlow[0] - bias[0], rawSlow[1] - bias[1]), rawSlow[2] - bias[2]) < 0.07f) {
            val a = (dt / 10f).coerceIn(0f, 1f) // then it follows drift over about ten seconds
            for (i in 0..2) bias[i] += (rawSlow[i] - bias[i]) * a
        }
        val wUp = ((gyroX - bias[0]) * dx + (gyroY - bias[1]) * dy + (gyroZ - bias[2]) * dz) / g // counter-clockwise from above is positive
        rateDps = damper.filter(Math.toDegrees((-wUp).toDouble()).toFloat(), tsNs)
    }

    override fun body(c: Canvas, b: RectF, s: ToolStyle) {
        if (!haveGyro || !haveAccel) return
        // Gyro bias and hand tremor sit below half a degree a second: that is not turning.
        val dps = if (abs(rateDps) < 0.5f) 0f else rateDps
        val rate = Math.round(dps * 6f) * 10f // deg/min in steps of ten: no jitter in the last digit
        up(u)
        val slip = if (u[2] > 1f) (u[0] / u[2]).coerceIn(-0.5f, 0.5f) else 0f // lateral / vertical, rough ball position
        val cx = b.centerX()
        val w = b.width()
        val lw = max(2f, s.text.textSize * 0.12f)
        val rad = min(w * 0.5f, b.height() * 0.6f) * 0.9f
        val cy = b.top + rad
        c.drawArc(RectF(cx - rad, cy - rad, cx + rad, cy + rad), -150f, 120f, false, s.line)
        // 3 deg/s (180 deg/min) is the standard-rate mark, at 20 degrees of needle either side.
        for (a in intArrayOf(-40, -20, 0, 20, 40)) tick(c, cx, cy, a.toFloat(), rad * 0.86f, rad, s.line)
        val needle = (rate / 180f * 20f).coerceIn(-45f, 45f)
        tick(c, cx, cy, needle, 0f, rad * 0.95f, stroked(s.needle, lw))
        c.drawCircle(cx, cy, lw * 1.6f, s.fill)
        left(c, "L", cx - rad * 0.9f, cy - rad * 0.1f, rad * 0.3f, s.dim)
        right(c, "R", cx + rad * 0.9f, cy - rad * 0.1f, rad * 0.3f, s.dim)
        // The ball, in its tube.
        val ty = cy + s.text.textSize * 1.6f
        val tw = rad * 1.2f
        c.drawRoundRect(RectF(cx - tw / 2, ty - s.text.textSize * 0.7f, cx + tw / 2, ty + s.text.textSize * 0.7f), 12f, 12f, s.line)
        c.drawCircle(cx + slip * 2f * tw / 2 * 0.8f, ty, s.text.textSize * 0.5f, s.fill)
        c.drawLine(cx, ty - s.text.textSize * 0.7f, cx, ty + s.text.textSize * 0.7f, s.line)
        val circle = Nav.secondsPerCircle(rate)
        fit(c, f("%+d°/MIN", rate.toInt()), cx, ty + s.text.textSize * 3f, w, s.big, min(rad * 0.4f, s.big.textSize))
        left(c, if (circle.isNaN()) "NOT TURNING" else f("%s TURN, CIRCLE IN %d:%02d", if (rate > 0) "RIGHT" else "LEFT", (circle / 60).toInt(), (circle % 60).toInt()), b.left, b.bottom - s.text.descent(), b.width(), s.text)
        ctx.publish("rot", Math.round(rate))
    }
}

// ====================================================================== TRIP

/** Distance, moving time and speeds from GPS fixes: a trip computer for a road, a flight or a passage. Kept while the tool runs. */
class TripTool(ctx: ToolContext) : NavTool(ctx, "TRIP") {

    override fun keepsRunningInPanel() = true // the trip is a log
    override val wantAccel = false
    override val wantGps = true
    override val redrawMs = 500L
    override val rows = 9f
    override fun usesMount() = false
    private val unit get() = Units.speed
    private var meters = 0.0
    private var movingMs = 0L
    private var startMs = 0L
    private var maxMs = 0f
    private var prev: Location? = null

    override fun onFix(l: Location) {
        if (l.hasAccuracy() && l.accuracy > 30f) return // a poor fix would add a metre-by-metre random walk
        if (startMs == 0L) startMs = System.currentTimeMillis()
        val p = prev
        if (p != null) {
            val dt = (l.elapsedRealtimeNanos - p.elapsedRealtimeNanos) / 1_000_000L
            val d = Nav.distance(p.latitude, p.longitude, l.latitude, l.longitude)
            val sp = if (l.hasSpeed()) l.speed else if (dt > 0) (d / (dt / 1000.0)).toFloat() else 0f
            // Over 400 m/s between fixes is a jump in the receiver, not travel.
            if (sp > 0.5f && dt in 1..10_000 && d / (dt / 1000.0) < 400.0) { meters += d; movingMs += dt }
            if (sp > maxMs) maxMs = sp
        }
        prev = l
    }

    override fun problem() = gpsProblem()
    override fun toolItems() = listOf("unit" to Units.speedItem(), "dist" to Units.distanceItem(), "reset" to "RESET TRIP")
    override fun onItem(id: String): Boolean {
        if (id == "unit") { Units.setSpeed(unit.next()); ctx.redraw(0) }
        else if (id == "dist") { Units.setDistance(Units.distance.next()); ctx.redraw(0) }
        else { meters = 0.0; movingMs = 0; startMs = 0; maxMs = 0f; prev = null; ctx.redraw(0) }
        return false
    }

    override fun body(c: Canvas, b: RectF, s: ToolStyle) {
        val u = unit
        val perHr = u.perMs
        val dist = Units.distance.long(meters)
        val distU = Units.distance.longLabel
        val cx = b.centerX()
        fit(c, f(if (dist < 100) "%.2f" else "%.0f", dist), cx, b.top - s.big.ascent(), b.width(), s.big, min(b.height() * 0.35f, s.big.textSize))
        fit(c, distU, cx, b.top - s.big.ascent() + s.text.textSize * 1.3f, b.width(), s.dim, s.dim.textSize)
        var y = b.top - s.big.ascent() + s.text.textSize * 3.2f
        val mv = movingMs / 1000
        val el = if (startMs == 0L) 0L else (System.currentTimeMillis() - startMs) / 1000
        val avg = if (movingMs > 0) (meters / (movingMs / 1000.0)).toFloat() * perHr else 0f
        for (line in listOf(
            f("MOVING %d:%02d:%02d", mv / 3600, mv / 60 % 60, mv % 60),
            f("ELAPSED %d:%02d:%02d", el / 3600, el / 60 % 60, el % 60),
            f("AVG %.1f  MAX %.1f %s", avg, maxMs * perHr, u.label),
        )) {
            if (y > b.bottom) break
            left(c, line, b.left, y, b.width(), s.text)
            y += s.text.textSize * 1.35f
        }
        ctx.publish("trip", Math.round(dist * 100) / 100.0)
    }
}
