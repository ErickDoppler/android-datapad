package com.example.datapad.tools

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Angles from gravity, for the level. Input is the accelerometer in the screen
 * frame (x right, y up, z out of the screen), which reads "up": flat on a table
 * it is (0, 0, +1 g). Pure, unit-tested.
 */
object Tilt {

    /** Lying more flat than upright: the screen within 45 degrees of facing the sky (or the floor). */
    fun isFlat(gx: Float, gy: Float, gz: Float): Boolean = abs(gz) > sqrt(gx * gx + gy * gy)

    /** Flat: how far the right edge is raised, in degrees (negative: lowered). */
    fun flatX(gx: Float, gz: Float): Float = deg(atan2(gx, abs(gz)))

    /** Flat: how far the top edge is raised, in degrees. */
    fun flatY(gy: Float, gz: Float): Float = deg(atan2(gy, abs(gz)))

    /**
     * Upright, standing on its bottom edge: how far the screen is turned
     * clockwise from level, in degrees, -180..180. 0 when the bottom edge is level.
     */
    fun roll(gx: Float, gy: Float): Float = deg(atan2(-gx, gy))

    /** Upright: how far the screen leans back from vertical, in degrees. */
    fun lean(gx: Float, gy: Float, gz: Float): Float = deg(atan2(gz, sqrt(gx * gx + gy * gy)))

    /** [a] - [b] wrapped into -180..180. */
    fun diff(a: Float, b: Float): Float {
        var d = (a - b) % 360f
        if (d > 180f) d -= 360f
        if (d < -180f) d += 360f
        return d
    }

    private fun deg(rad: Float) = Math.toDegrees(rad.toDouble()).toFloat()
}
