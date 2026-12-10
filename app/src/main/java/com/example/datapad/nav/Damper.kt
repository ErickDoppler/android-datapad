package com.example.datapad.nav

/**
 * Vibration dampers, after the F16 HUD's: smoothing over a time window, not a count of samples, so the
 * reading behaves the same at 5 Hz or 200 Hz. Pure; the caller supplies timestamps in nanoseconds.
 */
class AngleDamper(private val windowS: Float) {
    private var s = 0.0
    private var c = 0.0
    private var lastNs = 0L

    /** Degrees in -180..180 averaged on the unit circle, so 359 then 1 never spins the long way. */
    fun filter(deg: Float, tsNs: Long): Float {
        val rad = Math.toRadians(deg.toDouble())
        val dt = if (lastNs == 0L) windowS else ((tsNs - lastNs) / 1e9f).coerceIn(0f, windowS)
        lastNs = tsNs
        val a = (dt / windowS).toDouble()
        s += (Math.sin(rad) - s) * a
        c += (Math.cos(rad) - c) * a
        if (s * s + c * c < 1e-6) return deg
        return Math.toDegrees(Math.atan2(s, c)).toFloat()
    }

    fun reset() { lastNs = 0L; s = 0.0; c = 0.0 }
}

/** The same window for a plain number, such as a rate of turn. */
class ValueDamper(private val windowS: Float) {
    private var v = 0.0
    private var lastNs = 0L

    fun filter(x: Float, tsNs: Long): Float {
        val dt = if (lastNs == 0L) windowS else ((tsNs - lastNs) / 1e9f).coerceIn(0f, windowS)
        lastNs = tsNs
        v += (x - v) * (dt / windowS)
        return v.toFloat()
    }

    fun reset() { lastNs = 0L; v = 0.0 }
}
