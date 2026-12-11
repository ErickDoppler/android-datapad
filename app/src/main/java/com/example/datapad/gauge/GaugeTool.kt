package com.example.datapad.gauge

import com.example.datapad.nav.Held
import com.example.datapad.nav.Units
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import org.json.JSONObject
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** How a gauge shows itself. Stored in the area's config as "view". */
enum class GaugeView(val id: String, val label: String) {
    TEXT("text", "TEXT"), GRAPH("graph", "GRAPH"), ICON("icon", "ICON"),

    /** A tool's own extra view (GPS: the NMEA sentences). Named by [GaugeTool.rawLabel]. */
    RAW("raw", "RAW");

    companion object {
        val BASIC_VIEWS = listOf(GaugeView.TEXT, GaugeView.GRAPH, GaugeView.ICON)

        fun of(id: String?) = values().firstOrNull { it.id == id } ?: TEXT
    }
}

/**
 * The common body of a gauge: one number that matters, a few lines that
 * explain it, a history to graph, and an icon. Subclasses read their source
 * and call [report]; this class draws all three views and keeps the view and
 * graph span in the area's config.
 *
 * A gauge never shows a value it did not read: until the first reading, and
 * whenever the source is missing, it shows [status] instead.
 */
abstract class GaugeTool(ctx: ToolContext) : Tool(ctx) {

    /** Shown at the top of every view, e.g. "BAROMETER". */
    protected abstract val title: String

    /** After the big number, e.g. "hPa". */
    protected abstract val unit: String

    /** Longest normal gap between readings; the graph breaks its line at 3x this. */
    protected abstract val sampleMs: Long

    /** Fixed graph range, or null to fit the data. */
    protected open val graphMin: Float? = null
    protected open val graphMax: Float? = null

    /** The smallest range a fitted graph spans, so noise does not look like weather. */
    protected open val graphMinRange: Float = 1f

    /** Decimals for graph axis labels. */
    protected open val graphDecimals: Int = 0

    /**
     * Plot log10(1 + value): for quantities spanning decades (light). The
     * range then snaps to whole decades and [graphMinRange] counts decades.
     */
    protected open val graphLog: Boolean = false

    /**
     * The views VIEW cycles through. A tool that offers [GaugeView.RAW]
     * overrides this with a getter (it is read during construction) and draws
     * it in [drawRaw].
     */
    protected open val views: List<GaugeView> get() = GaugeView.BASIC_VIEWS

    protected open val rawLabel: String get() = "RAW"

    /** Shown instead of the value: "NO SENSOR", "WAITING", ... Null when [valueText] is live. */
    @Volatile
    protected var status: String? = "WAITING"

    @Volatile
    protected var valueText: String = ""

    /** Lines under the value in the text view, and under the icon when there is room. */
    @Volatile
    protected var lines: List<String> = emptyList()

    protected val history = History()

    @Volatile
    private var lastValue = Float.NaN
    @Volatile
    private var lastAt = 0L

    private var view = GaugeView.TEXT
    private var spanIdx = 1

    /** Opened whole from an icon: it shows the time graph, over the span the menu sets. */
    private var inPanel = false

    /** A graph is a log: it keeps taking readings while a panel is open. */
    override fun keepsRunningInPanel() = shownView() == GaugeView.GRAPH

    private fun shownView() = if (inPanel && GaugeView.GRAPH in views) GaugeView.GRAPH else view

    override fun onPanelShown(hosted: Boolean) {
        inPanel = hosted
        ctx.redraw(0)
    }

    private val main = Handler(Looper.getMainLooper())

    // The graph survives a restart of the app: saved every ten minutes while running, and when it stops.
    private var restored = false
    private val file get() = java.io.File(ctx.app.filesDir, "gauge-${ctx.areaId}-${javaClass.simpleName}.txt")

    private fun restore() {
        if (restored) return
        restored = true
        try {
            val f = file
            if (f.isFile) history.import(f.readText(), SystemClock.elapsedRealtime(), System.currentTimeMillis(), KEEP_MS)
        } catch (_: Exception) {
        }
    }

    private fun persist() {
        try {
            val text = history.export(SystemClock.elapsedRealtime(), System.currentTimeMillis(), KEEP_MS)
            if (text.isNotEmpty()) file.writeText(text)
        } catch (_: Exception) {
        }
    }

    private val persister = object : Runnable {
        override fun run() {
            persist()
            main.postDelayed(this, PERSIST_MS)
        }
    }

    init {
        try {
            val o = JSONObject(ctx.config)
            view = GaugeView.of(o.optString("view"))
            spanIdx = SPANS.indexOfFirst { it.second == o.optString("span") }.takeIf { it >= 0 } ?: 1
        } catch (_: Exception) {
            // A damaged config is a default config.
        }
    }

    /** Record a reading. Any thread. */
    protected fun report(value: Float, text: String, lines: List<String>) {
        val now = SystemClock.elapsedRealtime()
        lastValue = value
        lastAt = now
        history.add(now, value)
        this.valueText = text
        this.lines = lines
        this.status = null
        ctx.redraw(0)
    }

    /** No reading to show, and why. */
    protected fun showStatus(s: String, lines: List<String> = emptyList()) {
        status = s
        this.lines = lines
        ctx.redraw(0)
    }

    /**
     * Sources that report only on change (the battery broadcast) would leave
     * the graph empty on a still day; while running, the last value is
     * repeated into the history every [sampleMs].
     */
    protected open val repeatLast: Boolean = false

    private val repeater = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            if (!lastValue.isNaN() && status == null && now - lastAt >= sampleMs) {
                lastAt = now
                history.add(now, lastValue)
            }
            main.postDelayed(this, sampleMs)
        }
    }

    final override fun onState(old: ToolState, new: ToolState) {
        val run = new.run == Run.RUNNING
        if (run != (old.run == Run.RUNNING)) {
            if (run) {
                restore()
                main.postDelayed(persister, PERSIST_MS)
                onRun(true)
                if (repeatLast) main.postDelayed(repeater, sampleMs)
            } else {
                main.removeCallbacks(repeater)
                main.removeCallbacks(persister)
                persist()
                onRun(false)
            }
        }
    }

    /** Start (true) or stop (false) reading. Called only on a real change. */
    protected abstract fun onRun(run: Boolean)

    override fun onDestroy() {
        main.removeCallbacks(repeater)
        main.removeCallbacks(persister)
        if (restored) persist()
    }

    // ------------------------------------------------------------- the menu

    override fun menuItems(): List<Pair<String, String>> {
        if (view !in views) view = GaugeView.TEXT
        val items = arrayListOf("view" to "VIEW: " + (if (view == GaugeView.RAW) rawLabel else view.label))
        if (shownView() == GaugeView.GRAPH) items += "span" to "SPAN: ${SPANS[spanIdx].second.uppercase(Locale.US)}"
        return items + extraMenuItems() + ("held" to Units.heldItem())
    }

    protected open fun extraMenuItems(): List<Pair<String, String>> = emptyList()

    protected open fun onExtraMenu(id: String): Boolean = false

    override fun onMenu(id: String): Boolean = when (id) {
        "held" -> { Units.setHeld(Units.held.next()); saveConfig(); true }
        "view" -> {
            val vs = views
            view = vs[(vs.indexOf(view) + 1) % vs.size]
            saveConfig()
            true
        }
        "span" -> {
            spanIdx = (spanIdx + 1) % SPANS.size
            saveConfig()
            true
        }
        else -> onExtraMenu(id)
    }

    private fun saveConfig() {
        val o = try { JSONObject(ctx.config) } catch (_: Exception) { JSONObject() }
        o.put("view", view.id)
        o.put("span", SPANS[spanIdx].second)
        ctx.saveConfig(o.toString())
        ctx.redraw(0)
    }

    // -------------------------------------------------------------- drawing

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        when (shownView()) {
            GaugeView.TEXT -> drawText(c, r, s)
            GaugeView.GRAPH -> drawGraph(c, r, s)
            GaugeView.ICON -> drawIconView(c, r, s)
            GaugeView.RAW -> if (GaugeView.RAW in views) drawRaw(c, r, s) else drawText(c, r, s)
        }
    }

    /** The [GaugeView.RAW] view, for tools that list it in [views]. */
    protected open fun drawRaw(c: Canvas, r: RectF, s: ToolStyle) = drawText(c, r, s)

    protected fun pad(s: ToolStyle) = s.text.textSize * 0.5f

    protected open fun drawText(c: Canvas, r: RectF, s: ToolStyle) {
        val pad = pad(s)
        val x = r.left + pad
        var y = r.top + pad - s.dim.ascent()
        val room = r.width() - 2 * pad
        com.example.datapad.ui.TextFit.draw(c, title, x, y, room, s.dim)
        y += s.dim.descent()
        val st = status
        if (st != null) {
            y -= s.text.ascent()
            com.example.datapad.ui.TextFit.draw(c, st, x, y, room, s.text)
            y += s.text.textSize * 1.3f
        } else {
            y -= s.big.ascent()
            val vw = s.big.measureText(valueText)
            val uw = s.text.measureText(unit) + pad * 0.6f
            if (vw + uw <= room) {
                c.drawText(valueText, x, y, s.big)
                c.drawText(unit, x + vw + pad * 0.6f, y, s.text)
            } else {
                // Too narrow for both at full size: one scale for the pair.
                com.example.datapad.ui.TextFit.draw(c, valueText, x, y, room * vw / (vw + uw), s.big)
                com.example.datapad.ui.TextFit.draw(c, unit, x + room * vw / (vw + uw) + pad * 0.3f, y, room * uw / (vw + uw) - pad * 0.3f, s.text)
            }
            y += s.big.descent() - s.text.ascent()
        }
        for (line in lines) {
            if (y > r.bottom) break
            com.example.datapad.ui.TextFit.draw(c, line, x, y, room, s.text)
            y += s.text.textSize * 1.3f
        }
        // A big area has room to spare: the graph fills it, so the barograph is always in sight.
        if (GaugeView.GRAPH in views && r.bottom - pad - y >= s.text.textSize * 3f) {
            val plot = RectF(r.left + pad, y, r.right - pad, r.bottom - pad)
            drawPlot(c, plot, s, pad)
            val label = SPANS[spanIdx].second.uppercase(Locale.US)
            c.drawText(label, plot.right - pad * 0.4f - s.dim.measureText(label), plot.top - s.dim.ascent() + pad * 0.2f, s.dim)
        }
    }

    // A graph is recomputed only when new data arrives or the size changes.
    private var cacheKey = ""
    private var cache = FloatArray(0)
    private val path = Path()

    private fun drawGraph(c: Canvas, r: RectF, s: ToolStyle) {
        val pad = pad(s)
        val x = r.left + pad
        val y0 = r.top + pad - s.text.ascent()
        val st = status
        c.drawText(title, x, y0, s.dim)
        val head = st ?: "$valueText $unit"
        val span = SPANS[spanIdx]
        val spanLabel = span.second.uppercase(Locale.US)
        c.drawText(spanLabel, r.right - pad - s.dim.measureText(spanLabel), y0, s.dim)
        c.drawText(head, x + s.dim.measureText("$title  "), y0, s.text)

        drawPlot(c, RectF(r.left + pad, y0 + s.text.descent() + pad, r.right - pad, r.bottom - pad), s, pad)
    }

    /** The graph itself, in [plot]: the time graph view, and what fills the spare room under the text of a big area. */
    private fun drawPlot(c: Canvas, plot: RectF, s: ToolStyle, pad: Float) {
        if (plot.width() < 8f || plot.height() < 8f) return
        val span = SPANS[spanIdx]
        c.drawRect(plot, s.line)

        val n = max(2, (plot.width() / (s.text.textSize * 0.25f)).toInt())
        val now = SystemClock.elapsedRealtime()
        val colMs = span.first / n
        val key = "${history.version}/$n/${span.first}/${now / max(colMs, 1000L)}"
        if (key != cacheKey) {
            cache = history.series(now, span.first, n)
            if (graphLog) for (i in cache.indices) cache[i] = log10(max(cache[i], 0f) + 1f)
            cacheKey = key
        }
        val data = cache

        var lo = Float.POSITIVE_INFINITY
        var hi = Float.NEGATIVE_INFINITY
        for (v in data) if (!v.isNaN()) {
            lo = min(lo, v)
            hi = max(hi, v)
        }
        if (lo > hi) {
            val msg = "NO DATA YET"
            c.drawText(msg, plot.centerX() - s.dim.measureText(msg) / 2, plot.centerY(), s.dim)
            return
        }
        val (gLo, gHi) = graphRange(lo, hi)
        val dec = graphDecimals
        c.drawText(axisLabel(gHi, dec), plot.left + pad * 0.4f, plot.top - s.dim.ascent() + pad * 0.2f, s.dim)
        c.drawText(axisLabel(gLo, dec), plot.left + pad * 0.4f, plot.bottom - s.dim.descent() - pad * 0.2f, s.dim)

        val stroke = strokeFor(s)
        val inset = stroke.strokeWidth * 2
        val gapCols = max(1, ceil(3.0 * sampleMs / max(colMs, 1L)).toInt())
        path.reset()
        var lastCol = -1
        for (k in data.indices) {
            val v = data[k]
            if (v.isNaN()) continue
            val px = plot.left + plot.width() * (k + 0.5f) / n
            // Inset by the stroke so a value at the end of a fixed range (100 %) is not hidden in the frame.
            val py = plot.bottom - inset - (plot.height() - 2 * inset) * ((v - gLo) / (gHi - gLo)).coerceIn(0f, 1f)
            if (lastCol < 0 || k - lastCol > gapCols) {
                path.moveTo(px, py)
                path.lineTo(px + 0.01f, py) // a lone reading still shows
            } else {
                path.lineTo(px, py)
            }
            lastCol = k
        }
        c.drawPath(path, stroke)
    }

    private fun graphRange(lo: Float, hi: Float): Pair<Float, Float> {
        var a = graphMin ?: lo
        var b = graphMax ?: hi
        if (b - a < graphMinRange) {
            val mid = (a + b) / 2
            a = mid - graphMinRange / 2
            b = mid + graphMinRange / 2
            graphMin?.let { if (a < it) { b += it - a; a = it } }
            graphMax?.let { if (b > it) { a -= b - it; b = it } }
        }
        if (graphLog) {
            a = floor(a) // whole decades, with headroom above the data
            b = floor(b) + 1f
        } else if (graphMin == null || graphMax == null) {
            // Round outwards to a readable step so the labels are tidy.
            val step = niceStep((b - a) / 4)
            if (graphMin == null) a = floor(a / step) * step
            if (graphMax == null) b = ceil(b / step) * step
        }
        if (b <= a) b = a + 1f
        return a to b
    }

    private fun axisLabel(v: Float, decimals: Int): String =
        if (graphLog) compact(10.0.pow(v.toDouble()).toFloat() - 1f) else fmt(v, decimals)

    private var strokeSrc: Paint? = null
    private var stroke = Paint()

    private fun strokeFor(s: ToolStyle): Paint {
        if (strokeSrc !== s.fill) {
            strokeSrc = s.fill
            stroke = Paint(s.fill).apply {
                style = Paint.Style.STROKE
                strokeWidth = max(2f, s.text.textSize * 0.12f)
                strokeJoin = Paint.Join.ROUND
                strokeCap = Paint.Cap.ROUND
            }
        }
        return stroke
    }

    private fun drawIconView(c: Canvas, r: RectF, s: ToolStyle) {
        val pad = pad(s)
        val textRows = 1 + min(lines.size, 2)
        val below = s.text.textSize * 1.3f * textRows + pad
        val side = min(r.width() - 2 * pad, r.height() - 2 * pad - below - s.dim.textSize * 1.3f)
        val y0 = r.top + pad - s.dim.ascent()
        c.drawText(title, r.left + pad, y0, s.dim)
        if (side > s.text.textSize) {
            val top = y0 + s.dim.descent() + pad * 0.5f + (r.height() - pad * 2 - below - side - s.dim.textSize * 1.3f).coerceAtLeast(0f) / 2
            val box = RectF(r.centerX() - side / 2, top, r.centerX() + side / 2, top + side)
            drawIcon(c, box, s, stroke = strokeFor(s))
            var y = box.bottom + pad - s.text.ascent()
            val head = status ?: "$valueText $unit"
            c.drawText(head, r.centerX() - s.text.measureText(head) / 2, y, s.text)
            for (line in lines.take(2)) {
                y += s.text.textSize * 1.3f
                c.drawText(line, r.centerX() - s.dim.measureText(line) / 2, y, s.dim)
            }
        } else {
            drawText(c, r, s) // too small for a picture
        }
    }

    /**
     * Draw the gauge's pictogram filling [box] (a square). [status] is
     * non-null when there is no live reading: draw the empty instrument.
     */
    protected abstract fun drawIcon(c: Canvas, box: RectF, s: ToolStyle, stroke: Paint)

    companion object {
        private const val KEEP_MS = 24 * 60 * 60_000L
        private const val PERSIST_MS = 10 * 60_000L

        /** Graph spans offered, as (milliseconds, label). */
        val SPANS = listOf(
            15 * 60_000L to "15m",
            60 * 60_000L to "1h",
            6 * 60 * 60_000L to "6h",
            24 * 60 * 60_000L to "24h",
        )

        fun fmt(v: Float, decimals: Int): String = String.format(Locale.US, "%.${decimals}f", v)

        /** 950, 12K, 3.4M: for axis labels that span decades. */
        fun compact(v: Float): String = when {
            v >= 1e6f -> String.format(Locale.US, "%.3gM", v / 1e6f)
            v >= 1e3f -> String.format(Locale.US, "%.3gK", v / 1e3f)
            else -> String.format(Locale.US, "%.0f", v)
        }

        /** 1, 2 or 5 times a power of ten, at least [raw]. */
        fun niceStep(raw: Float): Float {
            if (raw <= 0f || raw.isNaN()) return 1f
            val p = 10.0.pow(floor(log10(raw.toDouble()))).toFloat()
            val m = raw / p
            return p * when {
                m <= 1f -> 1f
                m <= 2f -> 2f
                m <= 5f -> 5f
                else -> 10f
            }
        }
    }
}
