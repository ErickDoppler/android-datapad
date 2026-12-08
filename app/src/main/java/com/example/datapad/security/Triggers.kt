package com.example.datapad.security

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * The conditions that lock the datapad besides time, and the way out of shadow
 * mode. Pure: fed readings with their time, unit-tested.
 */

/** A knock of the device, by the accelerometer's magnitude in g (1 at rest). */
class ShockDetector(private val shock: SecurityConfig.Shock) {

    private var fallingSince = -1L

    /** True when this reading completes the condition. */
    fun feed(tMs: Long, g: Float): Boolean {
        if (shock == SecurityConfig.Shock.OFF) return false
        if (shock != SecurityConfig.Shock.DROP) return abs(g) >= shock.g
        // A drop: next to no weight for long enough to have fallen some centimetres.
        if (g >= FALLING_G) {
            fallingSince = -1
            return false
        }
        if (fallingSince < 0) fallingSince = tMs
        return tMs - fallingSince >= FALL_MS
    }

    companion object {
        const val FALLING_G = 0.35f
        const val FALL_MS = 150L
    }
}

/**
 * Two claps: sharp sounds that rise far above what was there and die at once,
 * [GAP_MIN_MS] to [GAP_MAX_MS] apart. Time is counted in samples.
 */
class ClapDetector {

    private var inWindow = 0
    private var peak = 0f
    private var now = 0L // ms
    private var samples = 0L

    private var floor = 0.02f
    private var onsetAt = -1L
    private var onsetPeak = 0f
    private var firstAt = -1L
    private var deafUntil = 0L

    /** True when these samples (-1..1) complete a double clap. */
    fun feed(buf: FloatArray, count: Int, rate: Int): Boolean {
        val window = (rate / 100).coerceAtLeast(1) // 10 ms
        var fired = false
        for (i in 0 until count) {
            val v = abs(buf[i])
            if (v > peak) peak = v
            samples++
            if (++inWindow >= window) {
                now = samples * 1000 / rate
                if (step(peak)) fired = true
                inWindow = 0
                peak = 0f
            }
        }
        return fired
    }

    private fun step(p: Float): Boolean {
        if (onsetAt >= 0) {
            if (p < onsetPeak * 0.3f) {
                // It died quickly: a clap.
                val at = onsetAt
                onsetAt = -1
                return clap(at)
            }
            onsetPeak = maxOf(onsetPeak, p)
            if (now - onsetAt > CLAP_MS) {
                // It goes on: a voice, a motor, music. Not a clap, and it breaks the pair.
                onsetAt = -1
                firstAt = -1
                floor = p
            }
            return false
        }
        if (now >= deafUntil && p >= LOUD && p >= floor * 6) {
            onsetAt = now
            onsetPeak = p
            return false
        }
        floor += (p - floor) * 0.05f
        return false
    }

    private fun clap(at: Long): Boolean {
        val gap = if (firstAt < 0) -1 else at - firstAt
        if (gap in GAP_MIN_MS..GAP_MAX_MS) {
            firstAt = -1
            deafUntil = now + 1000
            return true
        }
        firstAt = at
        return false
    }

    companion object {
        const val LOUD = 0.2f
        const val CLAP_MS = 120L
        const val GAP_MIN_MS = 150L
        const val GAP_MAX_MS = 800L
    }
}

/**
 * Crossing a circle on the ground. Only a fix that is clearly on one side
 * counts, and only a change of side: starting outside is not leaving.
 */
class PlaceFence(private val lat: Double, private val lon: Double, private val radiusM: Int, private val leaving: Boolean) {

    private var inside: Boolean? = null

    /** True when this fix is the crossing asked for. */
    fun feed(atLat: Double, atLon: Double, accuracyM: Float): Boolean {
        val d = distance(lat, lon, atLat, atLon)
        val now = when {
            d + accuracyM <= radiusM -> true
            d - accuracyM > radiusM -> false
            else -> return false
        }
        val was = inside
        inside = now
        return was != null && was != now && now != leaving
    }

    companion object {
        /** Metres over the ground between two points. */
        fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val a = Math.toRadians(lat1)
            val b = Math.toRadians(lat2)
            val dLat = sin((b - a) / 2)
            val dLon = sin(Math.toRadians(lon2 - lon1) / 2)
            return 2 * 6_371_000.0 * asin(sqrt(dLat * dLat + cos(a) * cos(b) * dLon * dLon).coerceAtMost(1.0))
        }
    }
}

/** The way out of shadow mode: tap the corners clockwise from the top left. */
class CornerKnock {

    private var next = 0
    private var last = 0L

    /** True when this tap completes the round. */
    fun tap(x: Float, y: Float, w: Float, h: Float, tMs: Long): Boolean {
        if (tMs - last > GAP_MS) next = 0
        last = tMs
        val reach = hypot(w, h) * 0.12f
        val cx = floatArrayOf(0f, w, w, 0f)
        val cy = floatArrayOf(0f, 0f, h, h)
        fun at(i: Int) = abs(x - cx[i]) <= reach && abs(y - cy[i]) <= reach
        next = when {
            at(next) -> next + 1
            at(0) -> 1
            else -> 0
        }
        if (next < 4) return false
        next = 0
        return true
    }

    companion object {
        const val GAP_MS = 3_000L
    }
}
