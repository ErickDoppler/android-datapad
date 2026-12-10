package com.example.datapad.nav

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/** Pure navigation arithmetic for the aviation and marine tools. Unit-tested on the JVM. */
object Nav {

    const val MS_TO_KT = 1.943844f
    const val MS_TO_KMH = 3.6f
    const val MS_TO_MPH = 2.236936f
    const val M_TO_FT = 3.28084f

    enum class SpeedUnit(val label: String, val perMs: Float) {
        KT("KT", MS_TO_KT), KMH("KM/H", MS_TO_KMH), MPH("MPH", MS_TO_MPH), MS("M/S", 1f);

        fun next() = values()[(ordinal + 1) % values().size]
    }

    /**
     * Heel and trim, in degrees, from the "up" direction in the vehicle's own axes
     * ([lat] to the right, [lon] forward, [vert] up; any unit). Heel is positive when
     * the right side is down; trim positive when the nose is up (the up vector then leans forward). Null with no gravity.
     */
    fun heelTrim(lat: Float, lon: Float, vert: Float): Pair<Float, Float>? {
        if (sqrt(lat * lat + lon * lon + vert * vert) < 1e-3f) return null
        val heel = Math.toDegrees(atan2((-lat).toDouble(), vert.toDouble())).toFloat()
        val trim = Math.toDegrees(atan2(lon.toDouble(), vert.toDouble())).toFloat()
        return heel to trim
    }

    /**
     * The up direction in vehicle axes when no mount has been captured, from gravity in
     * the screen frame (x right, y up, z out of the screen): lying flat the top edge is
     * forward; upright the back of the device is. Same convention as [com.example.datapad.sensors.Mount].
     */
    fun unmounted(gx: Float, gy: Float, gz: Float, out: FloatArray, held: Held = Held.AUTO): FloatArray {
        val flat = when (held) {
            Held.FLAT -> true
            Held.UPRIGHT -> false
            Held.AUTO -> abs(gz) > sqrt(gx * gx + gy * gy)
        }
        if (flat) {
            out[0] = gx; out[1] = gy; out[2] = gz
        } else {
            out[0] = gx; out[1] = -gz; out[2] = gy
        }
        return out
    }

    /**
     * Compass heading, 0..360 degrees from magnetic north, of the vehicle's forward axis
     * ([fx], [fy], [fz] in device axes) given the rotation matrix [r] (device to world,
     * east-north-up, row-major as SensorManager returns it).
     */
    fun heading(r: FloatArray, fx: Float, fy: Float, fz: Float): Float {
        val e = r[0] * fx + r[1] * fy + r[2] * fz
        val n = r[3] * fx + r[4] * fy + r[5] * fz
        return wrap360(Math.toDegrees(atan2(e.toDouble(), n.toDouble())).toFloat())
    }

    fun wrap360(d: Float): Float = ((d % 360f) + 360f) % 360f

    /** Signed difference [a] - [b], -180..180. */
    fun diff(a: Float, b: Float): Float {
        var d = (a - b) % 360f
        if (d > 180f) d -= 360f
        if (d < -180f) d += 360f
        return d
    }

    /**
     * Vertical speed in metres per second as the least-squares slope of [alt] (metres) over
     * [t] (seconds), the oldest [n] samples first. NaN with fewer than two samples or no spread in time.
     */
    fun slope(t: DoubleArray, alt: DoubleArray, n: Int): Float {
        if (n < 2) return Float.NaN
        var st = 0.0; var sa = 0.0
        for (i in 0 until n) { st += t[i]; sa += alt[i] }
        val mt = st / n; val ma = sa / n
        var num = 0.0; var den = 0.0
        for (i in 0 until n) { num += (t[i] - mt) * (alt[i] - ma); den += (t[i] - mt) * (t[i] - mt) }
        return if (den < 1e-9) Float.NaN else (num / den).toFloat()
    }

    /** Altitude in metres from pressure [hpa] given sea-level pressure [qnh] (international barometric formula). */
    fun pressureAltitude(hpa: Float, qnh: Float): Float =
        (44330.0 * (1.0 - Math.pow((hpa / qnh).toDouble(), 1.0 / 5.255))).toFloat()

    /** Great-circle distance in metres between two points in degrees (haversine). */
    fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371008.8
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = p2 - p1; val dl = Math.toRadians(lon2 - lon1)
        val a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2)
        return 2 * r * Math.asin(Math.min(1.0, Math.sqrt(a)))
    }

    /** The sea-level pressure (QNH, hPa) that makes [hpa] read [altM] metres: for setting the altimeter from a known height. */
    fun qnhFor(hpa: Float, altM: Float): Float =
        (hpa / Math.pow(1.0 - altM / 44330.0, 5.255)).toFloat()

    /** A round dial maximum at or above [v]: 10, 20, 30, 50, 100, 150, 200, 300, 500, 1000... */
    fun niceScale(v: Float): Float {
        var base = 1f
        while (true) {
            for (m in floatArrayOf(10f, 20f, 30f, 50f)) if (m * base >= v) return m * base
            base *= 10f
            if (base > 1e6f) return base
        }
    }

    /** Rate of turn in degrees per minute from the gyroscope's rate about the vertical axis, rad/s (turn right is positive). */
    fun turnRate(radPerSec: Float): Float = Math.toDegrees(radPerSec.toDouble()).toFloat() * 60f

    /** Seconds for a full circle at [degPerMin], or NaN when not turning. */
    fun secondsPerCircle(degPerMin: Float): Float = if (abs(degPerMin) < 1f) Float.NaN else abs(360f / degPerMin * 60f)
}
