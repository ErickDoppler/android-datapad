package com.example.datapad.adsb

/** One aircraft as last heard. Immutable: a new one replaces it in the table. */
class Aircraft(
    val icao: Int,
    val callsign: String = "",
    val lat: Double = Double.NaN,
    val lon: Double = Double.NaN,
    val altitudeFt: Int? = null,
    val speedKt: Float = Float.NaN,
    val trackDeg: Float = Float.NaN,
    val vrateFpm: Int? = null,
    val lastMs: Long = 0L,
    val messages: Int = 0,
    /** Recent positions, oldest first: lat, lon pairs. */
    val trail: DoubleArray = DoubleArray(0),
) {
    val hasPosition get() = !lat.isNaN() && !lon.isNaN()
    val hex: String get() = String.format(java.util.Locale.US, "%06X", icao)
    val label: String get() = callsign.ifEmpty { hex }
}

/**
 * Every aircraft heard, keyed by ICAO address. Positions come from pairing an even and an odd
 * frame within [PAIR_MS], or from one frame near a known reference (the receiver) once an
 * aircraft is close enough for the answer to be unambiguous. Aircraft not heard for [GONE_MS]
 * drop out. Thread-safe: [snapshot] is a copy.
 */
class AdsbTable {

    private class Slot(var ac: Aircraft) {
        var evenLat = -1; var evenLon = -1; var evenMs = 0L
        var oddLat = -1; var oddLon = -1; var oddMs = 0L
    }

    private val slots = HashMap<Int, Slot>()

    @Synchronized
    fun clear() = slots.clear()

    @Synchronized
    fun size() = slots.size

    /** Applies one decoded message heard at [now]. */
    @Synchronized
    fun add(m: Squitter, now: Long) {
        val s = slots.getOrPut(m.icao) { Slot(Aircraft(m.icao)) }
        var a = s.ac
        var lat = a.lat; var lon = a.lon
        var trail = a.trail
        if (m.hasPosition) {
            if (m.cprOdd) { s.oddLat = m.cprLat; s.oddLon = m.cprLon; s.oddMs = now }
            else { s.evenLat = m.cprLat; s.evenLon = m.cprLon; s.evenMs = now }
            if (s.evenMs > 0 && s.oddMs > 0 && Math.abs(s.evenMs - s.oddMs) <= PAIR_MS) {
                ModeS.cprGlobal(s.evenLat, s.evenLon, s.oddLat, s.oddLon, s.oddMs > s.evenMs)?.let { (la, lo) ->
                    lat = la; lon = lo
                    trail = extend(trail, la, lo)
                }
            }
        }
        a = Aircraft(
            m.icao,
            callsign = m.callsign ?: a.callsign,
            lat = lat, lon = lon,
            altitudeFt = m.altitudeFt ?: a.altitudeFt,
            speedKt = if (m.speedKt.isNaN()) a.speedKt else m.speedKt,
            trackDeg = if (m.trackDeg.isNaN()) a.trackDeg else m.trackDeg,
            vrateFpm = m.vrateFpm ?: a.vrateFpm,
            lastMs = now, messages = a.messages + 1, trail = trail,
        )
        s.ac = a
    }

    /** Sets what a source that already did the decoding (SBS, or the simulator) knows. */
    @Synchronized
    fun put(icao: Int, now: Long, callsign: String? = null, lat: Double = Double.NaN, lon: Double = Double.NaN,
            altitudeFt: Int? = null, speedKt: Float = Float.NaN, trackDeg: Float = Float.NaN, vrateFpm: Int? = null) {
        val s = slots.getOrPut(icao) { Slot(Aircraft(icao)) }
        val a = s.ac
        val moved = !lat.isNaN() && !lon.isNaN()
        s.ac = Aircraft(
            icao,
            callsign = callsign ?: a.callsign,
            lat = if (moved) lat else a.lat, lon = if (moved) lon else a.lon,
            altitudeFt = altitudeFt ?: a.altitudeFt,
            speedKt = if (speedKt.isNaN()) a.speedKt else speedKt,
            trackDeg = if (trackDeg.isNaN()) a.trackDeg else trackDeg,
            vrateFpm = vrateFpm ?: a.vrateFpm,
            lastMs = now, messages = a.messages + 1,
            trail = if (moved) extend(a.trail, lat, lon) else a.trail,
        )
    }

    private fun extend(t: DoubleArray, lat: Double, lon: Double): DoubleArray {
        val keep = if (t.size >= TRAIL * 2) t.copyOfRange(2, t.size) else t
        return keep + doubleArrayOf(lat, lon)
    }

    /** The aircraft heard within [GONE_MS] of [now], dropping the rest. */
    @Synchronized
    fun snapshot(now: Long): List<Aircraft> {
        val it = slots.entries.iterator()
        while (it.hasNext()) if (now - it.next().value.ac.lastMs > GONE_MS) it.remove()
        return slots.values.map { it.ac }
    }

    companion object {
        const val PAIR_MS = 10_000L
        const val GONE_MS = 60_000L
        const val TRAIL = 40
    }
}
