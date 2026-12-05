package com.example.datapad.tools

import android.Manifest
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import com.example.datapad.gauge.GaugeTool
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
    override val unit = "KM/H"
    override val sampleMs = 1_000L
    override val graphMin = 0f
    override val graphMinRange = 10f
    override val graphDecimals = 0

    private val gps = ctx.sensors.gps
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
        if (gps.present && !gps.permitted) listOf("allow" to "ALLOW LOCATION") else emptyList()

    override fun onExtraMenu(id: String): Boolean {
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
        ctx.publish("lat", l.latitude)
        ctx.publish("lon", l.longitude)
        if (l.hasAltitude()) ctx.publish("altM", l.altitude)
        if (!kmh.isNaN()) ctx.publish("speedKmh", kmh)
        if (l.hasAccuracy()) ctx.publish("accM", l.accuracy)
        val lines = arrayListOf(
            lat(l.latitude), lon(l.longitude),
            buildString {
                append(if (l.hasAltitude()) String.format(Locale.US, "ALT %.0f m", l.altitude) else "ALT --")
                if (l.hasAccuracy()) append(String.format(Locale.US, "  ±%.0f m", l.accuracy))
            },
            satLine,
        )
        report(kmh, if (kmh.isNaN()) "--" else String.format(Locale.US, "%.1f", kmh), lines)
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

    override fun onDestroy() {
        super.onDestroy()
        lease?.close()
        lease = null
    }

    private companion object {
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
