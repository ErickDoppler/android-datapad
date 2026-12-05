package com.example.datapad.sensors

/**
 * Turns sensor readings, which are always in the device's natural frame, into
 * the frame of the screen as it is currently rotated. Pure: unit-tested on the
 * JVM.
 *
 * Every tool that shows a direction (compass, level, G-meter, bubble, horizon)
 * must go through this with the live [DisplayRotation.rotation], never with a
 * value captured at start-up. android-yacht-compass learned this: landscape can
 * flip between 90 and 270 without recreating the activity, and a stale rotation
 * mirrors the axes.
 *
 * Rotation values are `Surface.ROTATION_*`: 0, 1 (90), 2 (180), 3 (270).
 */
object ScreenAxes {
    const val ROTATION_0 = 0
    const val ROTATION_90 = 1
    const val ROTATION_180 = 2
    const val ROTATION_270 = 3

    /**
     * Device-frame vector (x right, y up, z out of the screen, in the natural
     * orientation) to screen frame (x right, y up, z out of the screen as the
     * user now sees it). Writes into [out] (size >= 3) and returns it.
     */
    fun toScreen(rotation: Int, x: Float, y: Float, z: Float, out: FloatArray): FloatArray {
        when (rotation and 3) {
            ROTATION_0 -> { out[0] = x; out[1] = y }
            ROTATION_90 -> { out[0] = -y; out[1] = x }
            ROTATION_180 -> { out[0] = -x; out[1] = -y }
            else -> { out[0] = y; out[1] = -x }
        }
        out[2] = z
        return out
    }

    /**
     * The inverse of [toScreen] in the screen plane: a screen-frame direction
     * ([sx] right, [sy] up) in device axes. Writes x, y into [out]; z is 0.
     * Used to find which device axis the displayed top edge is.
     */
    fun fromScreen(rotation: Int, sx: Float, sy: Float, out: FloatArray): FloatArray {
        when (rotation and 3) {
            ROTATION_0 -> { out[0] = sx; out[1] = sy }
            ROTATION_90 -> { out[0] = sy; out[1] = -sx }
            ROTATION_180 -> { out[0] = -sx; out[1] = -sy }
            else -> { out[0] = -sy; out[1] = sx }
        }
        if (out.size > 2) out[2] = 0f
        return out
    }

    /**
     * Axes for `SensorManager.remapCoordinateSystem(R, axisX, axisY, outR)` so
     * that a rotation matrix (from TYPE_ROTATION_VECTOR) is expressed in the
     * screen frame, for a device used **flat or tilted, screen towards the
     * user** (compass, level). Returns (axisX, axisY) as SensorManager AXIS_*
     * values. This is Android's standard per-rotation table.
     */
    fun remapFlat(rotation: Int): IntArray = when (rotation and 3) {
        ROTATION_0 -> intArrayOf(AXIS_X, AXIS_Y)
        ROTATION_90 -> intArrayOf(AXIS_Y, AXIS_MINUS_X)
        ROTATION_180 -> intArrayOf(AXIS_MINUS_X, AXIS_MINUS_Y)
        else -> intArrayOf(AXIS_MINUS_Y, AXIS_X)
    }

    /**
     * Remap axes for a device held **upright like a dashboard**, the camera as
     * the nose (HUD, heading by where the device points).
     *
     * 90 and 270 are android-yacht-compass's uncalibrated fallback verbatim,
     * which is measured on real hardware. 0 and 180 follow the same pattern as
     * [remapFlat] (same first axis, -Z second) but are **not yet measured**:
     * check them on a device when the first upright tool (compass, HUD) lands.
     *
     * Note remapCoordinateSystem's convention: each argument says which new
     * axis a device axis becomes, not which device axis becomes the new one.
     */
    fun remapUpright(rotation: Int): IntArray = when (rotation and 3) {
        ROTATION_0 -> intArrayOf(AXIS_X, AXIS_MINUS_Z)
        ROTATION_90 -> intArrayOf(AXIS_Y, AXIS_MINUS_Z)
        ROTATION_180 -> intArrayOf(AXIS_MINUS_X, AXIS_MINUS_Z)
        else -> intArrayOf(AXIS_MINUS_Y, AXIS_MINUS_Z)
    }

    // SensorManager.AXIS_* values, repeated so this file stays pure Kotlin.
    const val AXIS_X = 1
    const val AXIS_Y = 2
    const val AXIS_Z = 3
    const val AXIS_MINUS_X = AXIS_X or 0x80
    const val AXIS_MINUS_Y = AXIS_Y or 0x80
    const val AXIS_MINUS_Z = AXIS_Z or 0x80
}
