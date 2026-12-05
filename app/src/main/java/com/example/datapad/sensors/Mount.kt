package com.example.datapad.sensors

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * How the device is mounted in a vehicle, captured from the pose it is in
 * when the user asks: android-yacht-compass's long-press axis switch.
 *
 *  - FLAT: the screen within 25 degrees of horizontal (a seat, a chart
 *    table). Forward is the displayed top edge at the moment of capture.
 *  - VERTICAL: the screen within 25 degrees of upright (a dash or bulkhead
 *    mount). Forward is where the camera looks, out of the back.
 *  - In between the pose is ambiguous and nothing is captured.
 *
 * The captured axes (right, forward, up) are kept in the device's NATURAL
 * frame, not the screen's, so turning the display afterwards changes nothing:
 * the device has not moved in the vehicle. "Up" is the gravity reading at
 * capture, so whatever tilt the mount has is levelled out.
 *
 * Pure, unit-tested. Vectors are device-frame accelerometer readings (the
 * accelerometer reads "up": +1 g along the axis pointing at the sky).
 */
class Mount private constructor(
    val kind: Kind,
    /** right, forward, up: three unit vectors in device axes, 9 floats. */
    private val basis: FloatArray,
) {
    enum class Kind(val id: String, val label: String) { FLAT("flat", "FLAT"), VERTICAL("vertical", "VERTICAL") }

    /**
     * Specific force [x], [y], [z] (device axes, any unit) projected on the
     * mount's axes: (lateral, longitudinal, vertical), in the same unit.
     * Gravity is still in "vertical"; subtract 1 g for the load alone.
     * Lateral + = towards the right, longitudinal + = forward.
     */
    fun project(x: Float, y: Float, z: Float, out: FloatArray): FloatArray {
        out[0] = x * basis[0] + y * basis[1] + z * basis[2]
        out[1] = x * basis[3] + y * basis[4] + z * basis[5]
        out[2] = x * basis[6] + y * basis[7] + z * basis[8]
        return out
    }

    /** The forward axis in device axes, levelled at capture. */
    fun forward(out: FloatArray): FloatArray {
        out[0] = basis[3]; out[1] = basis[4]; out[2] = basis[5]
        return out
    }

    fun toJson(): String = kind.id + ":" + basis.joinToString(",")

    companion object {
        /** |up . screen normal| above this is flat: cos 25 deg. */
        const val FLAT_MIN = 0.906f

        /** ... and below this upright: sin 25 deg. */
        const val VERT_MAX = 0.423f

        /**
         * The mount for the pose the device is in. [gx], [gy], [gz] is the
         * (smoothed) accelerometer in device axes; [topX], [topY] the
         * displayed top edge in device axes (for FLAT). Null when the pose is
         * in between or there is no gravity reading.
         */
        fun capture(gx: Float, gy: Float, gz: Float, topX: Float, topY: Float): Mount? {
            val up = floatArrayOf(gx, gy, gz)
            if (!normalize(up)) return null
            val flatness = abs(up[2])
            val (kind, raw) = when {
                flatness > FLAT_MIN -> Kind.FLAT to floatArrayOf(topX, topY, 0f)
                flatness < VERT_MAX -> Kind.VERTICAL to floatArrayOf(0f, 0f, -1f)
                else -> return null
            }
            // Forward, levelled: the part of the nose axis perpendicular to up.
            val d = raw[0] * up[0] + raw[1] * up[1] + raw[2] * up[2]
            val fwd = floatArrayOf(raw[0] - d * up[0], raw[1] - d * up[1], raw[2] - d * up[2])
            if (!normalize(fwd)) return null
            // right = forward x up
            val right = floatArrayOf(
                fwd[1] * up[2] - fwd[2] * up[1],
                fwd[2] * up[0] - fwd[0] * up[2],
                fwd[0] * up[1] - fwd[1] * up[0],
            )
            return Mount(kind, right + fwd + up)
        }

        fun fromJson(s: String?): Mount? {
            if (s.isNullOrEmpty()) return null
            val i = s.indexOf(':')
            if (i < 0) return null
            val kind = Kind.values().firstOrNull { it.id == s.substring(0, i) } ?: return null
            val v = s.substring(i + 1).split(',').mapNotNull { it.toFloatOrNull() }
            if (v.size != 9 || v.any { !it.isFinite() }) return null
            return Mount(kind, v.toFloatArray())
        }

        private fun normalize(v: FloatArray): Boolean {
            val n = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
            if (n < 1e-3f) return false
            v[0] /= n; v[1] /= n; v[2] /= n
            return true
        }
    }
}
