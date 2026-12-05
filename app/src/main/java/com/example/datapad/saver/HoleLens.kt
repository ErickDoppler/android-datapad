package com.example.datapad.saver

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Where each pixel of a view of a black hole looks: into the shadow, at the
 * accretion disk (and where on it), or out to the sky. Pure and unit-tested;
 * built once per view, off the main thread, so a frame only has to spin the
 * disk.
 *
 * Every pixel's light ray is traced back through the Schwarzschild metric
 * (units of the hole's mass, so the horizon is at r = 2 and the photon sphere
 * at r = 3). A ray stays in the plane through the hole, the camera and its
 * own direction, where its inverse radius u obeys u'' = 3u^2 - u against the
 * angle swept. That is what bends the far side of the disk up over the
 * shadow and draws the thin ring of secondary images around it.
 */
object HoleLens {

    const val SHADOW: Byte = 0
    const val DISK: Byte = 1
    const val SKY: Byte = 2

    /** Disk rings in the table, inner edge to outer. */
    const val RINGS = 64

    /** Steps of disk azimuth in a full turn. */
    const val TURN = 256

    const val R_IN = 6f // the innermost stable orbit
    const val R_OUT = 20f

    class View(val w: Int, val h: Int) {
        val kind = ByteArray(w * h)

        /** DISK: the ring (0 until [RINGS]). */
        val ring = ByteArray(w * h)

        /** DISK: the azimuth hit, in 1/[TURN] of a turn. */
        val angle = ShortArray(w * h)

        /** DISK: brightness 0..255 from radius, Doppler beaming and redshift. */
        val gain = ByteArray(w * h)
    }

    /**
     * Traces a [w] x [h] view from [camR] out, [elevDeg] above the disk's
     * plane, with a horizontal field of [fovDeg]. [cancelled] is polled per
     * row so a view no longer wanted stops early (then the result is partial).
     */
    fun build(w: Int, h: Int, camR: Float, elevDeg: Float, fovDeg: Float, cancelled: () -> Boolean = { false }): View {
        val v = View(w, h)
        val el = Math.toRadians(elevDeg.toDouble())
        // The disk is the x-z plane; y is its axis. The camera looks at the hole.
        val px = 0.0; val py = camR * sin(el); val pz = -camR * cos(el)
        val fx = -px / camR; val fy = -py / camR; val fz = -pz / camR
        // right = forward x world-up, normalised; up = right x forward
        var rx = fy * 0 - fz * 1; var ry = fz * 0 - fx * 0; var rz = fx * 1 - fy * 0
        val rl = sqrt(rx * rx + ry * ry + rz * rz); rx /= rl; ry /= rl; rz /= rl
        val ux = ry * fz - rz * fy; val uy = rz * fx - rx * fz; val uz = rx * fy - ry * fx
        val tanX = tan(Math.toRadians(fovDeg / 2.0))
        val tanY = tanX * h / w
        val hit = DoubleArray(5)
        for (j in 0 until h) {
            if (cancelled()) return v
            val sy = (1.0 - 2.0 * (j + 0.5) / h) * tanY
            for (i in 0 until w) {
                val sx = (2.0 * (i + 0.5) / w - 1.0) * tanX
                var dx = fx + sx * rx + sy * ux
                var dy = fy + sx * ry + sy * uy
                var dz = fz + sx * rz + sy * uz
                val dl = sqrt(dx * dx + dy * dy + dz * dz); dx /= dl; dy /= dl; dz /= dl
                val k = j * w + i
                when (trace(px, py, pz, dx, dy, dz, hit)) {
                    DISK -> {
                        v.kind[k] = DISK
                        v.ring[k] = ((hit[0] - R_IN) / (R_OUT - R_IN) * RINGS).toInt().coerceIn(0, RINGS - 1).toByte()
                        v.angle[k] = (((hit[1] / (2 * PI)) * TURN).toInt() and (TURN - 1)).toShort()
                        v.gain[k] = (hit[2] * 255).toInt().coerceIn(0, 255).toByte()
                    }
                    SKY -> v.kind[k] = SKY
                    else -> v.kind[k] = SHADOW
                }
            }
        }
        return v
    }

    /**
     * Follows one ray from the camera at p, heading d (unit). Returns what it
     * meets. For DISK, [out] gets radius, azimuth (0..2pi) and brightness
     * (0..1); for SKY, the escaping direction's azimuth and elevation.
     */
    fun trace(px: Double, py: Double, pz: Double, dx: Double, dy: Double, dz: Double, out: DoubleArray): Byte {
        val r0 = sqrt(px * px + py * py + pz * pz)
        // The ray's plane: e1 out from the hole through the camera, e2 the
        // part of the heading across it.
        val e1x = px / r0; val e1y = py / r0; val e1z = pz / r0
        val radial = dx * e1x + dy * e1y + dz * e1z
        var e2x = dx - radial * e1x; var e2y = dy - radial * e1y; var e2z = dz - radial * e1z
        val across = sqrt(e2x * e2x + e2y * e2y + e2z * e2z)
        if (across < 1e-9) return if (radial < 0) SHADOW else sky(dx, dy, dz, out)
        e2x /= across; e2y /= across; e2z /= across

        var u = 1.0 / r0
        var du = -u * radial / across // d(1/r)/dphi
        var phi = 0.0
        // Height above the disk's plane goes as cos(phi) * a + sin(phi) * b.
        val a = e1y; val b = e2y
        var side = cos(phi) * a + sin(phi) * b
        val step = 0.01
        while (phi < 4 * PI) {
            // RK4 on (u, du), u'' = 3u^2 - u
            val k1u = du; val k1d = 3 * u * u - u
            val u2 = u + k1u * step / 2; val d2 = du + k1d * step / 2
            val k2u = d2; val k2d = 3 * u2 * u2 - u2
            val u3 = u + k2u * step / 2; val d3 = du + k2d * step / 2
            val k3u = d3; val k3d = 3 * u3 * u3 - u3
            val u4 = u + k3u * step; val d4 = du + k3d * step
            val k4u = d4; val k4d = 3 * u4 * u4 - u4
            val nu = u + (k1u + 2 * k2u + 2 * k3u + k4u) * step / 6
            val ndu = du + (k1d + 2 * k2d + 2 * k3d + k4d) * step / 6
            val nphi = phi + step
            val nside = cos(nphi) * a + sin(nphi) * b
            if ((side < 0) != (nside < 0) && nu > 0 && u > 0) {
                // Crossed the disk's plane: where, by linear interpolation.
                val f = side / (side - nside)
                val uc = u + (nu - u) * f
                val r = 1.0 / uc
                if (r in R_IN.toDouble()..R_OUT.toDouble()) {
                    val pc = phi + step * f
                    val ex = cos(pc) * e1x + sin(pc) * e2x
                    val ez = cos(pc) * e1z + sin(pc) * e2z
                    val az = (atan2(ez, ex) + 2 * PI) % (2 * PI)
                    // Light leaves the disk back along the ray: towards the camera.
                    val drdphi = -(du + (ndu - du) * f) * r * r
                    var lx = -(drdphi * ex + r * (-sin(pc) * e1x + cos(pc) * e2x))
                    var lz = -(drdphi * ez + r * (-sin(pc) * e1z + cos(pc) * e2z))
                    var ly = -(drdphi * 0 + r * (-sin(pc) * e1y + cos(pc) * e2y))
                    val ll = sqrt(lx * lx + ly * ly + lz * lz); lx /= ll; ly /= ll; lz /= ll
                    out[0] = r
                    out[1] = az
                    out[2] = brightness(r, ex, ez, lx, lz)
                    return DISK
                }
            }
            u = nu; du = ndu; phi = nphi; side = nside
            if (u >= 0.5) return SHADOW // inside the horizon
            if (u <= 0.0 || (u < 1.0 / (r0 * 1.5) && du < 0)) {
                // Escaping: the heading is the derivative of the position.
                val r = 1.0 / max(u, 1e-6)
                val drdphi = -du * r * r
                val hx = drdphi * (cos(phi) * e1x + sin(phi) * e2x) + r * (-sin(phi) * e1x + cos(phi) * e2x)
                val hy = drdphi * (cos(phi) * e1y + sin(phi) * e2y) + r * (-sin(phi) * e1y + cos(phi) * e2y)
                val hz = drdphi * (cos(phi) * e1z + sin(phi) * e2z) + r * (-sin(phi) * e1z + cos(phi) * e2z)
                val hl = sqrt(hx * hx + hy * hy + hz * hz)
                return sky(hx / hl, hy / hl, hz / hl, out)
            }
        }
        return SHADOW // circling the photon sphere: as good as captured
    }

    private fun sky(dx: Double, dy: Double, dz: Double, out: DoubleArray): Byte {
        out[3] = atan2(dz, dx)
        out[4] = Math.asin(dy.coerceIn(-1.0, 1.0))
        return SKY
    }

    /**
     * How bright the disk is where it was hit: hotter inward (the thin-disk
     * profile), brighter where it moves towards the viewer (Doppler beaming),
     * dimmer deep in the well (gravitational redshift). 0..1.
     */
    private fun brightness(r: Double, ex: Double, ez: Double, lx: Double, lz: Double): Double {
        val profile = (R_IN / r).let { it * it * it } * (1 - sqrt(R_IN / r)) * 4.0 + 0.08
        // Orbit direction at the hit (counter-clockwise seen from +y) and speed.
        val vx = -ez; val vz = ex
        val beta = min(0.7, sqrt(1.0 / (r - 2.0)))
        val gamma = 1.0 / sqrt(1 - beta * beta)
        val cosA = vx * lx + vz * lz
        val doppler = 1.0 / (gamma * (1 - beta * cosA))
        val redshift = sqrt(1 - 3.0 / r)
        val g = doppler * redshift
        // The profile peaks near 0.3 (at r = 8): scaled so the approaching side there just saturates.
        return (profile / 0.3 * g * g * g * 0.55).coerceIn(0.0, 1.0)
    }
}
