package com.example.datapad.saver

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import com.example.datapad.desk.Theme
import kotlin.math.pow

/**
 * A black hole with a turning accretion disk, its far side bent up over the
 * shadow by the hole's gravity. The camera holds a view for a while, then
 * moves to another elevation.
 *
 * The bending is traced once per view by [HoleLens] on a worker thread, at a
 * low resolution scaled up smoothly. A frame then only looks up each disk
 * pixel's spot on a pre-made disk texture, turned by how far that ring has
 * orbited (inner rings faster, as Kepler says): integer arithmetic, no
 * trigonometry.
 */
class HoleSaver(theme: Theme, private val look: SaverConfig.Look = SaverConfig.Look(theme.main)) : Saver {

    /** Width of the traced view in pixels: the detail of the disk and the bending. */
    private val lowW = intArrayOf(140, 200, 280)[look.quality]

    private val bg = theme.background
    private val palette = IntArray(256) { i ->
        val x = Math.sqrt(i / 255.0).toFloat() // a gamma lift: the dim outer disk still shows
        if (x < 0.5f) Theme.mix(bg, theme.main, x * 2f) else Theme.mix(theme.main, Color.WHITE, (x - 0.5f) * 1.6f)
    }
    private val starPaints = Array(3) { k -> Paint().apply { color = Theme.mix(bg, Color.WHITE, 0.35f + 0.3f * k); strokeWidth = 2f + k } }
    private var starPts: Array<FloatArray> = emptyArray()

    /** The disk's look, ring by ring around a full turn: streaks and bands. */
    private val texture = ByteArray(HoleLens.RINGS * HoleLens.TURN).also { tex ->
        val rnd = java.util.Random(3)
        val harm = intArrayOf(2, 5, 11, 23)
        val ph = DoubleArray(harm.size) { rnd.nextDouble() * 2 * Math.PI }
        for (r in 0 until HoleLens.RINGS) {
            val band = 0.85 + 0.15 * Math.sin(r * 0.35 + rnd.nextDouble() * 0.3)
            for (a in 0 until HoleLens.TURN) {
                var v = 0.6
                for ((k, n) in harm.withIndex()) {
                    // Phases drift outward ring by ring: the streaks wind like a spiral.
                    v += 0.16 * Math.sin(2 * Math.PI * n * a / HoleLens.TURN + ph[k] + r * 0.11 * (k + 1))
                }
                tex[r * HoleLens.TURN + a] = (v * band * 255).toInt().coerceIn(0, 255).toByte()
            }
        }
    }

    /** Turns a second of each ring, the inner edge fastest. */
    private val ringSpeed = FloatArray(HoleLens.RINGS) { r ->
        val radius = HoleLens.R_IN + (r + 0.5f) * (HoleLens.R_OUT - HoleLens.R_IN) / HoleLens.RINGS
        INNER_TURNS_PER_S * (HoleLens.R_IN / radius).pow(1.5f)
    }
    private val offset = IntArray(HoleLens.RINGS)

    private class Ready(val view: HoleLens.View, val base: IntArray, val disk: IntArray)

    @Volatile private var ready: Ready? = null
    @Volatile private var pending: Ready? = null
    @Volatile private var released = false
    private var worker: Thread? = null
    private var viewIndex = 0
    private var viewSince = 0L
    private var builtFor = 0L // w shl 32 or h

    private var bitmap: Bitmap? = null
    private var pixels = IntArray(0)
    private val dst = RectF()
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)

    private fun request(w: Int, h: Int, elev: Float) {
        val lw = lowW
        val lh = (lowW * h / w).coerceAtLeast(1)
        worker = Thread({
            val t0 = System.nanoTime()
            val v = HoleLens.build(lw, lh, CAM_R, elev, FOV) { released }
            if (released) return@Thread
            val base = IntArray(lw * lh)
            var n = 0
            for (k in base.indices) when (v.kind[k]) {
                HoleLens.DISK -> n++
                HoleLens.SKY -> base[k] = 0 // see-through: the stars are drawn beneath at full resolution
                else -> base[k] = bg
            }
            val disk = IntArray(n)
            var d = 0
            for (k in base.indices) if (v.kind[k] == HoleLens.DISK) disk[d++] = k
            pending = Ready(v, base, disk)
            Log.i(TAG, "view ${lw}x$lh at $elev deg in ${(System.nanoTime() - t0) / 1_000_000} ms")
        }, "hole-lens").apply { priority = Thread.MIN_PRIORITY; start() }
    }

    override fun draw(c: Canvas, w: Int, h: Int, tMs: Long) {
        val size = (w.toLong() shl 32) or h.toLong()
        if (size != builtFor) {
            // First frame, or the screen turned: trace this view for the new shape.
            builtFor = size
            makeStars(w, h)
            ready = null
            pending = null
            request(w, h, ELEVATIONS[viewIndex])
            viewSince = tMs
        }
        pending?.let { p ->
            pending = null
            ready = p
            viewSince = tMs
        }
        // Time for the next view: trace it now, show it when it is done.
        if (tMs - viewSince > VIEW_MS && worker?.isAlive != true && ready != null) {
            viewIndex = (viewIndex + 1) % ELEVATIONS.size
            viewSince = tMs
            request(w, h, ELEVATIONS[viewIndex])
        }
        for (k in starPts.indices) c.drawPoints(starPts[k], starPaints[k])
        val r = ready ?: return
        val v = r.view
        var bmp = bitmap
        if (bmp == null || bmp.width != v.w || bmp.height != v.h) {
            bmp?.recycle()
            bmp = Bitmap.createBitmap(v.w, v.h, Bitmap.Config.ARGB_8888)
            bitmap = bmp
            pixels = IntArray(v.w * v.h)
        }
        System.arraycopy(r.base, 0, pixels, 0, pixels.size)
        val t = tMs / 1000f * look.speed
        for (k in 0 until HoleLens.RINGS) offset[k] = (t * ringSpeed[k] * HoleLens.TURN).toInt()
        val mask = HoleLens.TURN - 1
        for (k in r.disk) {
            val ring = v.ring[k].toInt()
            val tx = texture[ring * HoleLens.TURN + ((v.angle[k] - offset[ring]) and mask)].toInt() and 0xFF
            pixels[k] = palette[(tx * (v.gain[k].toInt() and 0xFF)) shr 8]
        }
        bmp!!.setPixels(pixels, 0, v.w, 0, 0, v.w, v.h)
        dst.set(0f, 0f, w.toFloat(), h.toFloat())
        c.drawBitmap(bmp, null, dst, smooth)
    }

    /** A fixed starfield at full resolution, in three brightnesses; the shadow and the disk cover it. */
    private fun makeStars(w: Int, h: Int) {
        val rnd = java.util.Random(11)
        val n = (w * h / 9000 * look.density).toInt()
        starPts = Array(3) { k -> FloatArray((n shr k) * 2) { if (it % 2 == 0) rnd.nextFloat() * w else rnd.nextFloat() * h } }
    }

    /** The disk turns slowly: ten frames a second are plenty. */
    override val frameMs: Long get() = longArrayOf(140L, 100L, 66L)[look.quality]

    override fun release() {
        released = true
        bitmap?.recycle()
        bitmap = null
    }

    private companion object {
        const val TAG = "HoleSaver"
        const val LOW_W = 200
        const val CAM_R = 34f
        const val FOV = 64f
        const val INNER_TURNS_PER_S = 0.09f
        const val VIEW_MS = 150_000L
        /** Degrees above the disk for each view in turn: nearly edge-on shows the bending best. */
        val ELEVATIONS = floatArrayOf(6f, 14f, 3f, 26f)
    }
}
