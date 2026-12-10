package com.example.datapad.saver

import android.graphics.Canvas
import android.graphics.Paint
import com.example.datapad.desk.Theme
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin

/**
 * The black wall: an endless wall of glowing pixels standing on a dark,
 * faintly mirroring floor, seen at an angle so it runs away to the horizon,
 * fading upward. Waves roll along it, pulses run towards the viewer, single
 * pixels flare. The viewer drifts slowly along it, so it never repeats.
 *
 * A grid of points in the world, projected with a plain pinhole camera, and
 * thinned with distance in power-of-two steps tied to the world grid (so a
 * far column is either drawn or not, never shimmering between neighbours).
 * Square, unsmoothed points in a few dozen batches: one drawPoints per
 * brightness and size.
 */
class WallSaver(theme: Theme, private val look: SaverConfig.Look = SaverConfig.Look(theme.main)) : Saver {

    /** Pixels kept between points: more density or higher quality packs them closer. */
    private val minGap = MIN_GAP / look.density * floatArrayOf(1.35f, 1f, 0.8f)[look.quality]

    private val paints = Array(LEVELS * SIZES) { k ->
        Paint().apply {
            color = theme.main
            alpha = 255 * (k / SIZES + 1) / LEVELS
            strokeCap = Paint.Cap.SQUARE
            strokeWidth = SIZE_PX[k % SIZES]
        }
    }
    private val pts = Array(LEVELS * SIZES) { FloatArray(256) }
    private val count = IntArray(LEVELS * SIZES)

    private fun add(level: Int, size: Int, x: Float, y: Float) {
        val k = level * SIZES + size
        var a = pts[k]
        val n = count[k]
        if (n + 2 > a.size) { a = a.copyOf(a.size * 2); pts[k] = a }
        a[n] = x; a[n + 1] = y
        count[k] = n + 2
    }

    override fun draw(c: Canvas, w: Int, h: Int, tMs: Long) {
        count.fill(0)
        val t = tMs / 1000f * look.speed
        val f = w * 0.5f
        val horizon = h * 0.6f
        val camX = t * DRIFT
        val sinY = sin(YAW)
        val cosY = cos(YAW)
        val rowsTotal = (HEIGHT / STEP).toInt()

        // Columns from just beside the viewer to the fog.
        val i0 = floor((camX + DX_MIN) / STEP).toInt()
        val i1 = floor((camX + DX_MAX) / STEP).toInt()
        val pulse = camX + DX_MAX * 0.6f - (t * PULSE_SPEED) % (DX_MAX * 0.8f)
        // Everything that depends on the row alone, once a frame: the wave is
        // sin(colPhase + rowPhase), expanded so a point costs no trigonometry.
        if (rowSin.size != rowsTotal + 1) {
            rowSin = FloatArray(rowsTotal + 1); rowCos = FloatArray(rowsTotal + 1)
            rowPulse = FloatArray(rowsTotal + 1)
            rowFade = FloatArray(rowsTotal + 1) { (1f - it * STEP / HEIGHT).coerceAtLeast(0f).pow(1.4f) }
        }
        for (j in 0..rowsTotal) {
            val y = j * STEP
            val ph = 1.7f * sin(0.21f * y - 0.3f * t)
            rowSin[j] = sin(ph); rowCos[j] = cos(ph)
            rowPulse[j] = 0.5f + 0.5f * sin(3f * y + 4f * t)
        }
        val flareTick = (t * 2f).toInt()
        for (i in i0..i1) {
            val x = i * STEP
            val dx = x - camX
            val zr = dx * sinY + DIST * cosY
            if (zr < NEAR) continue
            val sx = w / 2f + f * (dx * cosY - DIST * sinY) / zr
            if (sx < -8f || sx > w + 8f) continue
            // Thin far columns and rows to keep about MIN_GAP pixels between points.
            val colPx = STEP * f * DIST / (zr * zr)
            if (i and (pow2(minGap / colPx) - 1) != 0) continue
            val rowStride = pow2(minGap / (STEP * f / zr))
            val fog = exp(-zr / FOG)
            // A pixel of the wall about half its pitch across, like an LED panel.
            val sizePx = 0.45f * STEP * f / zr
            var sizeIdx = 0
            while (sizeIdx < SIZES - 1 && SIZE_PX[sizeIdx + 1] <= sizePx) sizeIdx++
            val px = (x - pulse)
            val pulseHere = exp(-px * px / 6f)
            val colPhase = 0.45f * x - 1.1f * t
            val cs = sin(colPhase); val cc = cos(colPhase)
            var j = 0
            while (j <= rowsTotal) {
                val y = j * STEP
                val sy = horizon - f * (y - CAM_Y) / zr
                if (sy < -8f) break
                val wave = 0.5f + 0.5f * (cs * rowCos[j] + cc * rowSin[j])
                var v = 0.2f + wave * wave * wave * 0.65f + pulseHere * rowPulse[j]
                if (hash(i * 92821 + j * 68917 + flareTick) % 61 == 0) v = 1f // a flaring pixel
                v *= rowFade[j] * fog
                val level = (v * LEVELS).toInt().coerceAtMost(LEVELS - 1)
                if (level > 0 && sy <= h + 8f) add(level, sizeIdx, sx, sy)
                // The floor shines it back, dimly, near the foot of the wall.
                if (y < REFLECT) {
                    val rl = (v * LEVELS * 0.3f * (1f - y / REFLECT)).toInt()
                    if (rl > 0) {
                        val ry = horizon + f * (y + CAM_Y) / zr
                        if (ry <= h + 8f) add(rl, sizeIdx, sx, ry)
                    }
                }
                j += rowStride
            }
        }
        for (k in pts.indices) if (count[k] > 0) c.drawPoints(pts[k], 0, count[k], paints[k])
    }

    private var rowSin = FloatArray(0)
    private var rowCos = FloatArray(0)
    private var rowPulse = FloatArray(0)
    private var rowFade = FloatArray(0)

    override val frameMs: Long get() = longArrayOf(100L, 66L, 40L)[look.quality]

    private companion object {
        const val LEVELS = 8
        const val SIZES = 5
        val SIZE_PX = floatArrayOf(2f, 3f, 5f, 7f, 10f)

        const val STEP = 0.2f // world units between pixels of the wall
        const val HEIGHT = 7f
        const val DIST = 12f // from the viewer to the wall
        const val CAM_Y = 1.4f
        const val YAW = 0.95f // radians the view is turned along the wall
        const val NEAR = 0.6f
        const val FOG = 70f
        const val DX_MIN = -9f
        const val DX_MAX = 160f
        const val DRIFT = 0.5f // world units a second
        const val PULSE_SPEED = 9f
        const val REFLECT = 3f
        const val MIN_GAP = 11f

        /** The power of two at or above [v], at least 1. */
        fun pow2(v: Float): Int {
            var p = 1
            while (p < v && p < 1 shl 12) p = p shl 1
            return p
        }

        fun hash(x: Int): Int {
            var h = x * -0x61c88647
            h = h xor (h ushr 15)
            h *= 0x2c1b3c6d
            h = h xor (h ushr 12)
            return h and 0x7FFFFFFF
        }
    }
}
