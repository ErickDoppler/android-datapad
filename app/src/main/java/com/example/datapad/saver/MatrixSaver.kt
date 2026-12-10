package com.example.datapad.saver

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import com.example.datapad.desk.Theme
import kotlin.math.floor

/**
 * Code rain: streams of glyphs falling down columns, each with its own speed
 * and length, a bright head and a trail that fades behind it; glyphs in the
 * trail flicker to others now and then.
 *
 * Every frame is computed from the time alone: the head of a column is at
 * `(t * speed + phase) mod period`. Glyphs come from an alpha atlas drawn
 * once, so a frame is only bitmap copies, never text layout.
 */
class MatrixSaver(theme: Theme, density: Float, private val look: SaverConfig.Look = SaverConfig.Look(theme.main)) : Saver {

    // More density means smaller cells, so more columns of rain.
    private val cell = (18 * density / look.density).toInt().coerceAtLeast(8)
    private val atlas: Bitmap
    private val trail = Paint(Paint.FILTER_BITMAP_FLAG)
    private val head = Paint(Paint.FILTER_BITMAP_FLAG)
    private val main = theme.main
    private val src = Rect()
    private val dst = RectF()

    private var cols = 0
    private var rows = 0
    private var speed = FloatArray(0) // rows per second
    private var length = IntArray(0)
    private var period = FloatArray(0) // rows from one head to the next
    private var phase = FloatArray(0)

    init {
        // One row of glyphs, white on transparent; drawn tinted by the paint.
        atlas = Bitmap.createBitmap(cell * GLYPHS.length, cell, Bitmap.Config.ALPHA_8)
        val c = Canvas(atlas)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textSize = cell * 0.82f
        }
        val base = cell / 2f - (p.ascent() + p.descent()) / 2
        for ((i, g) in GLYPHS.withIndex()) {
            val s = g.toString()
            c.drawText(s, i * cell + (cell - p.measureText(s)) / 2, base, p)
        }
        head.color = Theme.mix(main, Color.WHITE, 0.75f)
        trail.color = main
    }

    private fun layout(w: Int, h: Int) {
        cols = (w + cell - 1) / cell
        rows = (h + cell - 1) / cell
        val rnd = java.util.Random(7)
        speed = FloatArray(cols) { (4f + rnd.nextFloat() * 8f) * look.speed }
        length = IntArray(cols) { 5 + rnd.nextInt((rows * 0.6f).toInt().coerceAtLeast(4)) }
        period = FloatArray(cols) { rows + length[it] + rnd.nextInt(rows.coerceAtLeast(1)).toFloat() }
        phase = FloatArray(cols) { rnd.nextFloat() * period[it] }
    }

    override fun draw(c: Canvas, w: Int, h: Int, tMs: Long) {
        if ((w + cell - 1) / cell != cols || (h + cell - 1) / cell != rows) layout(w, h)
        val t = tMs / 1000f
        val n = GLYPHS.length
        for (col in 0 until cols) {
            val pos = (t * speed[col] + phase[col]) % period[col]
            val headRow = floor(pos).toInt()

            val len = length[col]
            for (k in 0 until len) {
                val row = headRow - k
                if (row < 0) break
                if (row >= rows) continue
                // Each cell keeps a glyph for a while of its own, then takes another.
                val cellSeed = col * 7919 + row * 104729
                val hold = 400 + (hash(cellSeed) and 1023)
                val g = hash(cellSeed + (tMs / hold).toInt() * 31) % n
                src.set(g * cell, 0, g * cell + cell, cell)
                dst.set((col * cell).toFloat(), (row * cell).toFloat(), (col * cell + cell).toFloat(), (row * cell + cell).toFloat())
                if (k == 0) {
                    c.drawBitmap(atlas, src, dst, head)
                } else {
                    // Fades with distance from the head; the rain moves a whole cell at a time.
                    val f = 1f - (k - 0.5f) / len
                    trail.alpha =(255 * f * f).toInt().coerceIn(0, 255)
                    if (trail.alpha > 6) c.drawBitmap(atlas, src, dst, trail)
                }
            }
        }
    }

    /** The rain steps a whole cell at a time, so frames between steps would show nothing new. */
    override val frameMs: Long get() = longArrayOf(130L, 80L, 50L)[look.quality]

    override fun release() {
        atlas.recycle()
    }

    private companion object {
        /** Half-width katakana, digits and a few symbols; the monospace font has, or falls back to, them all. */
        const val GLYPHS = "ｱｲｳｴｵｶｷｸｹｺｻｼｽｾｿﾀﾁﾂﾃﾄﾅﾆﾇﾈﾉﾊﾋﾌﾍﾎﾏﾐﾑﾒﾓﾔﾕﾖﾗﾘﾙﾚﾛﾜｦﾝ0123456789Z:.=*+-<>|"

        fun hash(x: Int): Int {
            var h = x * -0x61c88647
            h = h xor (h ushr 15)
            h *= 0x2c1b3c6d
            h = h xor (h ushr 12)
            return h and 0x7FFFFFFF
        }
    }
}
