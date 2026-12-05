package com.example.datapad.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class InstrumentsTest {

    private fun rad(d: Double) = Math.toRadians(d)

    @Test
    fun levelReadsTheRaisedEdge() {
        // Flat, right edge raised 5 degrees: "up" leans towards +x.
        val gx = (9.81 * sin(rad(5.0))).toFloat()
        val gz = (9.81 * cos(rad(5.0))).toFloat()
        assertTrue(Tilt.isFlat(gx, 0f, gz))
        assertEquals(5f, Tilt.flatX(gx, gz), 0.01f)
        assertEquals(0f, Tilt.flatY(0f, gz), 0.01f)
        // Face down reads the same tilt, not 175 degrees.
        assertEquals(5f, Tilt.flatX(gx, -gz), 0.01f)
    }

    @Test
    fun inclinometerReadsClockwiseTurn() {
        // Upright, turned 10 degrees clockwise: the device x axis dips, so "up" has -x.
        val gx = (-9.81 * sin(rad(10.0))).toFloat()
        val gy = (9.81 * cos(rad(10.0))).toFloat()
        assertFalse(Tilt.isFlat(gx, gy, 0f))
        assertEquals(10f, Tilt.roll(gx, gy), 0.01f)
        assertEquals(0f, Tilt.lean(gx, gy, 0f), 0.01f)
        assertEquals(-2f, Tilt.diff(179f, -179f), 0.001f)
        assertEquals(2f, Tilt.diff(-179f, 179f), 0.001f)
    }

    @Test
    fun compassPointsAreNearest() {
        assertEquals("N", Heading.cardinal(0f))
        assertEquals("N", Heading.cardinal(359f))
        assertEquals("N", Heading.cardinal(11f))
        assertEquals("NNE", Heading.cardinal(12f))
        assertEquals("E", Heading.cardinal(90f))
        assertEquals("SW", Heading.cardinal(225f))
        assertEquals("NNW", Heading.cardinal(-20f))
    }

    @Test
    fun headingDifferenceCrossesNorth() {
        assertEquals(2f, Heading.diff(359f, 1f), 1e-4f)
        assertEquals(2f, Heading.diff(1f, 359f), 1e-4f)
        assertEquals(180f, Heading.diff(90f, 270f), 1e-4f)
        assertEquals(0.4f, Heading.diff(10.1f, 10.5f), 1e-4f)
        assertEquals(180f, Heading.diff(Float.NaN, 10f), 0f) // nothing drawn yet: always redraw
    }

    @Test
    fun zambrettiFollowsPressureAndTrend() {
        assertEquals(Zambretti.Trend.STEADY, Zambretti.trendOf(1f))
        assertEquals(Zambretti.Trend.FALLING, Zambretti.trendOf(-2f))
        assertEquals(Zambretti.Trend.RISING, Zambretti.trendOf(1.6f))
        // High and steady: settled. Low and falling: very unsettled.
        assertEquals(Zambretti.Sky.FINE, Zambretti.forecast(1035f, 0f).sky)
        val bad = Zambretti.forecast(975f, -4f)
        assertEquals(Zambretti.Sky.STORM, bad.sky)
        assertTrue(bad.z in 1..9)
        // Rising from low: improving, numbers in the rising band.
        val up = Zambretti.forecast(1000f, 3f)
        assertEquals(25, up.z)
        assertEquals("SHOWERY EARLY, IMPROVING", up.text)
        // Out-of-range pressure stays in its band.
        assertEquals(10, Zambretti.forecast(1100f, 0f).z)
        assertEquals(32, Zambretti.forecast(900f, 5f).z)
    }

    @Test
    fun seaLevelAddsAboutOneHectopascalPerEightMetres() {
        assertEquals(1013.25f, Zambretti.seaLevel(1013.25f, 0f), 0.001f)
        assertEquals(1013.25f + 12f, Zambretti.seaLevel(1013.25f, 100f), 0.5f)
    }

    @Test
    fun wordClock() {
        assertEquals(listOf("IT IS", "TEN", "O'CLOCK"), ClockFaces.words(10, 1))
        assertEquals(listOf("IT IS", "FIVE PAST", "TEN"), ClockFaces.words(10, 4))
        assertEquals(listOf("IT IS", "HALF PAST", "TEN"), ClockFaces.words(22, 30))
        assertEquals(listOf("IT IS", "TWENTY FIVE TO", "ELEVEN"), ClockFaces.words(10, 35))
        assertEquals(listOf("IT IS", "FIVE TO", "ELEVEN"), ClockFaces.words(10, 57))
        assertEquals(listOf("IT IS", "ELEVEN", "O'CLOCK"), ClockFaces.words(10, 58))
        assertEquals(listOf("IT IS", "TWELVE", "O'CLOCK"), ClockFaces.words(23, 59))
        assertEquals(listOf("IT IS", "QUARTER PAST", "TWELVE"), ClockFaces.words(0, 15))
    }

    @Test
    fun binaryDigitsAndTwelveHour() {
        assertEquals(listOf(2, 3, 5, 9, 0, 7), ClockFaces.bcd(23, 59, 7).toList())
        assertEquals(12, ClockFaces.twelve(0))
        assertEquals(12, ClockFaces.twelve(12))
        assertEquals(1, ClockFaces.twelve(13))
    }
}
