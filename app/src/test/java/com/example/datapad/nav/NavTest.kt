package com.example.datapad.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class NavTest {
    private val d = 0.01f

    @Test
    fun levelVehicleHasNoHeelOrTrim() {
        val (h, t) = Nav.heelTrim(0f, 0f, 1f)!!
        assertEquals(0f, h, d); assertEquals(0f, t, d)
    }

    @Test
    fun rightSideDownIsPositiveHeel() {
        // Right side down 30 degrees: the sky is to the left, so the up vector has a negative lateral part.
        val a = Math.toRadians(30.0)
        val (h, _) = Nav.heelTrim((-sin(a)).toFloat(), 0f, cos(a).toFloat())!!
        assertEquals(30f, h, 0.05f)
    }

    @Test
    fun noseUpIsPositiveTrim() {
        val a = Math.toRadians(10.0)
        val (_, t) = Nav.heelTrim(0f, sin(a).toFloat(), cos(a).toFloat())!!
        assertEquals(10f, t, 0.05f)
    }

    @Test
    fun noGravityGivesNothing() { assertEquals(null, Nav.heelTrim(0f, 0f, 0f)) }

    @Test
    fun unmountedFlatAndUpright() {
        val o = FloatArray(3)
        Nav.unmounted(0f, 0f, 1f, o)
        assertEquals(1f, o[2], d)
        // Upright, top edge to the sky, camera forward: the sky is "up" in the screen's y.
        Nav.unmounted(0f, 1f, 0f, o)
        assertEquals(1f, o[2], d); assertEquals(0f, o[1], d)
        // Upright and leaning back (camera pointing up): gravity reading gains -z of forward => nose up.
        Nav.unmounted(0f, 0.8f, -0.6f, o)
        val (_, trim) = Nav.heelTrim(o[0], o[1], o[2])!!
        assertTrue(trim > 30f)
    }

    @Test
    fun headingFromRotationMatrix() {
        // Identity matrix: device y is north, device x is east.
        val i = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        assertEquals(0f, Nav.heading(i, 0f, 1f, 0f), d)
        assertEquals(90f, Nav.heading(i, 1f, 0f, 0f), d)
        assertEquals(180f, Nav.heading(i, 0f, -1f, 0f), d)
        assertEquals(270f, Nav.heading(i, -1f, 0f, 0f), d)
    }

    @Test
    fun differenceWrapsAcrossNorth() {
        assertEquals(-20f, Nav.diff(350f, 10f), d)
        assertEquals(20f, Nav.diff(10f, 350f), d)
        assertEquals(350f, Nav.wrap360(-10f), d)
    }

    @Test
    fun slopeIsTheClimbRate() {
        val t = DoubleArray(6) { it * 2.0 }
        val a = DoubleArray(6) { 100.0 + 2.5 * it * 2.0 }
        assertEquals(2.5f, Nav.slope(t, a, 6), 1e-3f)
        assertTrue(Nav.slope(t, a, 1).isNaN())
        assertTrue(Nav.slope(DoubleArray(3), DoubleArray(3), 3).isNaN())
    }

    @Test
    fun pressureAltitude() {
        assertEquals(0f, Nav.pressureAltitude(1013.25f, 1013.25f), 0.01f)
        assertEquals(110f, Nav.pressureAltitude(1000f, 1013.25f) , 3f) // about 110 m
    }

    @Test
    fun qnhRoundTrip() {
        val q = Nav.qnhFor(1000f, 110f)
        assertEquals(110f, Nav.pressureAltitude(1000f, q), 0.5f)
        assertEquals(1013.25f, Nav.qnhFor(1013.25f, 0f), 0.01f)
    }

    @Test
    fun niceScales() {
        assertEquals(10f, Nav.niceScale(7f), 0f)
        assertEquals(20f, Nav.niceScale(10.5f), 0f)
        assertEquals(50f, Nav.niceScale(31f), 0f)
        assertEquals(100f, Nav.niceScale(51f), 0f)
        assertEquals(300f, Nav.niceScale(250f), 0f)
    }

    @Test
    fun distanceOneDegreeOfLatitude() {
        assertEquals(111195.0, Nav.distance(0.0, 0.0, 1.0, 0.0), 50.0)
        assertEquals(0.0, Nav.distance(10.0, 10.0, 10.0, 10.0), 0.001)
    }

    @Test
    fun turnRate() {
        // Standard rate turn: 3 degrees per second is 2 minutes a circle.
        val r = Nav.turnRate(Math.toRadians(3.0).toFloat())
        assertEquals(180f, r, 0.1f)
        assertEquals(120f, Nav.secondsPerCircle(r), 0.5f)
        assertTrue(Nav.secondsPerCircle(0f).isNaN())
    }

    @Test
    fun speedUnitsCycle() {
        assertEquals(Nav.SpeedUnit.KMH, Nav.SpeedUnit.KT.next())
        assertEquals(Nav.SpeedUnit.KT, Nav.SpeedUnit.MS.next())
        assertNotNull(Nav.SpeedUnit.MPH)
    }
}
