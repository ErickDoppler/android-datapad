package com.example.datapad.power

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * "Lying screen-down and still" from accelerometer readings, by elapsed time
 * so it behaves the same at any sensor rate. Pure: unit-tested.
 *
 * Screen down means the accelerometer's z (out of the screen) reads about -g.
 * It becomes [held] after [settleMs] of face-down stillness, and lets go at
 * once when the device is turned over or lifted (a clear jolt). Small
 * vibrations restart the settle timer but do not release an existing hold, so
 * a table knock does not wake every tool.
 */
class FaceDownDetector(
    private val settleMs: Long = 2000,
) {
    var held = false
        private set

    private var stillSince = -1L

    /** Returns true when [held] changed. [tMs] is any monotonic clock. */
    fun feed(tMs: Long, x: Float, y: Float, z: Float): Boolean {
        val mag = sqrt(x * x + y * y + z * z)
        val jolt = abs(mag - G)
        val faceDown = z < -FACE_Z
        val was = held

        if (!faceDown || jolt > RELEASE_JOLT) {
            stillSince = -1
            held = false
        } else if (jolt > STILL_JOLT) {
            stillSince = -1 // shaken a little: start settling again, keep any hold
        } else {
            if (stillSince < 0) stillSince = tMs
            if (tMs - stillSince >= settleMs) held = true
        }
        return held != was
    }

    companion object {
        const val G = 9.81f
        /** About 35 degrees off flat still counts as face down. */
        const val FACE_Z = 8.0f
        const val STILL_JOLT = 0.6f
        const val RELEASE_JOLT = 1.5f
    }
}
