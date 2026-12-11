package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import com.example.datapad.sensors.SensorHub
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import com.example.datapad.tools.Telemetry.Format
import com.example.datapad.ui.Form
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min

/**
 * Sensor telemetry: every sensor the device declares, with its maker, power
 * draw and fastest rate, and live readings for the main sensor of each type
 * while RUNNING, through the shared [SensorHub], so an area already holding a
 * sensor costs nothing extra. Drag scrolls.
 *
 * SENSORS SETTINGS picks how often the readings are taken (UPDATE), whether
 * the detail lines and the alternate / one-shot sensors are listed, and for
 * each sensor OFF, NUMBERS, BARS or GRAPH. An OFF sensor is not listened to.
 * The readings are taken on a timer at the UPDATE rate, which is also the rate
 * the list is redrawn at. Raw sensors are sampled once per UPDATE rather than
 * listened to (see [sampled]), so a slow UPDATE costs next to nothing.
 *
 * One-shot sensors (significant motion) cannot be listened to and only show
 * their details; sensors behind a permission (steps, heart rate) show "-".
 *
 * Publishes: count.
 */
class SensorsTool(ctx: ToolContext) : Tool(ctx) {

    private val sm = ctx.app.getSystemService(SensorManager::class.java)
    private val sensors: List<Sensor> =
        sm?.getSensorList(Sensor.TYPE_ALL).orEmpty().sortedWith(compareBy({ it.type }, { it.name }))

    /** The default sensor of each type that can be listened to: these have readings and a format. */
    private val sources: List<Sensor> = sensors.filter {
        sm?.getDefaultSensor(it.type) == it && it.reportingMode != Sensor.REPORTING_MODE_ONE_SHOT
    }

    private val main = Handler(Looper.getMainLooper())
    private val leases = ArrayList<AutoCloseable>()
    private var running = false

    private var config = Telemetry.Config.parse(ctx.config)

    /** Latest values by sensor type. Written on the sensor thread. */
    private val values = ConcurrentHashMap<Int, FloatArray>()

    /** Readings taken at each UPDATE, for bars and graphs. Main thread. */
    private class History {
        val v = FloatArray(Telemetry.HISTORY * 3)
        var axes = 0
        var count = 0
        var head = 0 // the next slot

        fun push(x: FloatArray, n: Int) {
            if (n != axes) { axes = n; count = 0; head = 0 }
            for (k in 0 until n) v[head * 3 + k] = x[k]
            head = (head + 1) % Telemetry.HISTORY
            if (count < Telemetry.HISTORY) count++
        }

        /** The i-th oldest reading's axis k. */
        fun at(i: Int, k: Int): Float = v[((head - count + i + Telemetry.HISTORY) % Telemetry.HISTORY) * 3 + k]

        fun clear() { count = 0; head = 0 }
    }

    private val history = HashMap<Int, History>()

    /**
     * Raw sensors are sampled, not listened to: opened at each UPDATE and closed
     * on their first reading. Asking a sensor for a slow rate does not make it
     * slow: it runs as fast as whatever else uses it (the system's own sensor
     * fusion keeps the gyroscope at 200 Hz and the magnetometer at 100 Hz on
     * the Note 3), and every one of those readings reached this tool, 400 a
     * second, a seventh of a core at a 5 s UPDATE.
     *
     * Fused sensors (rotation vectors, orientation, gravity) are listened to
     * all along: opened afresh they start from scratch and read wrong until
     * the fusion settles, and they run at the rate asked for anyway. So are
     * on-change ones, which may say nothing for minutes after opening.
     *
     * Not [com.example.datapad.gauge.SensorSampler]: it takes ~0.8 s a reading
     * (5 Hz, one dropped, three averaged), slower than the fastest UPDATE.
     */
    private fun sampled(sn: Sensor) = sn.reportingMode == Sensor.REPORTING_MODE_CONTINUOUS && sn.type !in FUSED

    /** Samples waiting for their reading, by type. Main thread. */
    private val samples = HashMap<Int, AutoCloseable>()

    private fun sample() {
        for (sn in sources) {
            if (!sampled(sn) || config.format(sn.type) == Format.OFF || sn.type in samples) continue
            var n = 0 // sensor thread
            ctx.sensors.acquire(sn.type, SensorHub.RATE_UI_US) { e ->
                // The first reading of a freshly woken sensor is dropped, as SensorSampler
                // does: the barometer's is ~1 hPa off. The second comes ~20 ms later.
                if (++n == 2) {
                    values[sn.type] = e.values.copyOf(min(e.values.size, 4))
                    // Closed on the main thread, which stored the lease before this can run.
                    main.post { samples.remove(sn.type)?.close() }
                }
            }?.let { samples[sn.type] = it }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            sample() // read at the next tick: a reading arrives within milliseconds
            for (sn in sources) {
                val f = config.format(sn.type)
                val g = config.shown(sn.type, true)
                if (f != Format.BARS && f != Format.GRAPH && g != Format.BARS && g != Format.GRAPH) continue
                val v = values[sn.type] ?: continue
                history.getOrPut(sn.type) { History() }.push(v, Telemetry.axes(sn.type, v.size))
            }
            ctx.redraw(0)
            main.postDelayed(this, config.rateMs)
        }
    }

    init {
        ctx.publish("count", sensors.size)
    }

    override fun onState(old: ToolState, new: ToolState) {
        val run = new.run == Run.RUNNING
        if (run == running) return
        running = run
        if (run) listen() else quiet()
    }

    /** Listens to every shown fused or on-change source at the UPDATE rate, and starts the timer, which samples the rest. */
    private fun listen() {
        val periodUs = (config.rateMs * 1000).toInt()
        for (sn in sources) {
            if (config.format(sn.type) == Format.OFF || sampled(sn)) continue
            ctx.sensors.acquire(sn.type, periodUs) { e ->
                values[sn.type] = e.values.copyOf(min(e.values.size, 4))
            }?.let { leases += it }
        }
        main.removeCallbacks(tick)
        main.post(tick)
    }

    private fun quiet() {
        main.removeCallbacks(tick)
        leases.forEach { it.close() }
        leases.clear()
        samples.values.forEach { it.close() }
        samples.clear()
        values.clear()
    }

    private fun apply(c: Telemetry.Config) {
        if (c == config) return
        val restart = c.rateMs != config.rateMs ||
            sources.any { (c.format(it.type) == Format.OFF) != (config.format(it.type) == Format.OFF) }
        config = c
        ctx.saveConfig(c.toJson())
        if (restart && running) { quiet(); history.clear(); listen() }
        ctx.redraw(0)
    }

    // ------------------------------------------------------------------ menu

    override fun menuItems(): List<Pair<String, String>> = listOf("settings" to "SENSORS SETTINGS")

    override fun onMenu(id: String): Boolean {
        if (id == "settings") ctx.openPanel()
        return false
    }

    private val form = Form()
    private var panelScroll = 0f
    private var panelContent = 0f
    private var panelView = 0f
    private var panelDragY = 0f
    private var panelDragFrom = 0f

    override fun drawPanel(c: Canvas, r: RectF, s: ToolStyle) {
        panelView = r.height()
        panelScroll = panelScroll.coerceIn(0f, max(0f, panelContent - panelView))
        c.save()
        c.clipRect(r.left, r.top, r.right, r.bottom - s.text.textSize * 0.3f) // clear of the panel's frame
        c.translate(0f, -panelScroll)
        form.begin(r, s)
        val names = sources.map { SensorsTool.typeName(it) }
        val w = max(names.maxOfOrNull { it.length } ?: 0, 7) + 1
        fun label(t: String) = t.padEnd(w)
        val rates = Telemetry.RATES_MS
        form.choices(c, s, label("UPDATE"), rates.map { Telemetry.rateLabel(it) }, rates.indexOf(config.rateMs)) { i ->
            apply(config.copy(rateMs = rates[i]))
        }
        form.choices(c, s, label("DETAILS"), listOf("HIDE", "SHOW"), if (config.details) 1 else 0) { i ->
            apply(config.copy(details = i == 1))
        }
        form.choices(c, s, label("OTHERS"), listOf("HIDE", "SHOW"), if (config.others) 1 else 0) { i ->
            apply(config.copy(others = i == 1))
        }
        val formats = Format.values()
        val all = sources.map { config.format(it.type) }.distinct().singleOrNull()
        form.choices(c, s, label("ALL"), formats.map { it.label }, all?.ordinal ?: -1) { i ->
            apply(config.copy(formats = sources.associate { it.type to formats[i] }))
        }
        for ((k, sn) in sources.withIndex()) {
            form.choices(c, s, label(names[k]), formats.map { it.label }, config.format(sn.type).ordinal) { i ->
                apply(config.copy(formats = config.formats + (sn.type to formats[i])))
            }
        }
        form.text(c, "OTHERS: ALTERNATE AND ONE-SHOT SENSORS, LISTED WITHOUT READINGS", s.dim)
        form.text(c, "AN OFF SENSOR IS NOT LISTENED TO; A SLOW UPDATE SAVES POWER", s.dim)
        panelContent = form.y - r.top + s.text.textSize // form.y is in content coordinates here
        c.restore()
        if (panelContent > panelView) drawScrollBar(c, r, s, panelScroll, panelView, panelContent)
    }

    override fun onPanelTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        when (kind) {
            TouchKind.TAP -> form.tap(x, y + panelScroll)
            TouchKind.DRAG_START -> { panelDragY = y; panelDragFrom = panelScroll }
            TouchKind.DRAG -> panelScroll = (panelDragFrom - (y - panelDragY)).coerceIn(0f, max(0f, panelContent - panelView))
            else -> Unit
        }
        ctx.redraw(0)
        return true
    }

    // ------------------------------------------------------------------ list

    private var scroll = 0f
    private var content = 0f
    private var view = 0f
    private var dragY = 0f
    private var dragFrom = 0f

    /** Where each listed line was drawn last: top, bottom and its sensor's type, for the double tap. */
    private val rowSpans = ArrayList<FloatArray>()
    private var tapType = -1
    private var tapAt = 0L

    private var inPanel = false

    override fun keepsRunningInPanel() = sources.any { config.format(it.type).let { f -> f == Format.BARS || f == Format.GRAPH } }

    override fun onPanelShown(hosted: Boolean) {
        inPanel = hosted
        tapType = -1
        ctx.redraw(0)
    }

    /** In the panel only, a double tap on a line steps it NUMBERS, BARS, GRAPH and round again. */
    private fun tapRow(y: Float) {
        val hit = rowSpans.firstOrNull { y >= it[0] && y < it[1] }
        val now = android.os.SystemClock.uptimeMillis()
        if (hit == null) { tapType = -1; return }
        val type = hit[2].toInt()
        if (type == tapType && now - tapAt < DOUBLE_TAP_MS) {
            tapType = -1
            if (sources.none { it.type == type }) return
            if (config.format(type) == Format.OFF) return
            val next = when (config.shown(type, true)) {
                Format.NUMBERS -> Format.BARS
                Format.BARS -> Format.GRAPH
                else -> Format.NUMBERS
            }
            // The panel keeps its own choice: the area on the desktop is left as it was.
            apply(config.copy(panelFormats = config.panelFormats + (type to next)))
        } else {
            tapType = type
            tapAt = now
        }
    }

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        when (kind) {
            TouchKind.TAP -> if (inPanel) tapRow(y)
            TouchKind.DRAG_START -> { dragY = y; dragFrom = scroll }
            TouchKind.DRAG -> scroll = (dragFrom - (y - dragY)).coerceIn(0f, max(0f, content - view))
            else -> Unit
        }
        ctx.redraw()
        return true
    }

    private val small = Paint()
    private var smallSrc: Paint? = null
    private var pts = FloatArray(Telemetry.HISTORY * 4)
    private val axisNames = arrayOf("X", "Y", "Z")

    /**
     * The graph's traces, one per axis, as plain 1-pixel lines. Anti-aliased,
     * every segment is turned into a shape on the CPU before the GPU draws it,
     * and three graphs at 0.2 s kept a whole core busy on the Note 3.
     */
    private val traces = Array(3) { Paint().apply { isAntiAlias = false; strokeWidth = 0f; style = Paint.Style.STROKE } }
    private var tracesSrc: ToolStyle? = null

    private fun tracePaints(s: ToolStyle): Array<Paint> {
        if (tracesSrc !== s) {
            tracesSrc = s
            traces[0].color = s.text.color
            traces[1].color = s.dim.color
            traces[2].color = s.line.color
        }
        return traces
    }

    /** The sensors listed, in order: shown sources, then the others if wanted. */
    private fun listed(): List<Sensor> = sensors.filter { sn ->
        if (sn in sources) config.format(sn.type) != Format.OFF else config.others
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        if (smallSrc !== s.dim) {
            smallSrc = s.dim
            small.set(s.dim)
            small.textSize = s.dim.textSize * 0.85f
        }
        val pad = s.text.textSize * 0.5f
        val line = s.text.fontSpacing
        val headY = r.top + pad - s.dim.ascent()
        val title = "SENSORS  ${sensors.size}"
        com.example.datapad.ui.TextFit.draw(c, title, r.left + pad, headY, r.width() - 2 * pad, s.dim)
        if (running) {
            // The rate only when it fits beside the title.
            val st = "EVERY ${Telemetry.rateLabel(config.rateMs)}"
            if (s.dim.measureText(title) + s.dim.measureText(st) + pad * 3 < r.width()) c.drawText(st, r.right - pad - s.dim.measureText(st), headY, s.dim)
        }
        val top = headY + s.dim.descent() + pad * 0.5f
        val rows = listed()
        if (rows.isEmpty()) {
            c.drawText(if (sensors.isEmpty()) "NO SENSORS" else "ALL OFF: MENU, SENSORS SETTINGS", r.left + pad, top - s.text.ascent(), s.text)
            return
        }
        val details = config.details && r.height() > line * 7
        val graphH = max(line * 3f, min(r.height() * 0.3f, line * 5f))
        view = r.bottom - top
        // Heights first, so the scroll can be clamped before drawing.
        var total = 0f
        for (sn in rows) total += rowHeight(sn, details, line, graphH, pad)
        content = total
        scroll = scroll.coerceIn(0f, max(0f, content - view))

        c.save()
        c.clipRect(r.left, top, r.right, r.bottom)
        var y = top - scroll
        rowSpans.clear()
        for ((i, sn) in rows.withIndex()) {
            val h = rowHeight(sn, details, line, graphH, pad)
            rowSpans.add(floatArrayOf(y, y + h, sn.type.toFloat()))
            if (y + h > top && y < r.bottom) drawRow(c, r, s, sn, i, y, details, graphH, pad)
            y += h
        }
        c.restore()
        if (content > view) drawScrollBar(c, RectF(r.left, top, r.right, r.bottom), s, scroll, view, content)
    }

    private fun rowHeight(sn: Sensor, details: Boolean, line: Float, graphH: Float, pad: Float): Float {
        var h = line
        if (sn in sources && running) {
            val n = values[sn.type]?.let { Telemetry.axes(sn.type, it.size) } ?: 0
            when (config.shown(sn.type, inPanel)) {
                Format.BARS -> h += n * small.fontSpacing * 1.15f
                Format.GRAPH -> if (n > 0) h += graphH + pad * 0.5f
                else -> Unit
            }
        }
        if (details) h += small.fontSpacing
        return h + pad * 0.3f
    }

    private fun drawRow(c: Canvas, r: RectF, s: ToolStyle, sn: Sensor, i: Int, y0: Float, details: Boolean, graphH: Float, pad: Float) {
        val isSource = sn in sources
        val v = if (isSource && running) values[sn.type] else null
        val reading = when {
            sn.reportingMode == Sensor.REPORTING_MODE_ONE_SHOT -> "ONE-SHOT"
            !isSource -> "ALT"
            !running -> ""
            v == null -> "-"
            else -> format(sn.type, v)
        }
        var y = y0 - s.text.ascent()
        // A long reading (three axes) is shrunk to under two thirds of the width, so the name keeps a place.
        val maxR = r.width() * 0.62f
        val rw = minOf(s.text.measureText(reading), maxR)
        c.drawText(fitted(i, typeName(sn), s.text, r.width() - 3 * pad - rw), r.left + pad, y, if (isSource) s.text else s.dim)
        com.example.datapad.ui.TextFit.draw(c, reading, r.right - pad - rw, y, maxR, s.text)
        y += s.text.descent()
        if (v != null) {
            val n = Telemetry.axes(sn.type, v.size)
            when (config.shown(sn.type, inPanel)) {
                Format.BARS -> y = drawBars(c, r, s, sn, v, n, y, pad)
                Format.GRAPH -> if (n > 0) y = drawGraph(c, r, s, sn, n, y + pad * 0.5f, graphH, pad)
                else -> Unit
            }
        }
        if (details) c.drawText(fitted(i + sensors.size, subs[sensors.indexOf(sn)], small, r.width() - 2 * pad),
            r.left + pad, y - small.ascent(), small)
    }

    /** The span of the readings kept in [h], and of [now] if given: one scale for every axis. */
    private fun spanOf(sn: Sensor, h: History?, now: FloatArray?, n: Int): FloatArray {
        var lo = Float.NaN
        var hi = Float.NaN
        fun see(x: Float) {
            if (x.isNaN()) return
            if (lo.isNaN() || x < lo) lo = x
            if (hi.isNaN() || x > hi) hi = x
        }
        if (now != null) for (k in 0 until n) see(now[k])
        if (h != null) for (i in 0 until h.count) for (k in 0 until min(n, h.axes)) see(h.at(i, k))
        return Telemetry.span(lo, hi, Telemetry.scale(sn.type, n), max(sn.resolution * 10f, 1e-3f))
    }

    /** One bar per axis against the span of what has been seen; returns the y below them. */
    private fun drawBars(c: Canvas, r: RectF, s: ToolStyle, sn: Sensor, v: FloatArray, n: Int, yTop: Float, pad: Float): Float {
        val span = spanOf(sn, history[sn.type], v, n)
        val lh = small.fontSpacing * 1.15f
        val labelW = small.measureText("X ")
        val x0 = r.left + pad * 2 + labelW
        val x1 = r.right - pad
        val zero = x0 + (x1 - x0) * Telemetry.fraction(0f, span) // the left end when nothing is negative
        var y = yTop
        for (k in 0 until n) {
            val bh = lh * 0.55f
            val cy = y + lh / 2
            if (n > 1) c.drawText(axisNames[k], r.left + pad * 2, cy - (small.ascent() + small.descent()) / 2, small)
            c.drawRect(x0, cy - bh / 2, x1, cy + bh / 2, s.line)
            val xv = x0 + (x1 - x0) * Telemetry.fraction(v[k], span)
            c.drawRect(min(zero, xv), cy - bh / 2, max(zero, xv), cy + bh / 2, s.fill)
            y += lh
        }
        return y
    }

    /** The readings of the last [Telemetry.HISTORY] updates, one line per axis; returns the y below. */
    private fun drawGraph(c: Canvas, r: RectF, s: ToolStyle, sn: Sensor, n: Int, yTop: Float, h: Float, pad: Float): Float {
        val hist = history[sn.type]
        val gx0 = r.left + pad * 2
        val gx1 = r.right - pad
        val gy0 = yTop
        val gy1 = yTop + h
        c.drawRect(gx0, gy0, gx1, gy1, s.line)
        if (hist == null || hist.count < 2) {
            c.drawText("COLLECTING", gx0 + pad, gy0 + pad - small.ascent(), small)
            return gy1
        }
        val span = Telemetry.headroom(spanOf(sn, hist, null, n), 0.08f)
        val step = (gx1 - gx0) / (Telemetry.HISTORY - 1)
        val xStart = gx1 - step * (hist.count - 1) // newest at the right edge
        val paints = tracePaints(s)
        for (k in 0 until min(n, hist.axes)) {
            var m = 0
            for (i in 0 until hist.count - 1) {
                pts[m++] = xStart + step * i
                pts[m++] = gy1 - (gy1 - gy0) * Telemetry.fraction(hist.at(i, k), span)
                pts[m++] = xStart + step * (i + 1)
                pts[m++] = gy1 - (gy1 - gy0) * Telemetry.fraction(hist.at(i + 1, k), span)
            }
            c.drawLines(pts, 0, m, paints[k])
        }
        if (span[0] < 0f && span[1] > 0f) {
            val zy = gy1 - (gy1 - gy0) * Telemetry.fraction(0f, span)
            c.drawLine(gx0, zy, gx0 + pad, zy, s.line)
        }
        c.drawText(num(span[1]), gx0 + pad * 0.5f, gy0 - small.ascent(), small)
        c.drawText(num(span[0]), gx0 + pad * 0.5f, gy1 - small.descent(), small)
        if (n > 1) {
            var lx = gx1 - pad * 0.5f
            for (k in min(n, hist.axes) - 1 downTo 0) {
                lx -= small.measureText(axisNames[k])
                c.drawText(axisNames[k], lx, gy0 - small.ascent(), if (k == 0) s.text else small)
                lx -= pad * 0.5f
            }
        }
        return gy1
    }

    private fun num(v: Float): String = when {
        kotlin.math.abs(v) >= 100f -> String.format(Locale.US, "%.0f", v)
        kotlin.math.abs(v) >= 1f -> String.format(Locale.US, "%.1f", v)
        else -> String.format(Locale.US, "%.2f", v)
    }

    private fun drawScrollBar(c: Canvas, r: RectF, s: ToolStyle, at: Float, view: Float, content: Float) {
        val pad = s.text.textSize * 0.5f
        val h = r.height() - 2 * pad
        val x = r.right - pad * 0.4f
        c.drawLine(x, r.top + pad + h * at / content, x, r.top + pad + h * min(content, at + view) / content, s.text)
    }

    /** Each sensor's detail line. It never changes, so it is made once. */
    private val subs: List<String> = sensors.map { sn ->
        String.format(
            Locale.US, "%s  %s  %.2f MA%s", sn.name, sn.vendor, sn.power,
            if (sn.minDelay > 0) String.format(Locale.US, "  %d HZ", 1_000_000 / sn.minDelay) else "",
        ).uppercase(Locale.US)
    }

    /** Text cut to fit, by slot, kept while the room and the text size stay the same. */
    private class Fit(val text: String, val room: Float, val size: Float, val cut: String)
    private val fits = HashMap<Int, Fit>()

    private fun fitted(slot: Int, text: String, p: Paint, room: Float): String {
        val f = fits[slot]
        if (f != null && f.text == text && f.room == room && f.size == p.textSize) return f.cut
        var cut = text
        while (cut.length > 1 && p.measureText(cut) > room) cut = cut.dropLast(1)
        fits[slot] = Fit(text, room, p.textSize, cut)
        return cut
    }

    override fun onDestroy() = quiet()

    companion object {
        private const val DOUBLE_TAP_MS = 400L
        /** Sensors the system computes from others: listened to all along, never sampled. */
        private val FUSED = setOf(
            Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR,
            @Suppress("DEPRECATION") Sensor.TYPE_ORIENTATION, Sensor.TYPE_GRAVITY, Sensor.TYPE_LINEAR_ACCELERATION,
        )

        /** "android.sensor.linear_acceleration" -> "LINEAR ACCELERATION"; vendor types keep their own name. */
        fun typeName(sn: Sensor): String {
            val t = sn.stringType
            return if (t.startsWith("android.sensor.")) t.removePrefix("android.sensor.").replace('_', ' ').uppercase(Locale.US)
            else sn.name.uppercase(Locale.US)
        }

        /** A reading with its unit, as many axes as the type has. */
        fun format(type: Int, v: FloatArray): String {
            fun n(k: Int, f: String) = String.format(Locale.US, f, v.getOrElse(k) { Float.NaN })
            return when (type) {
                Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GRAVITY, Sensor.TYPE_LINEAR_ACCELERATION ->
                    "${n(0, "%.2f")} ${n(1, "%.2f")} ${n(2, "%.2f")} M/S²"
                Sensor.TYPE_GYROSCOPE -> "${n(0, "%.2f")} ${n(1, "%.2f")} ${n(2, "%.2f")} RAD/S"
                Sensor.TYPE_MAGNETIC_FIELD -> "${n(0, "%.0f")} ${n(1, "%.0f")} ${n(2, "%.0f")} µT"
                Sensor.TYPE_LIGHT -> "${n(0, "%.0f")} LX"
                Sensor.TYPE_PRESSURE -> "${n(0, "%.1f")} HPA"
                Sensor.TYPE_PROXIMITY -> "${n(0, "%.1f")} CM"
                Sensor.TYPE_AMBIENT_TEMPERATURE -> "${n(0, "%.1f")} °C"
                Sensor.TYPE_RELATIVE_HUMIDITY -> "${n(0, "%.0f")} %"
                Sensor.TYPE_STEP_COUNTER -> "${n(0, "%.0f")} STEPS"
                Sensor.TYPE_HEART_RATE -> "${n(0, "%.0f")} BPM"
                Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR ->
                    "${n(0, "%.2f")} ${n(1, "%.2f")} ${n(2, "%.2f")}"
                else -> v.take(3).joinToString(" ") { String.format(Locale.US, "%.2f", it) }
            }
        }
    }
}
