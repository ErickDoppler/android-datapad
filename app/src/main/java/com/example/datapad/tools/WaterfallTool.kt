package com.example.datapad.tools

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.example.datapad.audio.SpectrumFrame
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolStyle
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The microphone's spectrum over time: one row per moment, newest on top,
 * 20 Hz to 22 kHz across on a log axis, loudness as colour from black through
 * navy and cyan to white.
 *
 * Rows are built on the microphone thread into a pixel ring; drawing copies
 * the ring into a bitmap under the same lock and never hands the live array
 * to anyone.
 *
 * Config: "speed" — frames per row (1, 4, 16: about 11 s, 44 s, 3 min of
 * history at 48 kHz); "floor" — the bottom of a 90 dB colour range.
 */
class WaterfallTool(ctx: ToolContext) : MicTool(ctx) {

    private val lock = Any()
    private val pixels = IntArray(COLS * ROWS) { Color.BLACK }
    private var head = 0 // the row the newest line was written to
    private var rows = 0 // rows written so far, up to ROWS
    private var dirty = true
    private var frameRate = 0f

    // A row accumulates the loudest of [speed] frames before it is laid down.
    private val acc = FloatArray(COLS)
    private var accCount = 0

    private var speedIdx = SPEEDS.indexOf(config().optInt("speed", 1)).coerceAtLeast(0)
    private var floorIdx = FLOORS.indexOf(config().optInt("floor", -110)).coerceAtLeast(0)

    private val lut = buildLut()

    private val bitmap: Bitmap = Bitmap.createBitmap(COLS, ROWS, Bitmap.Config.ARGB_8888)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    override fun onFrame(f: SpectrumFrame) {
        val speed = SPEEDS[speedIdx]
        val lo = FLOORS[floorIdx].toFloat()
        val l = lut
        synchronized(lock) {
            frameRate = f.frameRate
            val n = f.db.size
            for (x in 0 until COLS) {
                // The analyzer's columns resampled to the ring's width (equal by default).
                val v = f.db[x * n / COLS]
                acc[x] = if (accCount == 0) v else max(acc[x], v)
            }
            if (++accCount >= speed) {
                accCount = 0
                // Written upwards through the ring so reading downwards from [head] runs newest to oldest.
                head = (head - 1 + ROWS) % ROWS
                val base = head * COLS
                for (x in 0 until COLS) {
                    val t = ((acc[x] - lo) / RANGE_DB).coerceIn(0f, 1f)
                    pixels[base + x] = l[(t * (l.size - 1)).roundToInt()]
                }
                if (rows < ROWS) rows++
                dirty = true
            }
        }
        super.onFrame(f)
    }

    override fun extraMenuItems() = listOf(
        "speed" to "SPEED: ${spanLabel(SPEEDS[speedIdx], frameRate)}",
        "floor" to "RANGE: ${FLOORS[floorIdx]} TO ${FLOORS[floorIdx] + RANGE_DB.toInt()} dB",
    )

    override fun onExtraMenu(id: String): Boolean = when (id) {
        "speed" -> {
            speedIdx = (speedIdx + 1) % SPEEDS.size
            synchronized(lock) { accCount = 0 }
            saveConfig { put("speed", SPEEDS[speedIdx]) }
            true
        }
        "floor" -> {
            floorIdx = (floorIdx + 1) % FLOORS.size
            saveConfig { put("floor", FLOORS[floorIdx]) }
            true
        }
        else -> false
    }

    private val src = Rect()
    private val dst = RectF()

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val pad = pad(s)
        val top = drawHeader(c, r, s, "WATERFALL")
        val plot = RectF(r.left + pad, top + pad * 0.5f, r.right - pad, r.bottom - pad - s.dim.textSize * 1.2f)
        if (plot.width() < 16f || plot.height() < 16f) return

        val shownRows: Int
        val h: Int
        val fps: Float
        synchronized(lock) {
            if (dirty) {
                bitmap.setPixels(pixels, 0, COLS, 0, 0, COLS, ROWS)
                dirty = false
            }
            shownRows = rows
            h = head
            fps = frameRate
        }
        c.drawRect(plot, s.line)
        if (shownRows > 0) {
            // Rows newest first: [head, ROWS) then [0, head), each row a slice of the plot height.
            val rowH = plot.height() / ROWS
            val first = minOf(ROWS - h, shownRows)
            src.set(0, h, COLS, h + first)
            dst.set(plot.left, plot.top, plot.right, plot.top + first * rowH)
            c.drawBitmap(bitmap, src, dst, paint)
            val rest = shownRows - first
            if (rest > 0) {
                src.set(0, 0, COLS, rest)
                dst.set(plot.left, dst.bottom, plot.right, dst.bottom + rest * rowH)
                c.drawBitmap(bitmap, src, dst, paint)
            }
        }
        val f = frame
        if (f != null) drawFreqAxis(c, plot, s, f)
        // How far back the bottom edge reaches.
        if (fps > 0f) {
            val label = spanLabel(SPEEDS[speedIdx], fps)
            c.drawText(label, plot.right - pad * 0.3f - s.dim.measureText(label), plot.bottom - s.dim.descent() - pad * 0.2f, s.dim)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        bitmap.recycle()
    }

    private fun spanLabel(speed: Int, fps: Float): String {
        if (fps <= 0f) return "x$speed"
        val sec = ROWS * speed / fps
        return if (sec < 100f) String.format(Locale.US, "%.0f s", sec) else String.format(Locale.US, "%.1f min", sec / 60f)
    }

    private companion object {
        const val COLS = 512
        const val ROWS = 256
        const val RANGE_DB = 90f
        val SPEEDS = intArrayOf(1, 4, 16)
        val FLOORS = intArrayOf(-120, -110, -100, -90)

        /** Black, navy, cyan, white: the quiet stays dark, the loud burns. */
        fun buildLut(): IntArray {
            val stops = floatArrayOf(0f, 0.35f, 0.7f, 1f)
            val cols = intArrayOf(0xFF000000.toInt(), 0xFF0A1A6E.toInt(), 0xFF00E5FF.toInt(), 0xFFFFFFFF.toInt())
            return IntArray(256) { i ->
                val t = i / 255f
                var k = 0
                while (k < stops.size - 2 && t > stops[k + 1]) k++
                val u = ((t - stops[k]) / (stops[k + 1] - stops[k])).coerceIn(0f, 1f)
                val a = cols[k]
                val b = cols[k + 1]
                Color.rgb(
                    (Color.red(a) + (Color.red(b) - Color.red(a)) * u).roundToInt(),
                    (Color.green(a) + (Color.green(b) - Color.green(a)) * u).roundToInt(),
                    (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * u).roundToInt(),
                )
            }
        }
    }
}
