package com.example.datapad.sensors

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Checked against physical poses: an accelerometer at rest reads +g along the
 * device axis that points up in the world. Held upright, "up" must come out as
 * screen +y in every rotation, or a level or horizon would draw sideways.
 */
class ScreenAxesTest {

    private val g = 9.81f
    private fun screen(rot: Int, x: Float, y: Float, z: Float) =
        ScreenAxes.toScreen(rot, x, y, z, FloatArray(3))

    @Test
    fun portraitUpright() {
        // Natural top edge up: device +y is up.
        assertArrayEquals(floatArrayOf(0f, g, 0f), screen(ScreenAxes.ROTATION_0, 0f, g, 0f), 0f)
    }

    @Test
    fun landscapeTopToTheLeft() {
        // ROTATION_90: device turned counter-clockwise, its +x side points up.
        assertArrayEquals(floatArrayOf(0f, g, 0f), screen(ScreenAxes.ROTATION_90, g, 0f, 0f), 0f)
        // ... and its top edge (+y) points left on screen.
        assertEquals(-1f, screen(ScreenAxes.ROTATION_90, 0f, 1f, 0f)[0], 0f)
    }

    @Test
    fun reversePortrait() {
        assertArrayEquals(floatArrayOf(0f, g, 0f), screen(ScreenAxes.ROTATION_180, 0f, -g, 0f), 0f)
    }

    @Test
    fun landscapeTopToTheRight() {
        // ROTATION_270: turned clockwise, its -x side points up, top edge points right.
        assertArrayEquals(floatArrayOf(0f, g, 0f), screen(ScreenAxes.ROTATION_270, -g, 0f, 0f), 0f)
        assertEquals(1f, screen(ScreenAxes.ROTATION_270, 0f, 1f, 0f)[0], 0f)
    }

    @Test
    fun flatOnTheTableIsTheSameInEveryRotation() {
        for (r in 0..3) assertArrayEquals(floatArrayOf(0f, 0f, g), screen(r, 0f, 0f, g), 0f)
    }

    /**
     * The remap tables are pinned, not derived: remapCoordinateSystem's argument
     * convention is easy to read backwards (it was, once, in this file). Change
     * them only with a measurement from a real device.
     */
    @Test
    fun remapTablesArePinned() {
        val x = ScreenAxes.AXIS_X; val y = ScreenAxes.AXIS_Y
        val mx = ScreenAxes.AXIS_MINUS_X; val my = ScreenAxes.AXIS_MINUS_Y
        val mz = ScreenAxes.AXIS_MINUS_Z
        assertArrayEquals(intArrayOf(x, y), ScreenAxes.remapFlat(0))
        assertArrayEquals(intArrayOf(y, mx), ScreenAxes.remapFlat(1))
        assertArrayEquals(intArrayOf(mx, my), ScreenAxes.remapFlat(2))
        assertArrayEquals(intArrayOf(my, x), ScreenAxes.remapFlat(3))
        // android-yacht-compass, measured:
        assertArrayEquals(intArrayOf(y, mz), ScreenAxes.remapUpright(1))
        assertArrayEquals(intArrayOf(my, mz), ScreenAxes.remapUpright(3))
    }
}
