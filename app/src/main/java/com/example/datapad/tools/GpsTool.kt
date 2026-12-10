package com.example.datapad.tools

import android.Manifest
import com.example.datapad.nav.Units
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import com.example.datapad.gauge.GaugeTool
import com.example.datapad.gauge.GaugeView
import com.example.datapad.sensors.GpsFix
import com.example.datapad.sensors.Sat
import com.example.datapad.tool.Run
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * GPS: position, altitude, accuracy and satellites; the big number is speed
 * and the graph is speed over time. The icon is a sky plot — every satellite
 * the receiver hears, filled when it is used in the fix, north up.
 *
 * Realtime: the receiver runs continuously at 1 Hz while this is RUNNING, so it
 * takes every hold trigger by default. Without the location permission it
 * says so and offers ALLOW LOCATION in its menu.
 *
 * Publishes: lat, lon, altM, speedKmh, accM, satsUsed, satsSeen.
 */
class GpsTool(ctx: ToolContext) : GaugeTool(ctx) {

    override val title = "GPS"
    override val unit get() = Units.speed.label
    override val sampleMs = 1_000L
    override val graphMin = 0f
    override val graphMinRange = 10f
    override val graphDecimals = 0

    private val gps = ctx.sensors.gps

    override val views get() = GPS_VIEWS
    override val rawLabel get() = "NMEA"

    /** "WEEK 2400  TOW 345678" from the last fix, or null before one. */
    @Volatile
    private var gpsTime: String? = null
    private var lease: AutoCloseable? = null

    @Volatile
    private var sats: List<Sat> = emptyList()

    init {
        checkAvailable()
    }

    /** Shows why there is no GPS, or returns true when it can run. */
    private fun checkAvailable(): Boolean = when {
        !gps.present -> {
            showStatus("NO GPS")
            false
        }
        !gps.permitted -> {
            showStatus("NO PERMISSION", listOf("MENU: ALLOW LOCATION"))
            false
        }
        else -> true
    }

    override fun onRun(run: Boolean) {
        if (run) {
            if (lease == null && checkAvailable()) {
                showStatus("SEARCHING")
                lease = gps.acquire(1_000_000) { take(it) }
            }
        } else {
            lease?.close()
            lease = null
        }
    }

    override fun onPermissionsChanged() {
        if (lease != null && !gps.permitted) {
            lease?.close()
            lease = null
        }
        if (lease == null && checkAvailable()) {
            if (state.run == Run.RUNNING) onRun(true)
            else if (status == "NO PERMISSION") showStatus("WAITING")
        }
    }

    override fun extraMenuItems() =
        listOf("unit" to Units.speedItem(), "dist" to Units.distanceItem()) +
            (if (gps.present && !gps.permitted) listOf("allow" to "ALLOW LOCATION") else emptyList())

    override fun onExtraMenu(id: String): Boolean {
        if (id == "unit") { Units.setSpeed(Units.speed.next()); return true }
        if (id == "dist") { Units.setDistance(Units.distance.next()); return true }
        if (id == "allow" && !ctx.askPermissions(
                Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
            )
        ) {
            showStatus("NO PERMISSION", listOf("OPEN THE DESKTOP TO ALLOW"))
        }
        return false
    }

    /** Sensor thread. */
    private fun take(f: GpsFix) {
        sats = f.sats
        val used = f.sats.count { it.used }
        val satLine = String.format(Locale.US, "SATS %d/%d", used, f.sats.size)
        ctx.publish("satsUsed", used)
        ctx.publish("satsSeen", f.sats.size)
        if (!f.enabled) {
            showStatus("LOCATION OFF", listOf("TURN ON LOCATION"))
            return
        }
        val l = f.location
        val ageS = if (l == null) Long.MAX_VALUE
        else (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000_000L
        if (l == null || ageS > STALE_S) {
            val lines = arrayListOf(satLine)
            if (l != null) {
                lines += "LAST " + coords(l.latitude, l.longitude)
                lines += "  ${age(ageS)} AGO"
            }
            showStatus("SEARCHING", lines)
            return
        }
        val kmh = if (l.hasSpeed()) l.speed * 3.6f else Float.NaN
        val shown = if (l.hasSpeed()) l.speed * Units.speed.perMs else Float.NaN
        val (week, tow) = gpsWeekTow(l.time)
        gpsTime = String.format(Locale.US, "WEEK %d  TOW %d", week, tow)
        ctx.publish("gpsWeek", week)
        ctx.publish("tow", tow)
        ctx.publish("lat", l.latitude)
        ctx.publish("lon", l.longitude)
        if (l.hasAltitude()) ctx.publish("altM", l.altitude)
        if (!kmh.isNaN()) ctx.publish("speedKmh", kmh)
        if (l.hasAccuracy()) ctx.publish("accM", l.accuracy)
        val lines = arrayListOf(
            lat(l.latitude), lon(l.longitude),
            buildString {
                val du = Units.distance
                append(if (l.hasAltitude()) String.format(Locale.US, "ALT %.0f %s", du.short(l.altitude), du.shortLabel.lowercase(Locale.US)) else "ALT --")
                if (l.hasAccuracy()) append(String.format(Locale.US, "  ±%.0f %s", du.short(l.accuracy.toDouble()), du.shortLabel.lowercase(Locale.US)))
            },
            satLine,
        )
        report(shown, if (shown.isNaN()) "--" else String.format(Locale.US, "%.1f", shown), lines)
    }

    override fun drawIcon(c: Canvas, box: RectF, s: ToolStyle, stroke: Paint) {
        // Sky plot: horizon, 45° ring, cross; satellites by azimuth / elevation.
        val cx = box.centerX()
        val cy = box.centerY()
        val rad = box.width() * 0.46f
        c.drawCircle(cx, cy, rad, stroke)
        c.drawCircle(cx, cy, rad / 2, s.line)
        c.drawLine(cx - rad, cy, cx + rad, cy, s.line)
        c.drawLine(cx, cy - rad, cx, cy + rad, s.line)
        c.drawText("N", cx - s.dim.measureText("N") / 2, cy - rad + s.dim.textSize, s.dim)
        val dot = stroke.strokeWidth * 2.2f
        for (sat in sats) {
            if (sat.elevation < 0f) continue
            val r = rad * (90f - sat.elevation.coerceAtMost(90f)) / 90f
            val a = Math.toRadians(sat.azimuth.toDouble())
            val x = cx + (r * sin(a)).toFloat()
            val y = cy - (r * cos(a)).toFloat()
            c.drawCircle(x, y, dot, if (sat.used) s.fill else stroke)
        }
    }

    override fun drawRaw(c: Canvas, r: RectF, s: ToolStyle) {
        // The receiver's own words, newest at the bottom, as many as fit.
        val pad = pad(s)
        val x = r.left + pad
        var y = r.top + pad - s.dim.ascent()
        c.drawText("GPS NMEA", x, y, s.dim)
        val t = gpsTime ?: "NO FIX - NO GPS TIME"
        val tw = s.dim.measureText(t)
        if (x + s.dim.measureText("GPS NMEA ") + tw <= r.right - pad) {
            c.drawText(t, r.right - pad - tw, y, s.dim)
        } else {
            // Too narrow for one line: the time goes under the title.
            y += s.dim.textSize * 1.2f
            c.drawText(t, x, y, s.dim)
        }
        val small = nmeaPaint(s)
        val lineH = small.textSize * 1.25f
        val top = y + s.dim.descent() + pad * 0.5f
        val lines = gps.nmeaLines()
        if (lines.isEmpty()) {
            c.drawText(if (lease == null) "GPS NOT RUNNING" else "NO SENTENCES YET", x, top - small.ascent(), s.text)
            return
        }
        val fit = ((r.bottom - pad - top) / lineH).toInt().coerceAtLeast(1)
        y = top - small.ascent()
        for (line in lines.takeLast(fit)) {
            c.drawText(line, x, y, small)
            y += lineH
        }
    }

    private var nmeaSrc: Paint? = null
    private var nmeaP = Paint()

    /** NMEA lines run to 82 characters: a smaller cut of the text paint. */
    private fun nmeaPaint(s: ToolStyle): Paint {
        if (nmeaSrc !== s.text) {
            nmeaSrc = s.text
            nmeaP = Paint(s.text).apply { textSize = s.text.textSize * 0.75f }
        }
        return nmeaP
    }

    override fun onDestroy() {
        super.onDestroy()
        lease?.close()
        lease = null
    }

    companion object {
        val GPS_VIEWS = listOf(GaugeView.TEXT, GaugeView.GRAPH, GaugeView.ICON, GaugeView.RAW)

        /** GPS time runs ahead of UTC by the leap seconds since 1980: 18 since 2017. */
        const val LEAP_S = 18L
        const val GPS_EPOCH_MS = 315_964_800_000L // 1980-01-06 00:00 UTC
        const val WEEK_S = 7 * 86_400L

        /** GPS week number and time of week (seconds) for a UTC instant. */
        fun gpsWeekTow(utcMs: Long): Pair<Int, Long> {
            val s = (utcMs - GPS_EPOCH_MS) / 1000 + LEAP_S
            return (s / WEEK_S).toInt() to s % WEEK_S
        }

        /** A fix older than this is not "where we are". */
        const val STALE_S = 10L

        fun lat(v: Double) = String.format(Locale.US, "%s %.5f°", if (v >= 0) "N" else "S", abs(v))
        fun lon(v: Double) = String.format(Locale.US, "%s %.5f°", if (v >= 0) "E" else "W", abs(v))
        fun coords(a: Double, b: Double) = String.format(Locale.US, "%.4f %.4f", a, b)

        fun age(s: Long) = when {
            s < 120 -> "${s}S"
            s < 7200 -> "${s / 60}M"
            s < 172_800 -> "${s / 3600}H"
            else -> "${s / 86_400}D"
        }
    }
}
