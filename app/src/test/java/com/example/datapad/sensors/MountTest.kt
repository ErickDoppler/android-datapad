package com.example.datapad.sensors

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class MountTest {

    private val g = 9.81f
    private fun proj(m: Mount, x: Float, y: Float, z: Float) = m.project(x, y, z, FloatArray(3))

    @Test
    fun fromScreenUndoesToScreen() {
        for (rot in 0..3) {
            val d = ScreenAxes.fromScreen(rot, 0.3f, -0.8f, FloatArray(3))
            val s = ScreenAxes.toScreen(rot, d[0], d[1], 0f, FloatArray(3))
            assertArrayEquals("rotation $rot", floatArrayOf(0.3f, -0.8f, 0f), s, 1e-6f)
        }
    }

    @Test
    fun flatMountUsesTheTopEdgeAsForward() {
        val m = Mount.capture(0f, 0f, g, 0f, 1f)!!
        assertEquals(Mount.Kind.FLAT, m.kind)
        // Pulling away: the specific force leans forward.
        assertArrayEquals(floatArrayOf(0f, 2f, g), proj(m, 0f, 2f, g), 1e-4f)
        assertArrayEquals(floatArrayOf(1f, 0f, g), proj(m, 1f, 0f, g), 1e-4f)
    }

    @Test
    fun flatMountInLandscapeFollowsTheDisplayedTop() {
        // Display turned 90: the top of the picture is the device's +X edge.
        val top = ScreenAxes.fromScreen(ScreenAxes.ROTATION_90, 0f, 1f, FloatArray(3))
        val m = Mount.capture(0f, 0f, g, top[0], top[1])!!
        assertEquals(2f, proj(m, 2f, 0f, g)[1], 1e-4f)
    }

    @Test
    fun verticalMountUsesTheCameraAndLevelsTheLean() {
        // Upright in a dash mount, leaning back 10 degrees.
        val a = Math.toRadians(10.0)
        val gy = (g * cos(a)).toFloat()
        val gz = (g * sin(a)).toFloat()
        val m = Mount.capture(0f, gy, gz, 0f, 1f)!!
        assertEquals(Mount.Kind.VERTICAL, m.kind)
        // Standing still reads no load despite the lean.
        val still = proj(m, 0f, gy, gz)
        assertEquals(0f, still[0], 1e-4f)
        assertEquals(0f, still[1], 1e-4f)
        assertEquals(g, still[2], 1e-4f)
        // Right is the device's +X.
        assertEquals(1f, proj(m, 1f, gy, gz)[0], 1e-4f)
        // Forward is out of the back, levelled: -Z tipped by the lean, (0, sin, -cos).
        assertEquals(1f, proj(m, 0f, gy + sin(a).toFloat(), gz - cos(a).toFloat())[1], 1e-4f)
    }

    @Test
    fun halfwayIsRefused() {
        val a = Math.toRadians(45.0)
        assertNull(Mount.capture(0f, (g * cos(a)).toFloat(), (g * sin(a)).toFloat(), 0f, 1f))
        assertNull(Mount.capture(0f, 0f, 0f, 0f, 1f))
    }

    @Test
    fun jsonRoundTrips() {
        val m = Mount.capture(0f, g, 0f, 0f, 1f)!!
        val back = Mount.fromJson(m.toJson())
        assertNotNull(back)
        assertEquals(m.kind, back!!.kind)
        assertArrayEquals(proj(m, 1f, 2f, 3f), proj(back, 1f, 2f, 3f), 1e-6f)
        assertNull(Mount.fromJson("flat:1,2"))
        assertNull(Mount.fromJson("sideways:1,2,3,4,5,6,7,8,9"))
        assertNull(Mount.fromJson(""))
    }
}
