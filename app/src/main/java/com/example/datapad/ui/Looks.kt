package com.example.datapad.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.util.Log
import com.example.datapad.desk.Coolness
import com.example.datapad.desk.Corners
import com.example.datapad.desk.Theme
import java.io.File
import java.util.Random
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Draws what ADD COOLNESS chose: the backdrop under the tools, the frames
 * between areas and the scan lines over everything. The backdrop is rendered
 * once into a bitmap and only drawn again when something about it changes.
 * Main thread.
 */
class Looks(private val context: Context, private val look: Look) {

    // -------------------------------------------------------------- backdrop

    private var backdrop: Bitmap? = null
    private var backdropKey = ""

    fun drawBackdrop(c: Canvas, w: Int, h: Int, t: Theme, cool: Coolness) {
        if (cool.backdrop == Coolness.Backdrop.NONE || w <= 0 || h <= 0) {
            backdrop = null
            backdropKey = ""
            return
        }
        val key = "$w $h ${t.background} ${t.frame} ${cool.backdrop} ${cool.strength} ${cool.picture}"
        if (key != backdropKey) {
            backdropKey = key
            backdrop = render(w, h, t, cool)
        }
        backdrop?.let { c.drawBitmap(it, 0f, 0f, null) }
    }


    private fun render(w: Int, h: Int, t: Theme, cool: Coolness): Bitmap? = try {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(t.background)
        val ink = Theme.mix(t.background, t.frame, cool.strength / 100f)
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            style = Paint.Style.STROKE
            strokeWidth = look.dp(1f)
        }
        val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink }
        when (cool.backdrop) {
            Coolness.Backdrop.GRID -> grid(c, w, h, line)
            Coolness.Backdrop.HEX -> hex(c, w, h, line)
            Coolness.Backdrop.CIRCUIT -> circuit(c, w, h, line, dot)
            Coolness.Backdrop.STARS -> stars(c, w, h, dot)
            Coolness.Backdrop.PICTURE -> picture(c, w, h, cool.strength)
            Coolness.Backdrop.NONE -> {}
        }
        b
    } catch (e: OutOfMemoryError) {
        Log.w(TAG, "no memory for the backdrop: $e")
        null
    }

    private fun grid(c: Canvas, w: Int, h: Int, p: Paint) {
        val step = look.dp(32f)
        var x = step / 2
        while (x < w) { c.drawLine(x, 0f, x, h.toFloat(), p); x += step }
        var y = step / 2
        while (y < h) { c.drawLine(0f, y, w.toFloat(), y, p); y += step }
    }

    private fun hex(c: Canvas, w: Int, h: Int, p: Paint) {
        val r = look.dp(18f)
        val hw = r * sqrt(3f) / 2
        val path = Path()
        var row = 0
        var cy = 0f
        while (cy < h + r) {
            var cx = if (row % 2 == 0) 0f else hw
            while (cx < w + hw) {
                // Three sides each; the neighbours draw the rest.
                path.moveTo(cx - hw, cy - r / 2)
                path.lineTo(cx, cy - r)
                path.lineTo(cx + hw, cy - r / 2)
                path.lineTo(cx + hw, cy + r / 2)
                cx += hw * 2
            }
            cy += r * 1.5f
            row++
        }
        c.drawPath(path, p)
    }

    private fun circuit(c: Canvas, w: Int, h: Int, line: Paint, dot: Paint) {
        val rnd = Random(1984) // the same board every time
        val step = look.dp(14f)
        val tracks = (w.toLong() * h / (step * step * 40)).toInt()
        repeat(tracks) {
            var x = rnd.nextInt(max(1, (w / step).toInt())) * step
            var y = rnd.nextInt(max(1, (h / step).toInt())) * step
            val path = Path()
            path.moveTo(x, y)
            c.drawCircle(x, y, look.dp(2.5f), dot)
            var across = rnd.nextBoolean()
            repeat(2 + rnd.nextInt(3)) {
                val len = (2 + rnd.nextInt(7)) * step * if (rnd.nextBoolean()) 1 else -1
                if (across) x += len else y += len
                path.lineTo(x, y)
                across = !across
            }
            c.drawPath(path, line)
            c.drawCircle(x, y, look.dp(2.5f), line)
        }
    }

    private fun stars(c: Canvas, w: Int, h: Int, dot: Paint) {
        val rnd = Random(2001)
        val n = (w.toLong() * h / 2600).toInt()
        val a = dot.alpha
        repeat(n) {
            val big = rnd.nextInt(40) == 0
            dot.alpha = 60 + rnd.nextInt(196)
            c.drawCircle(rnd.nextFloat() * w, rnd.nextFloat() * h, look.dp(if (big) 1.4f else 0.6f), dot)
        }
        dot.alpha = a
    }

    /** The user's picture, cropped to fill the screen, faded to [strength] percent. */
    private fun picture(c: Canvas, w: Int, h: Int, strength: Int) {
        val file = pictureFile(context)
        if (!file.isFile) return
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= w && bounds.outHeight / (sample * 2) >= h) sample *= 2
        val src = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return
        val scale = max(w.toFloat() / src.width, h.toFloat() / src.height)
        val sw = min(src.width, (w / scale).toInt())
        val sh = min(src.height, (h / scale).toInt())
        val from = Rect((src.width - sw) / 2, (src.height - sh) / 2, (src.width + sw) / 2, (src.height + sh) / 2)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = strength * 255 / 100 }
        c.drawBitmap(src, from, RectF(0f, 0f, w.toFloat(), h.toFloat()), paint)
        src.recycle()
    }

    // ---------------------------------------------------------------- frames

    private val thick = Paint()
    private val baseLine = Paint()
    private val dashes = Path()
    private var dashesFor: FloatArray? = null
    private var corners = FloatArray(0)
    private var cornersFor: List<Corners.Corner>? = null
    private var cornersSize = ""

    /**
     * The borders in [lines] (x0 y0 x1 y1 each) in the chosen style.
     * [found] are the areas' corners, [cw] x [ch] the size of a grid cell.
     */
    fun drawFrames(c: Canvas, lines: FloatArray, found: List<Corners.Corner>, cw: Float, ch: Float, t: Theme, cool: Coolness) {
        thick.set(look.frame)
        thick.color = t.frameLine
        baseLine.set(thick)
        when (cool.frames) {
            Coolness.Frames.NONE -> {}
            Coolness.Frames.LINE -> c.drawLines(lines, baseLine)
            Coolness.Frames.DOUBLE -> {
                thick.strokeCap = Paint.Cap.SQUARE
                thick.strokeWidth = look.dp(5f)
                c.drawLines(lines, thick)
                thick.strokeWidth = look.dp(3f)
                thick.color = t.background
                c.drawLines(lines, thick)
            }
            Coolness.Frames.GLOW -> {
                thick.strokeCap = Paint.Cap.ROUND
                for ((width, alpha) in GLOW) {
                    thick.strokeWidth = look.dp(width)
                    thick.alpha = alpha
                    c.drawLines(lines, thick)
                }
                c.drawLines(lines, baseLine)
            }
            Coolness.Frames.DASHED -> {
                if (dashesFor !== lines) {
                    dashesFor = lines
                    dashes.reset()
                    var i = 0
                    var endX = Float.NaN
                    var endY = Float.NaN
                    while (i + 3 < lines.size) {
                        if (lines[i] != endX || lines[i + 1] != endY) dashes.moveTo(lines[i], lines[i + 1])
                        endX = lines[i + 2]
                        endY = lines[i + 3]
                        dashes.lineTo(endX, endY)
                        i += 4
                    }
                }
                thick.pathEffect = DashPathEffect(floatArrayOf(look.dp(6f), look.dp(5f)), 0f)
                c.drawPath(dashes, thick)
            }
            Coolness.Frames.CORNERS -> {
                val size = "$cw $ch"
                if (cornersFor !== found || cornersSize != size) {
                    cornersFor = found
                    cornersSize = size
                    corners = brackets(found, cw, ch)
                }
                thick.strokeWidth = look.dp(2f)
                thick.strokeCap = Paint.Cap.SQUARE
                thick.color = t.frame
                c.drawLines(corners, thick)
            }
        }
    }

    /** Two short strokes at each corner, just inside the area. */
    private fun brackets(found: List<Corners.Corner>, cw: Float, ch: Float): FloatArray {
        val inset = look.dp(3f)
        val len = look.dp(14f)
        val out = FloatArray(found.size * 8)
        var i = 0
        for (k in found) {
            val x = k.col * cw + k.dx * inset
            val y = k.row * ch + k.dy * inset
            out[i++] = x; out[i++] = y; out[i++] = x + k.dx * len; out[i++] = y
            out[i++] = x; out[i++] = y; out[i++] = x; out[i++] = y + k.dy * len
        }
        return out
    }

    // ------------------------------------------------------------ scan lines

    private val scanPaints = HashMap<Coolness.Scan, Paint>()

    fun drawScanLines(c: Canvas, w: Int, h: Int, cool: Coolness) = drawScanLines(c, RectF(0f, 0f, w.toFloat(), h.toFloat()), cool)

    /** The scan lines over [box]; the caller clips it to the shape of an area. */
    fun drawScanLines(c: Canvas, box: RectF, cool: Coolness) {
        if (cool.scan == Coolness.Scan.OFF) return
        val paint = scanPaints.getOrPut(cool.scan) {
            val scale = max(1, (look.dp(1f) / 3f).toInt())
            val period = cool.scan.period * scale
            val tile = Bitmap.createBitmap(1, period, Bitmap.Config.ARGB_8888)
            for (y in 0 until period / 2) tile.setPixel(0, y, Theme.withAlpha(0, cool.scan.alpha))
            Paint().apply { shader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) }
        }
        c.drawRect(box, paint)
    }

    // ------------------------------------------------------ one area's backdrop

    private class Cached(val key: String, val bitmap: Bitmap?)
    private val areaBackdrops = HashMap<Int, Cached>()

    /**
     * An area's own backdrop over [box]: its background colour and, when it has one, the pattern, rendered once
     * at the size of the box. The caller has clipped to the area's shape. [picture] is the desktop's picture counter.
     */
    fun drawAreaBackdrop(c: Canvas, areaId: Int, box: RectF, t: Theme, cool: Coolness, picture: Int) {
        c.drawColor(t.background)
        if (cool.backdrop == Coolness.Backdrop.NONE) { areaBackdrops.remove(areaId); return }
        val w = box.width().toInt()
        val h = box.height().toInt()
        if (w <= 0 || h <= 0) return
        val key = "$w $h ${t.background} ${t.frame} ${cool.backdrop} ${cool.strength} $picture"
        var cached = areaBackdrops[areaId]
        if (cached == null || cached.key != key) {
            cached = Cached(key, render(w, h, t, cool))
            areaBackdrops[areaId] = cached
        }
        cached.bitmap?.let { c.drawBitmap(it, box.left, box.top, null) }
    }

    /** Lets go of the backdrops of areas that no longer have one of their own. */
    fun keepAreaBackdrops(ids: Set<Int>) {
        areaBackdrops.keys.retainAll(ids)
    }

    companion object {
        private const val TAG = "Looks"
        private val GLOW = listOf(11f to 28, 7f to 48, 3.5f to 90)

        /** The user's chosen picture, a copy in the datapad's own storage (so ZZZ wipes it). */
        fun pictureFile(context: Context) = File(context.filesDir, "background.img")
    }
}
