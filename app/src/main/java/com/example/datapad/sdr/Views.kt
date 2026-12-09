package com.example.datapad.sdr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Where a view keeps its display options between runs: whatever its area (or the full radio) stores them in. */
interface Opts {
    fun int(key: String, default: Int): Int
    fun put(key: String, value: Int)
}

/**
 * One part of the radio's face. The four areas (spectrum, waterfall,
 * frequency, parameters) each show one, and the full radio shows all four in
 * one panel: so a view draws into whatever rectangle it is given and knows
 * nothing of areas. Drawing is on the main thread; [frame] arrives on the
 * receiver's thread.
 */
abstract class SdrView(protected val rx: SdrReceiver, protected val opts: Opts) {

    abstract val title: String

    abstract fun draw(c: Canvas, r: RectF, s: ToolStyle)

    /** A finger in the view; true from DRAG_START to take the drag. */
    open fun touch(kind: TouchKind, x: Float, y: Float): Boolean = false

    /** Display options, as (id, label) for the context menu. */
    open fun menu(): List<Pair<String, String>> = emptyList()

    /** True to keep the menu open (an option that cycles). */
    open fun onMenu(id: String): Boolean = false

    open fun frame(f: SdrFrame) {}

    open fun close() {}

    /** The shared top line: the title on the left, SIMULATED (or what is wrong) on the right. */
    protected fun header(c: Canvas, r: RectF, s: ToolStyle, extra: String = ""): Float {
        val pad = s.text.textSize * 0.5f
        val y = r.top + pad - s.dim.ascent()
        val left = title + if (extra.isNotEmpty()) "  $extra" else ""
        val note = caption()
        // In a narrow area the title matters more than the caption, unless something is wrong.
        val room = r.width() - pad * 3
        val both = s.dim.measureText(left) + s.dim.measureText(note) <= room
        val wrong = rx.status == SdrReceiver.Status.ERROR
        if (both || !wrong) c.drawText(left, r.left + pad, y, s.dim)
        if (note.isNotEmpty() && (both || wrong)) {
            val w = s.dim.measureText(note)
            c.drawText(note, r.right - pad - w, y, if (rx.simulatedNow) s.text else s.dim)
        }
        return r.top + pad + s.dim.fontSpacing
    }

    /** SIMULATED whenever the picture is not from a real radio; never left off. */
    protected fun caption(): String = when {
        rx.status == SdrReceiver.Status.ERROR -> rx.problem
        rx.status == SdrReceiver.Status.CONNECTING -> "CONNECTING..."
        rx.status == SdrReceiver.Status.OFF -> "RADIO OFF"
        rx.simulatedNow -> "SIMULATED"
        else -> ""
    }

    protected fun centered(p: Paint, cy: Float) = cy - (p.ascent() + p.descent()) / 2

    protected fun mhz(hz: Long): String = String.format(Locale.US, "%.3f", hz / 1e6)

    /** The share of the band shown: the bins [lo, hi) around the tuned channel at [zoom] times. */
    protected fun window(f: SdrFrame, zoom: Int): Pair<Float, Float> {
        val n = f.db.size
        val span = n.toFloat() / zoom
        val tuned = n / 2f + (f.tunedHz - f.centerHz) * n.toFloat() / f.rateHz
        val lo = (tuned - span / 2).coerceIn(0f, n - span)
        return lo to lo + span
    }

    /** The frequency under pixel [x] of a plot [left]..[right] showing the window [lo, hi). */
    protected fun freqAt(f: SdrFrame, lo: Float, hi: Float, left: Float, right: Float, x: Float): Long {
        val n = f.db.size
        val bin = lo + (hi - lo) * ((x - left) / (right - left)).coerceIn(0f, 1f)
        return f.centerHz + ((bin - n / 2f) * f.rateHz / n).toLong()
    }

    /** What a tap on a spectrum tunes to: a channel's worth, so it lands on the grid stations keep to. */
    protected fun snap(hz: Long, mode: Mode): Long {
        val step = when (mode) { Mode.WFM -> 50_000L; Mode.NFM -> 5_000L; Mode.AM -> 1_000L; else -> 100L }
        return (hz + step / 2) / step * step
    }

    companion object {
        val TRACE_COLORS = intArrayOf(0xFF00E5FF.toInt(), 0xFF39FF14.toInt(), 0xFFFFB000.toInt(), 0xFFFF2A6D.toInt(), 0xFFFFFFFF.toInt())
        val TRACE_NAMES = arrayOf("CYAN", "GREEN", "AMBER", "MAGENTA", "WHITE")
    }
}

// ---------------------------------------------------------------- spectrum

/** The band as a line: how loud each frequency is, now, with an optional memory of the highest. */
class FftView(rx: SdrReceiver, opts: Opts) : SdrView(rx, opts) {

    override val title = "SPECTRUM"

    private val lock = Any()
    private var avg = FloatArray(SdrReceiver.FFT_SIZE) { -120f }
    private var peak = FloatArray(SdrReceiver.FFT_SIZE) { -120f }
    @Volatile private var latest: SdrFrame? = null

    private var color = opts.int("color", 0).coerceIn(0, TRACE_COLORS.size - 1)
    private var peaks = opts.int("peaks", 1) != 0
    private var fill = opts.int("fill", 1) != 0
    private var smooth = opts.int("avg", 1).coerceIn(0, SMOOTH.size - 1)
    private var range = opts.int("range", 1).coerceIn(0, RANGES.size - 1)
    private var zoom = opts.int("zoom", 0).coerceIn(0, ZOOMS.size - 1)

    private val plot = RectF()
    private var wLo = 0f
    private var wHi = 1f
    private val path = Path()
    private val trace = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f }
    private val area = Paint().apply { style = Paint.Style.FILL }
    private val band = Paint().apply { style = Paint.Style.FILL }
    private val grid = Paint().apply { strokeWidth = 1f }
    private val peakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f }

    override fun frame(f: SdrFrame) {
        synchronized(lock) {
            val k = SMOOTH[smooth]
            for (i in avg.indices) {
                avg[i] += (f.db[i] - avg[i]) * k
                // The peak falls slowly, so what came and went stays in view for a while.
                peak[i] = max(f.db[i], peak[i] - 0.4f)
            }
            latest = f
        }
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val f = if (rx.status == SdrReceiver.Status.ON) latest ?: rx.lastFrame else null
        val top = header(c, r, s, if (ZOOMS[zoom] > 1) "x${ZOOMS[zoom]}" else "")
        val pad = s.text.textSize * 0.5f
        val labelH = s.dim.fontSpacing
        plot.set(r.left + pad * 1.5f + s.dim.measureText("-100"), top + pad * 0.3f + labelH * 0.5f, r.right - pad, r.bottom - pad - labelH)
        if (plot.width() < 20f || plot.height() < 20f) return
        val (hiDb, loDb) = RANGES[range]
        val col = TRACE_COLORS[color]
        grid.color = s.line.color
        grid.alpha = 70
        // Level lines every 20 dB.
        var db = (hiDb / 20) * 20
        while (db > loDb) {
            val y = plot.top + (hiDb - db).toFloat() / (hiDb - loDb) * plot.height()
            if (db < hiDb) c.drawLine(plot.left, y, plot.right, y, grid)
            val t = "$db"
            c.drawText(t, plot.left - pad * 0.4f - s.dim.measureText(t), y - s.dim.ascent() / 2 - s.dim.descent() / 2, s.dim)
            db -= 20
        }
        c.drawRect(plot, s.line)
        if (f == null) {
            val t = "WAITING FOR THE RADIO"
            c.drawText(t, plot.centerX() - s.dim.measureText(t) / 2, plot.centerY(), s.dim)
            return
        }
        val (lo, hi) = window(f, ZOOMS[zoom])
        wLo = lo; wHi = hi
        // Frequency marks, as many as the labels leave room for (at most five).
        val ticks = ((plot.width() / (s.dim.measureText("000.000") * 1.5f)).toInt() - 1).coerceIn(1, 4)
        for (i in 0..ticks) {
            val x = plot.left + plot.width() * i / ticks
            if (i in 1 until ticks) c.drawLine(x, plot.top, x, plot.bottom, grid)
            val t = mhz(freqAt(f, lo, hi, plot.left, plot.right, x))
            val w = s.dim.measureText(t)
            c.drawText(t, (x - w / 2).coerceIn(plot.left, plot.right - w), r.bottom - pad * 0.6f - s.dim.descent(), s.dim)
        }
        // The channel being listened to.
        val perBin = plot.width() / (hi - lo)
        val tunedBin = f.db.size / 2f + (f.tunedHz - f.centerHz) * f.db.size.toFloat() / f.rateHz
        val tx = plot.left + (tunedBin - lo) * perBin
        val half = f.bandwidthHz / 2f * f.db.size / f.rateHz * perBin
        band.color = col
        band.alpha = 40
        c.save()
        c.clipRect(plot)
        c.drawRect(max(plot.left, tx - half), plot.top, min(plot.right, tx + half), plot.bottom, band)
        grid.color = col
        grid.alpha = 200
        c.drawLine(tx, plot.top, tx, plot.bottom, grid)

        synchronized(lock) {
            line(avg, lo, hi, loDb, hiDb)
            if (fill) {
                val fillPath = Path(path)
                fillPath.lineTo(plot.right, plot.bottom)
                fillPath.lineTo(plot.left, plot.bottom)
                fillPath.close()
                area.color = col
                area.alpha = 50
                c.drawPath(fillPath, area)
            }
            trace.color = col
            c.drawPath(path, trace)
            if (peaks) {
                line(peak, lo, hi, loDb, hiDb)
                peakPaint.color = Color.WHITE
                peakPaint.alpha = 160
                c.drawPath(path, peakPaint)
            }
        }
        c.restore()
    }

    /** Fills [path] with [v] over the window, one point every other pixel, keeping the loudest bin under each. */
    private fun line(v: FloatArray, lo: Float, hi: Float, loDb: Int, hiDb: Int) {
        path.rewind()
        val w = plot.width()
        val step = 2f
        var x = 0f
        var first = true
        while (x <= w) {
            val a = lo + (hi - lo) * x / w
            val b = lo + (hi - lo) * min(x + step, w) / w
            val i0 = a.toInt().coerceIn(0, v.size - 1)
            val i1 = max(i0, (Math.ceil(b.toDouble()).toInt() - 1)).coerceIn(0, v.size - 1)
            var m = v[i0]
            for (i in i0 + 1..i1) if (v[i] > m) m = v[i]
            val y = plot.top + ((hiDb - m) / (hiDb - loDb)).coerceIn(0f, 1f) * plot.height()
            if (first) { path.moveTo(plot.left + x, y); first = false } else path.lineTo(plot.left + x, y)
            x += step
        }
    }

    override fun touch(kind: TouchKind, x: Float, y: Float): Boolean {
        val f = latest ?: rx.lastFrame ?: return false
        when (kind) {
            TouchKind.TAP, TouchKind.DRAG -> if (plot.width() > 0 && x >= plot.left - 1 && x <= plot.right + 1) {
                rx.tune(snap(freqAt(f, wLo, wHi, plot.left, plot.right, x), rx.settings.mode))
            }
            TouchKind.DRAG_START -> return plot.contains(x, y)
            TouchKind.DRAG_END -> Unit
        }
        return true
    }

    override fun menu() = listOf(
        "color" to "COLOR: ${TRACE_NAMES[color]}",
        "peaks" to "PEAKS: ${if (peaks) "ON" else "OFF"}",
        "fill" to "FILL: ${if (fill) "ON" else "OFF"}",
        "avg" to "AVERAGE: ${SMOOTH_NAMES[smooth]}",
        "range" to "RANGE: ${RANGES[range].second} TO ${RANGES[range].first} dB",
        "zoom" to "ZOOM: x${ZOOMS[zoom]}",
    )

    override fun onMenu(id: String): Boolean {
        when (id) {
            "color" -> { color = (color + 1) % TRACE_COLORS.size; opts.put("color", color) }
            "peaks" -> { peaks = !peaks; opts.put("peaks", if (peaks) 1 else 0); synchronized(lock) { peak.fill(-120f) } }
            "fill" -> { fill = !fill; opts.put("fill", if (fill) 1 else 0) }
            "avg" -> { smooth = (smooth + 1) % SMOOTH.size; opts.put("avg", smooth) }
            "range" -> { range = (range + 1) % RANGES.size; opts.put("range", range) }
            "zoom" -> { zoom = (zoom + 1) % ZOOMS.size; opts.put("zoom", zoom) }
            else -> return false
        }
        return true
    }

    private companion object {
        val SMOOTH = floatArrayOf(1f, 0.5f, 0.2f)
        val SMOOTH_NAMES = arrayOf("OFF", "LIGHT", "HEAVY")
        /** Top and bottom of the level scale, in dB. */
        val RANGES = arrayOf(0 to -80, 0 to -100, -20 to -100, -30 to -90)
        val ZOOMS = intArrayOf(1, 2, 4, 8)
    }
}

// --------------------------------------------------------------- waterfall

/** The band over time: a row per moment, newest on top, loudness as colour. */
class WaterfallView(rx: SdrReceiver, opts: Opts) : SdrView(rx, opts) {

    override val title = "WATERFALL"

    private val lock = Any()
    private val db = FloatArray(COLS * ROWS) { -120f }
    private var head = 0
    private var rows = 0
    private var dirty = true
    private val acc = FloatArray(COLS)
    private var accCount = 0
    @Volatile private var latest: SdrFrame? = null

    private var palette = opts.int("palette", 0).coerceIn(0, PALETTES.size - 1)
    private var speed = opts.int("speed", 0).coerceIn(0, SPEEDS.size - 1)
    private var zoom = opts.int("zoom", 0).coerceIn(0, ZOOMS.size - 1)
    private var floor = opts.int("floor", 1).coerceIn(0, FLOORS.size - 1)
    private var span = opts.int("span", 1).coerceIn(0, SPANS.size - 1)

    private var lut = lut(palette)
    private val pixels = IntArray(COLS * ROWS)
    private val bitmap = Bitmap.createBitmap(COLS, ROWS, Bitmap.Config.ARGB_8888)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val src = android.graphics.Rect()
    private val dst = RectF()
    private val plot = RectF()
    private var wLo = 0f
    private var wHi = 1f

    override fun frame(f: SdrFrame) {
        synchronized(lock) {
            latest = f
            val (lo, hi) = window(f, ZOOMS[zoom])
            for (x in 0 until COLS) {
                // The window's bins resampled to the row's width, the loudest where several meet.
                val a = lo + (hi - lo) * x / COLS
                val b = lo + (hi - lo) * (x + 1) / COLS
                val i0 = a.toInt().coerceIn(0, f.db.size - 1)
                val i1 = max(i0, Math.ceil(b.toDouble()).toInt() - 1).coerceIn(0, f.db.size - 1)
                var m = f.db[i0]
                for (i in i0 + 1..i1) if (f.db[i] > m) m = f.db[i]
                acc[x] = if (accCount == 0) m else max(acc[x], m)
            }
            if (++accCount >= SPEEDS[speed]) {
                accCount = 0
                head = (head - 1 + ROWS) % ROWS
                System.arraycopy(acc, 0, db, head * COLS, COLS)
                if (rows < ROWS) rows++
                dirty = true
            }
        }
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val top = header(c, r, s, if (ZOOMS[zoom] > 1) "x${ZOOMS[zoom]}" else "")
        val pad = s.text.textSize * 0.5f
        plot.set(r.left + pad, top + pad * 0.3f, r.right - pad, r.bottom - pad)
        if (plot.width() < 20f || plot.height() < 20f) return
        val shown: Int
        val h: Int
        synchronized(lock) {
            if (dirty) {
                val lo = FLOORS[floor].toFloat()
                val sp = SPANS[span].toFloat()
                val l = lut
                for (i in pixels.indices) {
                    val t = ((db[i] - lo) / sp).coerceIn(0f, 1f)
                    pixels[i] = l[(t * (l.size - 1)).roundToInt()]
                }
                bitmap.setPixels(pixels, 0, COLS, 0, 0, COLS, ROWS)
                dirty = false
            }
            shown = rows
            h = head
        }
        c.drawRect(plot, s.line)
        if (shown > 0) {
            val rowH = plot.height() / ROWS
            val first = min(ROWS - h, shown)
            src.set(0, h, COLS, h + first)
            dst.set(plot.left, plot.top, plot.right, plot.top + first * rowH)
            c.drawBitmap(bitmap, src, dst, paint)
            val rest = shown - first
            if (rest > 0) {
                src.set(0, 0, COLS, rest)
                dst.set(plot.left, dst.bottom, plot.right, dst.bottom + rest * rowH)
                c.drawBitmap(bitmap, src, dst, paint)
            }
        }
        // The tuned channel, as a mark on the top edge.
        val f = latest ?: rx.lastFrame
        if (f != null) {
            val (lo, hi) = window(f, ZOOMS[zoom])
            wLo = lo; wHi = hi
            val tunedBin = f.db.size / 2f + (f.tunedHz - f.centerHz) * f.db.size.toFloat() / f.rateHz
            val x = plot.left + (tunedBin - lo) / (hi - lo) * plot.width()
            val m = Paint(s.text).apply { strokeWidth = 2f }
            c.drawLine(x, plot.top, x, plot.top + s.text.textSize, m)
        }
    }

    override fun touch(kind: TouchKind, x: Float, y: Float): Boolean {
        val f = latest ?: rx.lastFrame ?: return false
        when (kind) {
            TouchKind.TAP, TouchKind.DRAG -> if (x >= plot.left - 1 && x <= plot.right + 1) {
                rx.tune(snap(freqAt(f, wLo, wHi, plot.left, plot.right, x), rx.settings.mode))
            }
            TouchKind.DRAG_START -> return plot.contains(x, y)
            TouchKind.DRAG_END -> Unit
        }
        return true
    }

    override fun menu() = listOf(
        "palette" to "COLORS: ${PALETTES[palette].first}",
        "speed" to "SPEED: ${SPEED_NAMES[speed]}",
        "zoom" to "ZOOM: x${ZOOMS[zoom]}",
        "floor" to "FLOOR: ${FLOORS[floor]} dB",
        "span" to "CONTRAST: ${SPANS[span]} dB",
    )

    override fun onMenu(id: String): Boolean {
        when (id) {
            "palette" -> { palette = (palette + 1) % PALETTES.size; opts.put("palette", palette); synchronized(lock) { lut = lut(palette); dirty = true } }
            "speed" -> { speed = (speed + 1) % SPEEDS.size; opts.put("speed", speed); synchronized(lock) { accCount = 0 } }
            "zoom" -> {
                zoom = (zoom + 1) % ZOOMS.size
                opts.put("zoom", zoom)
                // Rows laid down at another zoom would not line up with new ones.
                synchronized(lock) { rows = 0; accCount = 0; db.fill(-120f); dirty = true }
            }
            "floor" -> { floor = (floor + 1) % FLOORS.size; opts.put("floor", floor); synchronized(lock) { dirty = true } }
            "span" -> { span = (span + 1) % SPANS.size; opts.put("span", span); synchronized(lock) { dirty = true } }
            else -> return false
        }
        return true
    }

    override fun close() {
        bitmap.recycle()
    }

    private companion object {
        const val COLS = 512
        const val ROWS = 200
        val SPEEDS = intArrayOf(1, 2, 4, 8)
        val SPEED_NAMES = arrayOf("FAST", "NORMAL", "SLOW", "SLOWEST")
        val ZOOMS = intArrayOf(1, 2, 4, 8)
        val FLOORS = intArrayOf(-110, -100, -90, -80, -70)
        val SPANS = intArrayOf(40, 60, 80)

        val PALETTES = listOf(
            "FIRE" to intArrayOf(0xFF000000.toInt(), 0xFF5A0A00.toInt(), 0xFFE02000.toInt(), 0xFFFFC000.toInt(), 0xFFFFFFFF.toInt()),
            "ICE" to intArrayOf(0xFF000000.toInt(), 0xFF0A1A6E.toInt(), 0xFF00A0E0.toInt(), 0xFF00E5FF.toInt(), 0xFFFFFFFF.toInt()),
            "GREEN" to intArrayOf(0xFF000000.toInt(), 0xFF003A10.toInt(), 0xFF00A030.toInt(), 0xFF39FF14.toInt(), 0xFFE8FFE0.toInt()),
            "GRAY" to intArrayOf(0xFF000000.toInt(), 0xFF404040.toInt(), 0xFF909090.toInt(), 0xFFD0D0D0.toInt(), 0xFFFFFFFF.toInt()),
        )

        /** [palette]'s colours spread over 256 steps. */
        fun lut(palette: Int): IntArray {
            val cols = PALETTES[palette].second
            return IntArray(256) { i ->
                val t = i / 255f * (cols.size - 1)
                val k = min(t.toInt(), cols.size - 2)
                val u = t - k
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

// --------------------------------------------------------------- frequency

/**
 * The frequency in ten digits (MHz . kHz . Hz): the top of a digit adds one at
 * its place, the bottom takes one away, and a drag up or down on it winds it.
 * Under them, the squelch switch and a meter that sets the squelch level when
 * touched, and the volume.
 */
class FreqView(rx: SdrReceiver, opts: Opts) : SdrView(rx, opts) {

    override val title = "FREQUENCY"

    private val digits = Array(DIGITS) { RectF() }
    private val sqlBox = RectF()
    private val meter = RectF()
    private val vol = RectF()
    private val digitPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint().apply { style = Paint.Style.FILL }

    private var dragDigit = -1
    private var dragFrom = 0L
    private var dragY = 0f
    private var dragStep = 1f
    private var dragVol = false
    private var dragMeter = false
    private var preset = opts.int("preset", 0).coerceIn(0, PRESETS.size - 1)

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val st = rx.settings
        val top = header(c, r, s, "${st.mode.label} ${bw(st.bandwidthHz)}")
        val pad = s.text.textSize * 0.5f
        val rowH = s.text.fontSpacing * 2.3f
        val digitsBottom = r.bottom - pad - rowH - pad * 0.5f
        val boxH = (digitsBottom - top).coerceAtLeast(10f)
        // Ten digits and two points; the point is half a digit wide.
        val boxW = min(boxH * 0.7f, (r.width() - pad * 2) / (DIGITS + 1.0f))
        val total = boxW * DIGITS + boxW * 0.5f * 2
        var x = r.left + (r.width() - total) / 2
        digitPaint.set(s.big)
        digitPaint.textSize = boxH * 0.78f
        digitPaint.textAlign = Paint.Align.CENTER
        // On a narrow area the width, not the height, limits how big a digit can be.
        val glyphW = digitPaint.measureText("0")
        if (glyphW > boxW * 0.85f) digitPaint.textSize *= boxW * 0.85f / glyphW
        val f = st.freqHz
        val text = String.format(Locale.US, "%010d", f)
        var leading = true
        for (i in 0 until DIGITS) {
            if (i == 4 || i == 7) x += boxW * 0.5f
            digits[i].set(x, top, x + boxW, top + boxH)
            val ch = text[i]
            if (ch != '0' || i >= 3) leading = false
            digitPaint.alpha = if (leading) 60 else 255
            c.drawText(ch.toString(), x + boxW / 2, centered(digitPaint, top + boxH / 2), digitPaint)
            if (i == 3 || i == 6) {
                digitPaint.alpha = 255
                c.drawText(".", x + boxW + boxW * 0.25f, centered(digitPaint, top + boxH / 2) + boxH * 0.08f, digitPaint)
            }
            x += boxW
        }
        digitPaint.alpha = 255

        // SQL, the meter, the volume.
        val y0 = r.bottom - pad - rowH
        val boxS = rowH * 0.55f
        sqlBox.set(r.left + pad, y0, r.left + pad + s.text.measureText("SQL") + boxS + pad * 2, y0 + rowH)
        val cy = y0 + rowH * 0.62f
        c.drawRect(sqlBox.left, cy - boxS / 2, sqlBox.left + boxS, cy + boxS / 2, s.line)
        if (st.squelchOn) {
            fillPaint.color = s.fill.color
            c.drawRect(sqlBox.left + boxS * 0.2f, cy - boxS * 0.3f, sqlBox.left + boxS * 0.8f, cy + boxS * 0.3f, fillPaint)
        }
        c.drawText("SQL", sqlBox.left + boxS + pad, centered(s.text, cy), s.text)

        val volW = max(r.width() * 0.28f, s.dim.measureText("VOL 100") + pad * 4)
        vol.set(r.right - pad - volW, y0, r.right - pad, y0 + rowH)
        meter.set(sqlBox.right + pad, y0, vol.left - pad, y0 + rowH)
        drawMeter(c, s, st)
        drawVolume(c, s, st)
    }

    private fun drawMeter(c: Canvas, s: ToolStyle, st: SdrReceiver.Settings) {
        if (meter.width() < 10f) return
        val on = rx.status == SdrReceiver.Status.ON
        val level = (rx.lastFrame?.levelDb ?: -120f).takeIf { on } ?: -120f
        val bar = RectF(meter.left, meter.top + meter.height() * 0.55f, meter.right, meter.bottom - meter.height() * 0.1f)
        c.drawRect(bar, s.line)
        val x = bar.left + bar.width() * ((level + 100f) / 100f).coerceIn(0f, 1f)
        fillPaint.color = s.fill.color
        fillPaint.alpha = if (rx.lastFrame?.open != false) 255 else 90
        c.drawRect(bar.left, bar.top, x, bar.bottom, fillPaint)
        // The squelch level, a tick across the bar.
        val sx = bar.left + bar.width() * ((st.squelchDb + 100f) / 100f).coerceIn(0f, 1f)
        val p = Paint(s.text).apply { strokeWidth = 3f; alpha = if (st.squelchOn) 255 else 110 }
        c.drawLine(sx, meter.top + meter.height() * 0.1f, sx, meter.bottom - meter.height() * 0.1f, p)
        val t = if (on) "${level.roundToInt()} dB" else "OFF"
        c.drawText(t, bar.left, meter.top - s.dim.ascent(), s.dim)
    }

    private fun drawVolume(c: Canvas, s: ToolStyle, st: SdrReceiver.Settings) {
        val bar = RectF(vol.left, vol.top + vol.height() * 0.62f, vol.right, vol.top + vol.height() * 0.78f)
        c.drawRect(bar, s.line)
        fillPaint.color = s.fill.color
        fillPaint.alpha = 255
        val x = bar.left + bar.width() * st.volume / 100f
        c.drawRect(bar.left, bar.top, x, bar.bottom, fillPaint)
        c.drawCircle(x, bar.centerY(), vol.height() * 0.17f, fillPaint)
        c.drawText("VOL ${st.volume}", vol.left, vol.top - s.dim.ascent(), s.dim)
    }

    override fun touch(kind: TouchKind, x: Float, y: Float): Boolean {
        when (kind) {
            TouchKind.TAP -> {
                val d = digitAt(x, y)
                when {
                    d >= 0 -> nudge(d, if (y < digits[d].centerY()) 1 else -1)
                    sqlBox.contains(x, y) -> rx.update { it.copy(squelchOn = !it.squelchOn) }
                    meter.contains(x, y) -> setSquelch(x)
                    vol.contains(x, y) -> setVolume(x)
                }
            }
            TouchKind.DRAG_START -> {
                dragDigit = digitAt(x, y)
                dragVol = dragDigit < 0 && vol.contains(x, y)
                dragMeter = dragDigit < 0 && !dragVol && meter.contains(x, y)
                if (dragDigit >= 0) {
                    dragFrom = rx.settings.freqHz
                    dragY = y
                    dragStep = digits[dragDigit].height() * 0.5f
                }
                return dragDigit >= 0 || dragVol || dragMeter
            }
            TouchKind.DRAG -> when {
                dragDigit >= 0 -> {
                    val steps = ((dragY - y) / dragStep).toInt()
                    rx.tune(dragFrom + steps * place(dragDigit))
                }
                dragVol -> setVolume(x)
                dragMeter -> setSquelch(x)
            }
            TouchKind.DRAG_END -> { dragDigit = -1; dragVol = false; dragMeter = false }
        }
        return true
    }

    private fun digitAt(x: Float, y: Float): Int {
        for (i in digits.indices) {
            val d = digits[i]
            if (x >= d.left - d.width() * 0.1f && x <= d.right + d.width() * 0.1f && y >= d.top && y <= d.bottom) return i
        }
        return -1
    }

    private fun place(i: Int): Long {
        var p = 1L
        repeat(DIGITS - 1 - i) { p *= 10 }
        return p
    }

    private fun nudge(i: Int, dir: Int) = rx.tune(rx.settings.freqHz + dir * place(i))

    private fun setVolume(x: Float) {
        val v = ((x - vol.left) / vol.width() * 100f).roundToInt().coerceIn(0, 100)
        rx.update { it.copy(volume = v) }
    }

    private fun setSquelch(x: Float) {
        val v = (((x - meter.left) / meter.width()) * 100f - 100f).roundToInt().coerceIn(-100, 0)
        rx.update { it.copy(squelchDb = v) }
    }

    override fun menu() = listOf("preset" to "PRESET: ${PRESETS[preset].name}")

    override fun onMenu(id: String): Boolean {
        if (id != "preset") return false
        preset = (preset + 1) % PRESETS.size
        opts.put("preset", preset)
        val p = PRESETS[preset]
        rx.setMode(p.mode)
        rx.tune(p.hz)
        return true
    }

    private fun bw(hz: Int) = if (hz >= 1000) String.format(Locale.US, "%.1fk", hz / 1000f).replace(".0k", "k") else "$hz"

    class Preset(val name: String, val hz: Long, val mode: Mode)

    companion object {
        const val DIGITS = 10
        val PRESETS = listOf(
            Preset("FM BROADCAST 98.100", 98_100_000L, Mode.WFM),
            Preset("AIRBAND 121.500", 121_500_000L, Mode.AM),
            Preset("2 M HAM 145.500", 145_500_000L, Mode.NFM),
            Preset("WEATHER 162.400", 162_400_000L, Mode.NFM),
            Preset("2 M SSB 144.200", 144_200_000L, Mode.USB),
        )
    }
}

// -------------------------------------------------------------- parameters

/** The receiver's settings, one per row: amplifier, correction, bandwidth, squelch, filter. */
class ParamsView(rx: SdrReceiver, opts: Opts) : SdrView(rx, opts) {

    override val title = "RADIO PARAMETERS"

    private class Button(val box: RectF = RectF(), var action: () -> Unit = {})

    private val buttons = ArrayList<Button>()
    private val fillPaint = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 2f }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val st = rx.settings
        val top = header(c, r, s)
        val pad = s.text.textSize * 0.5f
        val rows = 5
        val rowH = ((r.bottom - pad - top) / rows).coerceIn(s.text.fontSpacing * 1.2f, s.text.fontSpacing * 2.4f)
        buttons.clear()
        var used = 0
        fun row(label: String, short: String, value: String, small: () -> Unit, smallBack: () -> Unit, big: (() -> Unit)?, bigBack: (() -> Unit)?) {
            val y = top + used * rowH
            used++
            if (y + rowH > r.bottom) return
            val cy = y + rowH / 2
            val bw = rowH * 0.95f
            val gap = pad * 0.4f
            // From the right: larger step up, up, down, larger step down. Narrow areas drop the larger steps, then use the short name.
            var specs = listOf(
                (if (big != null) ">>" else null) to big,
                ">" to small,
                "<" to smallBack,
                (if (bigBack != null) "<<" else null) to bigBack,
            ).filter { it.first != null && it.second != null }
            var shown = value
            fun need(name: String, k: Int) = pad + s.dim.measureText(name) + pad + s.text.measureText(shown) + pad + k * (bw + gap)
            var name = label
            if (need(name, specs.size) > r.width()) specs = specs.filter { it.first == ">" || it.first == "<" }
            if (need(name, specs.size) > r.width()) name = short
            // Last, the units go: 180 kHz becomes 180k.
            if (need(name, specs.size) > r.width()) shown = value.replace(" kHz", "k").replace(" dB", "").replace(" Hz", "")
            val valueW = s.text.measureText(shown)
            c.drawText(name, r.left + pad, centered(s.dim, cy), s.dim)
            var x = r.right - pad
            for ((t, a) in specs) {
                val b = RectF(x - bw, y + rowH * 0.12f, x, y + rowH * 0.88f)
                c.drawRect(b, s.line)
                c.drawText(t!!, b.centerX() - s.text.measureText(t) / 2, centered(s.text, b.centerY()), s.text)
                buttons.add(Button(b, a!!))
                x -= bw + gap
            }
            c.drawText(shown, x + gap - pad - valueW, centered(s.text, cy), s.text)
        }

        row("AMP", "AMP", if (st.gainAuto) "AUTO" else "${st.gainDb} dB",
            { gain(+1) }, { gain(-1) }, { gain(+5) }, { gain(-5) })
        row("PPM SHIFT", "PPM", (if (st.ppm > 0) "+" else "") + "${st.ppm}",
            { ppm(+1) }, { ppm(-1) }, { ppm(+10) }, { ppm(-10) })
        row("BANDWIDTH", "BW", bw(st.bandwidthHz), { rx.stepWidth(+1) }, { rx.stepWidth(-1) }, null, null)
        row("SQL CUTOFF", "SQL", "${st.squelchDb} dB",
            { sql(+1) }, { sql(-1) }, { sql(+10) }, { sql(-10) })
        row("FILTER", "FLT", st.mode.label, { mode(+1) }, { mode(-1) }, null, null)
    }

    /** AUTO, then 0 to 50 dB: stepping down from 0 goes to AUTO. */
    private fun gain(by: Int) = rx.update {
        if (it.gainAuto) {
            if (by > 0) it.copy(gainAuto = false, gainDb = 0) else it
        } else {
            val g = it.gainDb + by
            if (g < 0) it.copy(gainAuto = true) else it.copy(gainDb = min(g, 50))
        }
    }

    private fun ppm(by: Int) = rx.update { it.copy(ppm = (it.ppm + by).coerceIn(-100, 100)) }

    private fun sql(by: Int) = rx.update { it.copy(squelchDb = (it.squelchDb + by).coerceIn(-100, 0)) }

    private fun mode(by: Int) {
        val all = Mode.values()
        rx.setMode(all[(rx.settings.mode.ordinal + by + all.size) % all.size])
    }

    private fun bw(hz: Int) = if (hz >= 1000) String.format(Locale.US, "%.1f kHz", hz / 1000f).replace(".0 kHz", " kHz") else "$hz Hz"

    override fun touch(kind: TouchKind, x: Float, y: Float): Boolean {
        if (kind != TouchKind.TAP) return false
        for (b in buttons) {
            if (b.box.contains(x, y)) { b.action(); return true }
        }
        return true
    }

    override fun menu() = listOf("reset" to "RESET PARAMETERS")

    override fun onMenu(id: String): Boolean {
        if (id == "reset") rx.update { it.copy(gainAuto = true, ppm = 0, squelchOn = false, squelchDb = -40, bandwidthHz = it.mode.defaultWidth) }
        return false
    }
}
