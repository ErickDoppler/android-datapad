package com.example.datapad.tools

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import com.example.datapad.audio.GenSetup
import com.example.datapad.audio.SignalGen
import com.example.datapad.audio.SweepShape
import com.example.datapad.audio.ToneEngine
import com.example.datapad.audio.Wave
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import com.example.datapad.ui.Form
import org.json.JSONObject
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin

/**
 * The tone generator and the sound frequency generator: an icon on the desktop that opens a
 * panel, like the file browser's. The tone generator sounds one frequency in the wave you
 * pick; the frequency generator sweeps between two. Both play through the alarm stream, at a
 * level that starts low, and stop the moment the area leaves RUN.
 *
 * Config: wave, lo, hi, time, shape, log, level. Publishes: playing (0/1), hz.
 * Commands: "play", "stop".
 */
class GeneratorTool(ctx: ToolContext, private val sweep: Boolean) : Tool(ctx) {

    private val main = Handler(Looper.getMainLooper())
    private val engine = ToneEngine()
    private val gen = SignalGen(ToneEngine.RATE)
    private val form = Form()
    private var setup: GenSetup
    private var said: String? = null
    private val tick = object : Runnable {
        override fun run() {
            if (engine.isPlaying) { ctx.publish("hz", gen.nowHz.toInt()); ctx.redraw(0); main.postDelayed(this, 150) }
        }
    }

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val path = Path()

    init {
        val o = try { JSONObject(ctx.config) } catch (_: Exception) { JSONObject() }
        setup = GenSetup(
            wave = Wave.values().firstOrNull { it.name == o.optString("wave") } ?: Wave.SINE,
            lo = o.optDouble("lo", if (sweep) 100.0 else 1000.0).toFloat().coerceIn(SignalGen.F_MIN, SignalGen.F_MAX),
            hi = o.optDouble("hi", 8000.0).toFloat().coerceIn(SignalGen.F_MIN, SignalGen.F_MAX),
            timeS = o.optDouble("time", 5.0).toFloat().coerceIn(0.5f, 60f),
            shape = SweepShape.values().firstOrNull { it.name == o.optString("shape") } ?: SweepShape.UP,
            log = o.optBoolean("log", true),
            sweep = sweep,
            level = o.optDouble("level", 0.25).toFloat().coerceIn(0.05f, 1f),
        )
        gen.set(setup)
        ctx.publish("playing", 0)
    }

    private val playing get() = engine.isPlaying

    override fun keepsRunningInPanel() = engine.isPlaying

    private fun change(next: GenSetup) {
        setup = next
        gen.set(next)
        ctx.saveConfig(JSONObject()
            .put("wave", next.wave.name).put("lo", next.lo.toDouble()).put("hi", next.hi.toDouble())
            .put("time", next.timeS.toDouble()).put("shape", next.shape.name).put("log", next.log)
            .put("level", next.level.toDouble()).toString())
        ctx.redraw(0)
    }

    private fun play() {
        if (state.run != Run.RUNNING) { said = "AREA IS NOT RUNNING"; return }
        gen.set(setup)
        gen.start()
        if (!engine.start { buf, n -> gen.render(buf, n) }) { said = "NO AUDIO OUTPUT"; return }
        said = null
        ctx.publish("playing", 1)
        main.removeCallbacks(tick)
        main.post(tick)
    }

    private fun stop() {
        engine.stop()
        main.removeCallbacks(tick)
        ctx.publish("playing", 0)
        ctx.redraw(0)
    }

    override fun onState(old: ToolState, new: ToolState) {
        if (new.run != Run.RUNNING && playing) stop()
    }

    override fun onCommand(name: String, args: Map<String, Any?>) {
        when (name) { "play" -> play(); "stop" -> stop() }
        ctx.redraw(0)
    }

    override fun onDestroy() = stop()

    // ------------------------------------------------------------------ the icon

    override fun onTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        if (kind == TouchKind.TAP) ctx.openPanel()
        return false
    }

    override fun menuItems(): List<Pair<String, String>> =
        listOf("open" to (if (sweep) "OPEN FREQUENCY GENERATOR" else "OPEN TONE GENERATOR"),
            "toggle" to (if (playing) "STOP SOUND" else "PLAY SOUND"))

    override fun onMenu(id: String): Boolean {
        when (id) {
            "open" -> ctx.openPanel()
            "toggle" -> if (playing) stop() else play()
        }
        return false
    }

    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        val label = if (sweep) "SWEEP" else "TONE"
        val t = s.text
        val w = minOf(r.width() * 0.8f, (r.height() - t.fontSpacing * 2.2f) * 1.6f)
        if (w < t.textSize * 2) {
            c.drawText(label, r.centerX() - t.measureText(label) / 2, r.centerY() - (t.ascent() + t.descent()) / 2, t)
            return
        }
        val h = w / 1.6f
        val box = RectF(r.centerX() - w / 2, r.centerY() - (h + t.fontSpacing * 1.8f) / 2, r.centerX() + w / 2, 0f)
        box.bottom = box.top + h
        c.drawRect(box, s.line)
        // The wave: a sine, or a sine that tightens when it is a sweep.
        line.color = if (playing) s.needle.color else s.line.color
        line.strokeWidth = maxOf(2f, h * 0.04f)
        path.reset()
        val n = 80
        for (i in 0..n) {
            val u = i / n.toFloat()
            val ph = if (sweep) 2 * PI * (2.0 * u + 2.5 * u * u) else 2 * PI * 3.0 * u
            val x = box.left + box.width() * u
            val y = box.centerY() - (box.height() * 0.36f) * sin(ph).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        c.drawPath(path, line)
        val base = box.bottom + t.fontSpacing * 0.95f
        val text = if (playing) String.format(Locale.US, "%d HZ", gen.nowHz.toInt()) else label
        c.drawText(text, r.centerX() - t.measureText(text) / 2, base, t)
    }

    // ------------------------------------------------------------------ the panel

    override fun drawPanel(c: Canvas, r: RectF, s: ToolStyle) {
        form.begin(r, s)
        panelLeft = r.left
        val now = if (playing) String.format(Locale.US, "  SOUNDING %d HZ", gen.nowHz.toInt()) else ""
        form.text(c, (if (sweep) "SOUND FREQUENCY GENERATOR" else "TONE GENERATOR") + now, s.text)
        form.choices(c, s, "WAVE", Wave.values().map { it.label }, setup.wave.ordinal) { change(setup.copy(wave = Wave.values()[it])) }
        if (sweep) {
            stepper(c, s, "LOW", setup.lo) { change(setup.copy(lo = it.coerceAtMost(setup.hi))) }
            stepper(c, s, "HIGH", setup.hi) { change(setup.copy(hi = it.coerceAtLeast(setup.lo))) }
            form.choices(c, s, "TIME", TIMES.map { "${it}s" }, TIMES.indexOfFirst { it >= setup.timeS }.let { if (it < 0) TIMES.size - 1 else it }) {
                change(setup.copy(timeS = TIMES[it].toFloat()))
            }
            form.choices(c, s, "SHAPE", SweepShape.values().map { it.label }, setup.shape.ordinal) { change(setup.copy(shape = SweepShape.values()[it])) }
            form.choices(c, s, "SCALE", listOf("LOG", "LINEAR"), if (setup.log) 0 else 1) { change(setup.copy(log = it == 0)) }
        } else {
            stepper(c, s, "FREQ", setup.lo) { change(setup.copy(lo = it)) }
            form.choices(c, s, "NOTE", PRESETS.map { fmt(it) }, PRESETS.indexOfFirst { it == setup.lo }) { change(setup.copy(lo = PRESETS[it])) }
        }
        form.choices(c, s, "LEVEL", LEVELS.map { "${(it * 100).toInt()}%" }, LEVELS.indexOfFirst { it >= setup.level }.let { if (it < 0) LEVELS.size - 1 else it }) {
            change(setup.copy(level = LEVELS[it]))
        }
        form.wideButton(c, s, if (playing) "STOP" else "PLAY", playing) { if (playing) stop() else play() }
        said?.let { form.text(c, it, s.text) }
        form.text(c, "PLAYS ON THE ALARM STREAM, EVEN WITH MEDIA MUTED", s.dim)
    }

    /** "LABEL  [/2] [-] 1000 Hz [+] [x2]": halve, step down, step up, double. */
    private fun stepper(c: Canvas, s: ToolStyle, label: String, hz: Float, set: (Float) -> Unit) {
        val h = s.text.fontSpacing * 1.5f
        val pad = s.text.textSize * 0.5f
        val labelW = s.dim.measureText(label) + pad * 2
        val y = form.y
        val left = panelLeft + pad
        c.drawText(label, left, y + h / 2 - (s.dim.ascent() + s.dim.descent()) / 2, s.dim)
        var x = left + labelW
        val bw = s.text.measureText("MMM") + pad
        fun key(text: String, act: () -> Unit) {
            form.button(c, s, RectF(x, y, x + bw, y + h), text, false, act)
            x += bw + pad * 0.6f
        }
        key("/2") { set((hz / 2).coerceIn(SignalGen.F_MIN, SignalGen.F_MAX)) }
        key("-") { set(SignalGen.nudge(hz, -1)) }
        val v = fmt(hz)
        c.drawText(v, x, y + h / 2 - (s.text.ascent() + s.text.descent()) / 2, s.text)
        x += s.text.measureText("00000 KHZ") + pad
        key("+") { set(SignalGen.nudge(hz, +1)) }
        key("x2") { set((hz * 2).coerceIn(SignalGen.F_MIN, SignalGen.F_MAX)) }
        form.y = y + h + pad
    }

    private var panelLeft = 0f

    override fun onPanelTouch(kind: TouchKind, x: Float, y: Float): Boolean = kind == TouchKind.TAP && form.tap(x, y)

    private fun fmt(hz: Float): String =
        if (hz >= 1000f) String.format(Locale.US, "%.2f KHZ", hz / 1000f).replace(".00 ", " ") else String.format(Locale.US, "%d HZ", hz.toInt())

    companion object {
        private val TIMES = listOf(1, 2, 5, 10, 20, 60)
        private val LEVELS = listOf(0.05f, 0.1f, 0.25f, 0.5f, 0.75f, 1f)
        private val PRESETS = listOf(220f, 440f, 1000f, 2000f, 4000f, 10000f)
    }
}
