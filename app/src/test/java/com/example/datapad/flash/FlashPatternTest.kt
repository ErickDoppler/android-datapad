package com.example.datapad.flash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class FlashPatternTest {

    private fun steps(p: FlashPattern, n: Int) = List(n) { p.next() }

    @Test
    fun strobeIsPulseThenPause() {
        val s = steps(FlashPattern(FlashMode.STROBE), 4)
        assertEquals(listOf(true, false, true, false), s.map { it.on })
        assertEquals(listOf(100_000L, 2_000_000L, 100_000L, 2_000_000L), s.map { it.micros })
    }

    @Test
    fun strobeFollowsItsSettings() {
        val s = steps(FlashPattern(FlashMode.STROBE, pulseMs = 50, pauseMs = 500), 2)
        assertEquals(50_000L, s[0].micros)
        assertEquals(500_000L, s[1].micros)
    }

    @Test
    fun sosSpellsSosInMorse() {
        // Marks: ... --- ... then a word gap, in 200 ms units.
        val s = steps(FlashPattern(FlashMode.SOS), 18)
        val on = s.filter { it.on }.map { it.micros / FlashPattern.UNIT_US }
        assertEquals(listOf(1L, 1, 1, 3, 3, 3, 1, 1, 1), on)
        val off = s.filter { !it.on }.map { it.micros / FlashPattern.UNIT_US }
        assertEquals(listOf(1L, 1, 3, 1, 1, 3, 1, 1, 7), off)
    }

    @Test
    fun mainsModesAreSquareWaves() {
        val a = steps(FlashPattern(FlashMode.HZ50), 2)
        assertEquals(20_000L, a.sumOf { it.micros })
        val b = steps(FlashPattern(FlashMode.HZ60), 2)
        assertEquals(16_666L, b.sumOf { it.micros })
    }

    @Test
    fun irritatingBlinksEightToFourteenAHertz() {
        val p = FlashPattern(FlashMode.IRRITATING, random = Random(1))
        val s = steps(p, 400)
        var i = 0
        while (i < s.size) {
            val period = s[i].micros + s[i + 1].micros
            assertTrue("period $period", period in 69_000L..126_000L)
            assertTrue(s[i].on && !s[i + 1].on)
            i += 2
        }
    }

    @Test
    fun busterStaysInTheShutterRange() {
        val p = FlashPattern(FlashMode.BUSTER, random = Random(2))
        val s = steps(p, 600)
        var i = 0
        while (i < s.size) {
            val period = s[i].micros + s[i + 1].micros
            assertTrue("period $period", period in 16_000L..42_000L)
            i += 2
        }
        // The rate really moves: not one fixed period.
        val periods = (0 until s.size / 2).map { s[it * 2].micros + s[it * 2 + 1].micros }
        assertTrue(periods.max() - periods.min() > 10_000L)
    }
}
