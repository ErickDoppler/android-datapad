package com.example.datapad.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TriggersTest {

    @Test
    fun shockNeedsTheChosenForce() {
        val d = ShockDetector(SecurityConfig.Shock.G3)
        assertFalse(d.feed(0, 1f))
        assertFalse(d.feed(20, 2.9f))
        assertTrue(d.feed(40, 3.2f))
        assertFalse(ShockDetector(SecurityConfig.Shock.OFF).feed(0, 9f))
    }

    @Test
    fun dropIsAFallThatLasts() {
        val d = ShockDetector(SecurityConfig.Shock.DROP)
        // A short loss of weight, as when swung, then back.
        assertFalse(d.feed(0, 0.1f))
        assertFalse(d.feed(100, 0.1f))
        assertFalse(d.feed(120, 1f))
        assertFalse(d.feed(140, 0.1f))
        assertFalse(d.feed(200, 0.2f))
        assertTrue(d.feed(300, 0.1f))
    }

    private val rate = 8000

    /** Quiet with bursts at the given milliseconds, each [length] ms long. */
    private fun sound(total: Int, vararg bursts: Int, length: Int = 30): FloatArray {
        val out = FloatArray(total * rate / 1000) { if (it % 2 == 0) 0.01f else -0.01f }
        for (at in bursts) {
            for (i in at * rate / 1000 until minOf(out.size, (at + length) * rate / 1000)) out[i] = if (i % 2 == 0) 0.7f else -0.7f
        }
        return out
    }

    private fun claps(s: FloatArray): Boolean {
        val d = ClapDetector()
        var any = false
        var at = 0
        while (at < s.size) {
            val n = minOf(512, s.size - at)
            if (d.feed(s.copyOfRange(at, at + n), n, rate)) any = true
            at += n
        }
        return any
    }

    @Test
    fun twoClapsCount() {
        assertTrue(claps(sound(2000, 500, 900)))
    }

    @Test
    fun oneClapOrSlowOnesOrNoiseDoNot() {
        assertFalse(claps(sound(2000, 500)))
        assertFalse(claps(sound(4000, 500, 2000)))
        assertFalse(claps(sound(3000, 500, 1000, length = 400))) // two long shouts
        assertFalse(claps(sound(2000)))
    }

    @Test
    fun leavingNeedsToHaveBeenThere() {
        val f = PlaceFence(52.0, 5.0, 500, leaving = true)
        val far = 52.02 // about 2 km north
        assertFalse(f.feed(far, 5.0, 10f)) // started outside
        assertFalse(f.feed(52.0, 5.0, 10f)) // came home
        assertFalse(f.feed(52.0045, 5.0, 200f)) // on the edge, too vague to say
        assertTrue(f.feed(far, 5.0, 10f))
        assertFalse(f.feed(far, 5.0, 10f))
    }

    @Test
    fun entering() {
        val f = PlaceFence(52.0, 5.0, 100, leaving = false)
        assertFalse(f.feed(52.0, 5.0, 5f)) // already there
        assertFalse(f.feed(52.01, 5.0, 5f))
        assertTrue(f.feed(52.0, 5.0, 5f))
        assertEquals(111_195.0, PlaceFence.distance(0.0, 0.0, 1.0, 0.0), 50.0)
    }

    @Test
    fun cornersClockwise() {
        val k = CornerKnock()
        fun tap(x: Float, y: Float, t: Long) = k.tap(x, y, 1000f, 600f, t)
        assertFalse(tap(10f, 10f, 10_000))
        assertFalse(tap(990f, 10f, 10_500))
        assertFalse(tap(990f, 590f, 11_000))
        assertTrue(tap(10f, 590f, 11_500))
        // A wrong one, a pause or the middle starts again.
        assertFalse(tap(10f, 10f, 20_000))
        assertFalse(tap(500f, 300f, 20_200))
        assertFalse(tap(990f, 10f, 20_400))
        assertFalse(tap(990f, 590f, 20_600))
        assertFalse(tap(10f, 590f, 20_800))
        assertFalse(tap(10f, 10f, 30_000))
        assertFalse(tap(990f, 10f, 34_000))
        assertFalse(tap(990f, 590f, 34_200))
        assertFalse(tap(10f, 590f, 34_400))
    }

    @Test
    fun theSettingsAreKept() {
        val c = SecurityConfig(
            shadow = SecurityConfig.Shadow.BRICKED, conditionShadows = true, faceDown = true, shock = SecurityConfig.Shock.DROP,
            clap = true, place = SecurityConfig.Place.ENTERING, placeLat = 52.5, placeLon = -4.25, placeSet = true, placeRadiusM = 2000,
        )
        assertEquals(c, SecurityConfig.parse(c.toJson()))
        assertFalse(SecurityConfig().watches)
        assertFalse(SecurityConfig(place = SecurityConfig.Place.LEAVING).watches)
        assertTrue(c.watches)
    }
}
