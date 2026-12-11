package com.example.datapad.tools

import android.Manifest
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.hardware.Sensor
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.example.datapad.audio.ResonanceFinder
import com.example.datapad.audio.ToneEngine
import com.example.datapad.audio.TonePattern
import com.example.datapad.audio.ToneParam
import com.example.datapad.audio.ToneSynth
import com.example.datapad.sensors.SensorHub
import com.example.datapad.tool.Run
import com.example.datapad.tool.Tool
import com.example.datapad.tool.ToolContext
import com.example.datapad.tool.ToolState
import com.example.datapad.tool.ToolStyle
import com.example.datapad.tool.TouchKind
import org.json.JSONObject
import java.util.Locale
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Zooda: a loud sound fired by hand or by a hit that overflows the G sensor
 * (avalanche burial, a decoy). The area is its own control panel: the
 * pattern picker, a slider for every setting of the chosen pattern, the
 * common settings (volume, time limit, trigger) and FIRE.
 *
 * CALIBRATION in the menu plays a steady sweep from 300 Hz to 4 kHz and
 * listens with the microphone for where this phone's speaker is loudest; that
 * frequency can then be applied to every pattern.
 *
 * Plays through the alarm stream, so it sounds with media muted. Taps belong
 * to the panel (desktopTaps = false): STOP / GO / HALT are in the menu.
 *
 * Publishes: firing (0/1), hz (the frequency sounding), resonanceHz.
 * Commands: "fire", "stop".
 */
class ZoodaTool(ctx: ToolContext) : Tool(ctx) {

    private val main = Handler(Looper.getMainLooper())
    private val engine = ToneEngine()
    private val synth = ToneSynth(ToneEngine.RATE)

    private var pattern = TonePattern.SINGLE
    private val values = HashMap<TonePattern, FloatArray>()
    private val common = FloatArray(COMMON.size) { COMMON[it].def }
    private var resonance: Float? = null

    private enum class Mode { IDLE, FIRING, CALIBRATING, RESULT }

    @Volatile
    private var mode = Mode.IDLE

    override fun keepsRunningInPanel() = mode == Mode.FIRING
    private var firedAt = 0L
    private var message: String? = null

    init {
        load()
    }

    // ----------------------------------------------------------------- config

    private fun load() {
        val o = try { JSONObject(ctx.config) } catch (_: Exception) { JSONObject() }
        pattern = TonePattern.of(o.optString("pattern", null))
        for ((i, p) in COMMON.withIndex()) common[i] = p.clamp(o.optDouble(p.id, p.def.toDouble()).toFloat())
        resonance = if (o.has("res")) o.optDouble("res").toFloat() else null
        val ps = o.optJSONObject("p")
        for (tp in TonePattern.values()) {
            val v = ToneSynth.defaults(tp)
            ps?.optJSONObject(tp.id)?.let { j ->
                for ((i, p) in tp.params.withIndex()) v[i] = p.clamp(j.optDouble(p.id, p.def.toDouble()).toFloat())
            }
            values[tp] = v
        }
    }

    private fun save() {
        val o = JSONObject()
        o.put("pattern", pattern.id)
        for ((i, p) in COMMON.withIndex()) o.put(p.id, common[i].toDouble())
        resonance?.let { o.put("res", it.toDouble()) }
        val ps = JSONObject()
        for (tp in TonePattern.values()) {
            val j = JSONObject()
            val v = values[tp]!!
            for ((i, p) in tp.params.withIndex()) j.put(p.id, v[i].toDouble())
            ps.put(tp.id, j)
        }
        o.put("p", ps)
        ctx.saveConfig(o.toString())
    }

    private fun cur() = values[pattern]!!
    private val volume get() = common[0] / 100f
    private val limitS get() = common[1]
    private val gHit get() = common[2] >= 0.5f
    private val gThreshold get() = common[3]

    // ----------------------------------------------------------------- state

    override fun onState(old: ToolState, new: ToolState) {
        if (new.run == Run.RUNNING) arm() else {
            disarm()
            stopSound()
            if (mode == Mode.CALIBRATING) endCalibration(cancelled = true)
        }
        ctx.redraw(0)
    }

    private var accel: AutoCloseable? = null

    /** Listens for a hit while RUNNING with the G trigger on. */
    private fun arm() {
        if (!gHit) { disarm(); return }
        if (accel != null) return
        accel = ctx.sensors.acquire(Sensor.TYPE_ACCELEROMETER, SensorHub.RATE_UI_US) { e ->
            val g = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]) / G
            lastG = g
            if (g > gThreshold && mode == Mode.IDLE) main.post { if (mode == Mode.IDLE) fire("G ${fmt1(g)}") }
        }
        if (accel == null) message = "NO ACCELEROMETER"
    }

    @Volatile
    private var lastG = 0f

    private fun disarm() {
        accel?.close()
        accel = null
    }

    // ------------------------------------------------------------------ sound

    private fun fire(why: String) {
        if (state.run != Run.RUNNING) { message = "STOPPED: MENU GO"; ctx.redraw(0); return }
        if (mode == Mode.CALIBRATING) return
        synth.set(pattern, cur(), volume)
        synth.start()
        if (!engine.start { b, n -> synth.render(b, n) }) {
            message = "NO AUDIO OUTPUT"
            ctx.redraw(0)
            return
        }
        mode = Mode.FIRING
        firedAt = SystemClock.uptimeMillis()
        message = why
        ctx.publish("firing", 1)
        main.removeCallbacks(limitStop)
        if (limitS > 0f) main.postDelayed(limitStop, (limitS * 1000).toLong())
        main.post(tick)
    }

    private val limitStop = Runnable { stopSound(); message = "TIME LIMIT" }

    private fun stopSound() {
        main.removeCallbacks(limitStop)
        if (mode != Mode.FIRING) return
        engine.stop()
        mode = Mode.IDLE
        ctx.publish("firing", 0)
        ctx.publish("hz", 0)
        ctx.redraw(0)
    }

    /** Redraws while something is happening, and publishes what is sounding. */
    private val tick = object : Runnable {
        override fun run() {
            if (mode == Mode.FIRING) ctx.publish("hz", synth.nowHz.toInt())
            ctx.redraw(0)
            if (mode == Mode.FIRING || mode == Mode.CALIBRATING) main.postDelayed(this, 100)
        }
    }

    override fun onCommand(name: String, args: Map<String, Any?>) {
        when (name) {
            "fire" -> main.post { if (mode == Mode.IDLE) fire("BUS") }
            "stop" -> main.post { stopSound() }
        }
    }

    // ------------------------------------------------------------ calibration

    private var finder = ResonanceFinder()
    private var micLease: AutoCloseable? = null
    private var calStart = 0L

    @Volatile
    private var sweepHz = 0f

    /** Calibration waiting for the microphone permission; it starts when granted. */
    private var calPending = false

    /** Sweep level and how many times it has been turned down for clipping. */
    private var calGain = CAL_GAIN
    private var calAttempt = 0
    private var calPrevious: ResonanceFinder? = null

    private fun calibrate(gain: Double = CAL_GAIN, attempt: Int = 0) {
        val mic = ctx.sensors.spectrum
        if (!mic.present) { message = "NO MIC: CANNOT CALIBRATE"; return }
        if (!mic.permitted) {
            calPending = true
            message = if (ctx.askPermissions(Manifest.permission.RECORD_AUDIO)) "ALLOW THE MIC TO CALIBRATE"
            else "OPEN THE DESKTOP TO ALLOW THE MIC"
            return
        }
        if (state.run != Run.RUNNING) { message = "STOPPED: MENU GO"; return }
        stopSound()
        calGain = gain
        calAttempt = attempt
        if (attempt == 0) calPrevious = null
        finder = ResonanceFinder()
        val lease = mic.acquire(0) { f ->
            // Mic thread: only while the sweep is audible, after the lead-in.
            if (mode != Mode.CALIBRATING || SystemClock.uptimeMillis() - calStart < LEAD_MS) return@acquire
            val (hz, db) = ResonanceFinder.loudestIn(f, ToneSynth.F_MIN, ToneSynth.F_MAX)
            synchronized(finder) { finder.add(hz, db, f.rmsDb) }
        }
        if (!mic.isOpen) {
            lease.close()
            message = mic.failure ?: "MIC UNAVAILABLE"
            return
        }
        micLease = lease
        var n = 0L
        val started = engine.start { b, count ->
            for (i in 0 until count) {
                val t = n++.toDouble() / ToneEngine.RATE - LEAD_MS / 1000.0
                b[i] = if (t < 0 || t > SWEEP_S) {
                    sweepHz = 0f
                    0f
                } else {
                    val f = ToneSynth.F_MIN * (ToneSynth.F_MAX / ToneSynth.F_MIN).toDouble().pow(t / SWEEP_S)
                    sweepHz = f.toFloat()
                    // Phase of an exponential sweep, so the tone is continuous.
                    val k = SWEEP_S / Math.log((ToneSynth.F_MAX / ToneSynth.F_MIN).toDouble())
                    val ph = 2 * PI * ToneSynth.F_MIN * k * (Math.exp(t / k) - 1)
                    val ramp = min(1.0, min(t, SWEEP_S - t) / 0.05)
                    (gain * ramp * sin(ph)).toFloat()
                }
            }
        }
        if (!started) {
            endCalibration(cancelled = true)
            message = "NO AUDIO OUTPUT"
            return
        }
        mode = Mode.CALIBRATING
        calStart = SystemClock.uptimeMillis()
        message = if (attempt > 0) "TOO LOUD FOR THE MIC: AGAIN AT -${12 * attempt} dB" else null
        main.postDelayed(calDone, LEAD_MS + (SWEEP_S * 1000).toLong() + TAIL_MS)
        main.post(tick)
    }

    private val calDone = Runnable { endCalibration(cancelled = false) }

    private fun endCalibration(cancelled: Boolean) {
        main.removeCallbacks(calDone)
        engine.stop()
        micLease?.close()
        micLease = null
        sweepHz = 0f
        if (cancelled) {
            mode = Mode.IDLE
            message = "CALIBRATION CANCELLED"
            ctx.redraw(0)
            return
        }
        var res: Float?
        var cov: Float
        var clipped: Boolean
        synchronized(finder) {
            res = finder.resonance()
            cov = finder.coverage
            clipped = finder.clipped > finder.frames / 10
        }
        // A clipped mic flattens every loud band to 0 dBFS and hides the peak:
        // sweep again 12 dB quieter, so the answer does not depend on the
        // system alarm volume.
        if (clipped && calAttempt < MAX_CAL_ATTEMPTS) {
            calPrevious = finder
            calibrate(calGain / 4, calAttempt + 1)
            return
        }
        // Too quiet after turning down: the last loud sweep is the best there is.
        val prev = calPrevious
        if (cov < 0.4f && prev != null) {
            finder = prev
            res = prev.resonance()
            cov = prev.coverage
            clipped = true
        }
        mode = Mode.RESULT
        found = res
        message = when {
            res == null || cov < 0.4f -> "NOT HEARD: RAISE THE ALARM VOLUME"
            clipped -> "MIC CLIPPED EVEN AT -${12 * calAttempt} dB: ROUGH ANSWER"
            else -> null
        }
        if (res != null && cov >= 0.4f) {
            resonance = res
            ctx.publish("resonanceHz", res.toInt())
            save()
        }
        ctx.redraw(0)
    }

    /** The last calibration's answer, shown with APPLY. */
    private var found: Float? = null

    /** Sets the main frequency of every pattern to the resonance. */
    private fun applyResonance() {
        val r = resonance ?: return
        for (tp in TonePattern.values()) {
            val p = tp.primary ?: continue
            values[tp]!![tp.params.indexOf(p)] = p.clamp(r)
        }
        save()
        message = "APPLIED ${r.toInt()} Hz TO ALL PATTERNS"
    }

    // ------------------------------------------------------------------- menu

    override fun menuItems(): List<Pair<String, String>> = listOf(
        "settings" to "ZOODA SETTINGS",
        "calibrate" to if (mode == Mode.CALIBRATING) "STOP CALIBRATION" else "CALIBRATION",
        "fire" to if (mode == Mode.FIRING) "STOP SOUND" else "FIRE",
    )

    override fun onMenu(id: String): Boolean {
        when (id) {
            "settings" -> if (!ctx.openPanel()) message = "OPEN THE DESKTOP"
            "calibrate" -> if (mode == Mode.CALIBRATING) endCalibration(cancelled = true) else {
                calibrate()
                ctx.openPanel() // the sweep and its answer are shown there
            }
            "fire" -> if (mode == Mode.FIRING) stopSound() else fire("FIRED BY HAND")
        }
        ctx.redraw(0)
        return false
    }

    override fun onPermissionsChanged() {
        if (calPending && ctx.sensors.spectrum.permitted) {
            calPending = false
            calibrate()
            ctx.openPanel()
        }
        ctx.redraw(0)
    }

    private fun setPattern(p: TonePattern) {
        pattern = p
        if (mode == Mode.FIRING) { synth.set(pattern, cur(), volume); synth.start() }
        save()
        ctx.redraw(0)
    }

    private fun setCommon(i: Int, v: Float) {
        common[i] = COMMON[i].clamp(v)
        if (i == 0 && mode == Mode.FIRING) synth.set(pattern, cur(), volume)
        if (i == 2 || i == 3) if (state.run == Run.RUNNING) { disarm(); arm() }
        if (i == 1 && mode == Mode.FIRING) {
            main.removeCallbacks(limitStop)
            val left = (limitS * 1000).toLong() - (SystemClock.uptimeMillis() - firedAt)
            if (limitS > 0f) main.postDelayed(limitStop, max(0L, left))
        }
    }

    // ------------------------------------------------------------------ touch

    /** One slider on screen: which value it moves and where its track is. */
    private class Slider(val param: ToneParam, val common: Int, val row: RectF, val track: RectF)

    private val sliders = ArrayList<Slider>()
    private val prevBox = RectF()
    private val nextBox = RectF()
    private val buttonA = RectF()
    private val buttonB = RectF()
    private var dragging: Slider? = null

    override fun onPanelTouch(kind: TouchKind, x: Float, y: Float): Boolean {
        when (kind) {
            TouchKind.TAP -> tap(x, y)
            TouchKind.DRAG_START -> {
                if (mode == Mode.CALIBRATING || mode == Mode.RESULT) return false
                dragging = sliders.firstOrNull { it.row.contains(x, y) && it.param.choices == null } ?: return false
                return true
            }
            TouchKind.DRAG -> dragging?.let { slide(it, x) }
            TouchKind.DRAG_END -> {
                dragging?.let { slide(it, x) }
                dragging = null
                save()
            }
        }
        return true
    }

    private fun tap(x: Float, y: Float) {
        when (mode) {
            Mode.CALIBRATING -> if (buttonA.contains(x, y)) endCalibration(cancelled = true)
            Mode.RESULT -> {
                if (buttonA.contains(x, y) && found != null && resonance != null) { applyResonance(); mode = Mode.IDLE }
                else if (buttonB.contains(x, y) || buttonA.contains(x, y)) { mode = Mode.IDLE; message = null }
            }
            else -> {
                when {
                    buttonA.contains(x, y) -> if (mode == Mode.FIRING) stopSound() else fire("FIRED BY HAND")
                    prevBox.contains(x, y) -> setPattern(TonePattern.values()[(pattern.ordinal + TonePattern.values().size - 1) % TonePattern.values().size])
                    nextBox.contains(x, y) -> setPattern(TonePattern.values()[(pattern.ordinal + 1) % TonePattern.values().size])
                    else -> sliders.firstOrNull { it.row.contains(x, y) }?.let { s ->
                        if (s.param.choices != null) {
                            val n = s.param.choices.size
                            set(s, ((value(s) + 1) % n))
                        } else if (s.track.left - s.track.height() <= x) {
                            slide(s, x)
                        }
                        save()
                    }
                }
            }
        }
        ctx.redraw(0)
    }

    private fun value(s: Slider) = if (s.common >= 0) common[s.common] else cur()[pattern.params.indexOf(s.param)]

    private fun set(s: Slider, v: Float) {
        if (s.common >= 0) setCommon(s.common, v) else {
            cur()[pattern.params.indexOf(s.param)] = s.param.clamp(v)
            if (mode == Mode.FIRING) synth.set(pattern, cur(), volume)
        }
    }

    private fun slide(s: Slider, x: Float) {
        set(s, s.param.at((x - s.track.left) / s.track.width()))
        ctx.redraw(0)
    }

    // ---------------------------------------------------------------- drawing

    private val path = Path()
    private val thick = Paint(Paint.ANTI_ALIAS_FLAG)
    private val faint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val warn = Paint(Paint.ANTI_ALIAS_FLAG)
    private val warnFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WARN }
    private var styleSrc: Paint? = null

    private fun paints(s: ToolStyle) {
        if (styleSrc === s.fill) return
        styleSrc = s.fill
        thick.set(s.fill); thick.style = Paint.Style.STROKE; thick.strokeWidth = max(3f, s.text.textSize * 0.18f)
        thick.strokeCap = Paint.Cap.ROUND
        faint.set(s.line); faint.alpha = 60
        warn.set(s.text); warn.color = WARN
    }

    override fun drawPanel(c: Canvas, r: RectF, s: ToolStyle) {
        paints(s)
        val pad = s.text.textSize * 0.5f
        val line = s.text.fontSpacing
        var y = r.top + pad - s.dim.ascent()

        // Header: name and what is happening.
        c.drawText("ZOODA", r.left + pad, y, s.dim)
        val status = when (mode) {
            Mode.FIRING -> {
                val sec = (SystemClock.uptimeMillis() - firedAt) / 1000
                val hz = synth.nowHz
                "FIRING ${if (hz > 0) "${hz.toInt()} Hz" else "..."}  ${sec}s" + if (limitS > 0) " / ${limitS.toInt()}s" else ""
            }
            Mode.CALIBRATING -> "CALIBRATING " + if (sweepHz > 0) "${sweepHz.toInt()} Hz" else "..."
            Mode.RESULT -> "CALIBRATED"
            Mode.IDLE -> when {
                state.run != Run.RUNNING -> "STOPPED"
                gHit -> "ARMED: HIT > ${fmt1(gThreshold)} g"
                else -> "READY"
            }
        }
        val sx = r.left + pad + s.dim.measureText("ZOODA  ")
        if (sx + s.text.measureText(status) < r.right - pad) c.drawText(status, sx, y, s.text)
        else { y += line; c.drawText(status, r.left + pad, y, s.text) }
        message?.let {
            y += line
            c.drawText(it, r.left + pad, y, warn)
        }
        y += s.text.descent() + pad * 0.5f

        // The big button at the bottom.
        val btnH = line * 1.6f
        val btnTop = r.bottom - pad - btnH

        if (mode == Mode.CALIBRATING || mode == Mode.RESULT) {
            drawResponse(c, RectF(r.left + pad, y + pad, r.right - pad, btnTop - pad), s)
            if (mode == Mode.CALIBRATING) {
                button(c, s, buttonA.apply { set(r.left + pad, btnTop, r.right - pad, btnTop + btnH) }, "CANCEL", false)
                buttonB.setEmpty()
            } else {
                val f = found
                val mid = r.centerX()
                if (f != null && resonance != null && message == null) {
                    button(c, s, buttonA.apply { set(r.left + pad, btnTop, mid - pad / 2, btnTop + btnH) }, "APPLY ${f.toInt()} Hz", true)
                    button(c, s, buttonB.apply { set(mid + pad / 2, btnTop, r.right - pad, btnTop + btnH) }, "CLOSE", false)
                } else {
                    button(c, s, buttonA.apply { set(r.left + pad, btnTop, r.right - pad, btnTop + btnH) }, "CLOSE", false)
                    buttonB.setEmpty()
                }
            }
            sliders.clear()
            prevBox.setEmpty(); nextBox.setEmpty()
            return
        }

        // Pattern picker.
        val pickH = line * 1.5f
        val pick = RectF(r.left + pad, y, r.right - pad, y + pickH)
        c.drawRect(pick, s.line)
        val arrowW = min(pick.width() / 4, s.text.measureText("  <  "))
        prevBox.set(pick.left, pick.top, pick.left + arrowW, pick.bottom)
        nextBox.set(pick.right - arrowW, pick.top, pick.right, pick.bottom)
        val ty = pick.centerY() - (s.text.ascent() + s.text.descent()) / 2
        c.drawText("<", prevBox.centerX() - s.text.measureText("<") / 2, ty, s.text)
        c.drawText(">", nextBox.centerX() - s.text.measureText(">") / 2, ty, s.text)
        val name = pattern.label
        c.drawText(name, pick.centerX() - s.text.measureText(name) / 2, ty, s.text)
        y = pick.bottom + pad * 0.5f

        // Sliders: the pattern's, then the common ones; two columns when wide.
        sliders.clear()
        val list = ArrayList<Pair<ToneParam, Int>>()
        for (p in pattern.params) list += p to -1
        for ((i, p) in COMMON.withIndex()) if (i != 3 || gHit) list += p to i
        val labelW = s.dim.measureText("PER OCTAVE ")
        val valueW = s.text.measureText(" 4000 Hz")
        val minCol = labelW + valueW + s.text.textSize * 6
        val cols = if (r.width() - 2 * pad >= 2 * minCol + pad * 2) 2 else 1
        val perCol = (list.size + cols - 1) / cols
        val avail = btnTop - pad - y
        val rowH = min(line * 1.5f, avail / perCol).coerceAtLeast(line * 0.95f)
        val colW = (r.width() - 2 * pad - (cols - 1) * pad * 2) / cols
        for ((k, pv) in list.withIndex()) {
            val (p, ci) = pv
            val col = k / perCol
            val left = r.left + pad + col * (colW + pad * 2)
            val top = y + (k % perCol) * rowH
            if (top + rowH > btnTop) break // does not fit: ZOOM - shows more
            val row = RectF(left, top, left + colW, top + rowH)
            val track = RectF(left + labelW, top + rowH * 0.3f, left + colW - valueW, top + rowH * 0.7f)
            val sl = Slider(p, ci, row, track)
            sliders += sl
            drawSlider(c, s, sl, value(sl))
        }

        button(c, s, buttonA.apply { set(r.left + pad, btnTop, r.right - pad, btnTop + btnH) },
            if (mode == Mode.FIRING) "STOP" else "FIRE", mode != Mode.FIRING)
        buttonB.setEmpty()
    }

    private fun drawSlider(c: Canvas, s: ToolStyle, sl: Slider, v: Float) {
        val row = sl.row
        val ty = row.centerY() - (s.text.ascent() + s.text.descent()) / 2
        c.drawText(sl.param.label, row.left, ty, s.dim)
        val text = if (sl.common == 1 && v <= 0f) "NONE" else sl.param.text(v)
        c.drawText(text, row.right - s.text.measureText(text), ty, s.text)
        val t = sl.track
        val cy = t.centerY()
        if (sl.param.choices != null) {
            // A switch: one notch per choice, the chosen one lit.
            val n = sl.param.choices.size
            for (i in 0 until n) {
                val x0 = t.left + t.width() * i / n + 2f
                val x1 = t.left + t.width() * (i + 1) / n - 2f
                c.drawLine(x0, cy, x1, cy, if (i == v.toInt()) thick else s.line)
            }
            return
        }
        c.drawLine(t.left, cy, t.right, cy, s.line)
        val x = t.left + t.width() * sl.param.pos(v).coerceIn(0f, 1f)
        c.drawLine(t.left, cy, x, cy, thick)
        c.drawCircle(x, cy, t.height() * 0.45f, s.fill)
        // Where the speaker is loudest, on every frequency slider.
        val res = resonance
        if (res != null && sl.param.unit == "Hz" && sl.param.log) {
            val rx = t.left + t.width() * sl.param.pos(res).coerceIn(0f, 1f)
            c.drawLine(rx, t.top, rx, t.bottom, warn)
        }
    }

    private fun button(c: Canvas, s: ToolStyle, b: RectF, label: String, hot: Boolean) {
        if (hot) c.drawRect(b, faint)
        c.drawRect(b, s.line)
        val p = if (hot) s.big.let { if (it.measureText(label) < b.width() * 0.9f && it.fontSpacing < b.height()) it else s.text } else s.text
        c.drawText(label, b.centerX() - p.measureText(label) / 2, b.centerY() - (p.ascent() + p.descent()) / 2, p)
    }

    /** What the microphone heard across the sweep, and where it peaked. */
    private fun drawResponse(c: Canvas, box: RectF, s: ToolStyle) {
        if (box.height() < s.text.fontSpacing * 2 || box.width() < 40f) return
        val plot = RectF(box.left, box.top, box.right, box.bottom - s.dim.fontSpacing)
        c.drawRect(plot, s.line)
        val lv: FloatArray
        val bins: Int
        synchronized(finder) { lv = finder.level.copyOf(); bins = finder.bins }
        var lo = Float.POSITIVE_INFINITY
        var hi = Float.NEGATIVE_INFINITY
        for (v in lv) if (!v.isNaN()) { lo = min(lo, v); hi = max(hi, v) }
        if (hi - lo < 30f) lo = hi - 30f
        fun xOf(hz: Float) = plot.left + plot.width() * (Math.log((hz / ToneSynth.F_MIN).toDouble()) / Math.log((ToneSynth.F_MAX / ToneSynth.F_MIN).toDouble())).toFloat()
        // Frequency labels.
        val ly = plot.bottom - s.dim.ascent()
        for (hz in floatArrayOf(300f, 500f, 1000f, 2000f, 4000f)) {
            val x = xOf(hz)
            c.drawLine(x, plot.bottom - 6f, x, plot.bottom, s.line)
            val l = MicTool.tick(hz)
            c.drawText(l, (x - s.dim.measureText(l) / 2).coerceIn(plot.left, plot.right - s.dim.measureText(l)), ly, s.dim)
        }
        if (hi > Float.NEGATIVE_INFINITY) {
            path.reset()
            var started = false
            for (b in 0 until bins) {
                val v = lv[b]
                if (v.isNaN()) continue
                val x = plot.left + plot.width() * (b + 0.5f) / bins
                val y = plot.bottom - plot.height() * 0.9f * ((v - lo) / (hi - lo)).coerceIn(0f, 1f)
                // A bin that heard nothing breaks the line rather than being bridged.
                if (!started || lv[b - 1].isNaN()) { path.moveTo(x, y); started = true } else path.lineTo(x, y)
            }
            c.drawPath(path, thick)
            c.drawText("${Math.round(hi)} dBFS", plot.left + 4f, plot.top - s.dim.ascent() + 2f, s.dim)
        }
        if (mode == Mode.CALIBRATING && sweepHz > 0f) {
            val x = xOf(sweepHz)
            c.drawLine(x, plot.top, x, plot.bottom, faint)
        }
        val f = found
        if (mode == Mode.RESULT && f != null) {
            val x = xOf(f)
            c.drawLine(x, plot.top, x, plot.bottom, warn)
            val l = "${f.toInt()} Hz"
            val w = s.big.measureText(l)
            val tx = if (x + 8f + w < plot.right) x + 8f else x - 8f - w
            c.drawText(l, tx, plot.top - s.big.ascent() + 4f, s.big)
        }
    }

    override fun onPanelClosed() {
        dragging = null
        if (mode == Mode.RESULT) mode = Mode.IDLE
        message = null
        ctx.redraw(0)
    }

    /**
     * The area itself is only an icon: a dodecahedron whose knobs light up while
     * it sounds, and one line saying what it is doing. Everything else is in the
     * panel (menu: ZOODA SETTINGS).
     */
    override fun draw(c: Canvas, r: RectF, s: ToolStyle) {
        paints(s)
        val pad = s.text.textSize * 0.5f
        val status = when (mode) {
            Mode.FIRING -> if (synth.nowHz > 0) "${synth.nowHz.toInt()} Hz" else "FIRING"
            Mode.CALIBRATING -> "CALIBRATING"
            else -> when {
                gHit && state.run == Run.RUNNING -> "ARMED ${fmt1(gThreshold)} g"
                gHit -> "DISARMED"
                else -> pattern.label
            }
        }
        val textH = s.text.fontSpacing
        val side = min(r.width() - 2 * pad, r.height() - 2 * pad - textH)
        if (side < s.text.textSize) {
            c.drawText("ZOODA", r.left + pad, r.top + pad - s.text.ascent(), s.text)
            return
        }
        val box = RectF(r.centerX() - side / 2, r.top + (r.height() - side - textH) / 2, r.centerX() + side / 2, 0f)
        box.bottom = box.top + side
        drawDodecahedron(c, box, s)
        val ty = box.bottom + textH * 0.8f
        val p = if (mode == Mode.FIRING) warn else s.text
        c.drawText(status, r.centerX() - p.measureText(status) / 2, ty, p)
    }

    /**
     * The Zooda icon: a Roman dodecahedron in outline, seen square onto one
     * face. The front face, the five faces around it and the ten-sided
     * silhouette, a round hole in every visible face (the side ones
     * foreshortened into ellipses) and a knob on every corner. Quiet it is
     * drawn in the accent colour; armed it is brighter; firing, the knobs
     * light up one after another around the rim.
     */
    private fun drawDodecahedron(c: Canvas, b: RectF, s: ToolStyle) {
        val firing = mode == Mode.FIRING
        val knobR = b.width() * 0.045f
        val rb = b.width() / 2 - knobR * 2.2f // silhouette corners, leaving room for the knobs
        val ra = rb / PHI // the front face is smaller by the golden ratio
        val cx = b.centerX()
        val cy = b.centerY()
        val stroke = Paint(thick).apply {
            strokeWidth = max(1.5f, b.width() * 0.016f)
            strokeJoin = Paint.Join.ROUND
            if (!firing && !gHit) alpha = 190
        }
        fun px(r: Float, deg: Double) = cx + r * Math.cos(Math.toRadians(deg)).toFloat()
        fun py(r: Float, deg: Double) = cy + r * Math.sin(Math.toRadians(deg)).toFloat()

        // Front face and the spokes from its corners to the rim.
        path.reset()
        for (k in 0 until 5) {
            val a = -90.0 + 72 * k
            if (k == 0) path.moveTo(px(ra, a), py(ra, a)) else path.lineTo(px(ra, a), py(ra, a))
        }
        path.close()
        // The rim: ten corners alternating between under a front corner and between two.
        for (k in 0 until 10) {
            val a = -90.0 + 36 * k
            if (k == 0) path.moveTo(px(rb, a), py(rb, a)) else path.lineTo(px(rb, a), py(rb, a))
        }
        path.close()
        for (k in 0 until 5) {
            val a = -90.0 + 72 * k
            path.moveTo(px(ra, a), py(ra, a))
            path.lineTo(px(rb, a), py(rb, a))
        }
        c.drawPath(path, stroke)

        // Holes: round in the front face, squashed towards the centre in the side faces.
        c.drawCircle(cx, cy, ra * 0.5f, stroke)
        val oval = RectF()
        for (k in 0 until 5) {
            val a = -90.0 + 72 * k + 36 // the side face's middle
            val d = (ra * 0.81f + rb) / 2 // halfway between the front edge and the rim corner
            c.save()
            c.translate(px(d, a), py(d, a))
            c.rotate(a.toFloat())
            val h = ra * 0.36f
            oval.set(-h * 0.55f, -h, h * 0.55f, h)
            c.drawOval(oval, stroke)
            c.restore()
        }

        // Knobs on the ten rim corners, just outside them, and on the five front ones.
        val lit = if (firing) (SystemClock.uptimeMillis() / 90 % 10).toInt() else -1
        for (k in 0 until 10) {
            val a = -90.0 + 36 * k
            val x = px(rb + knobR * 1.1f, a)
            val y = py(rb + knobR * 1.1f, a)
            if (firing && (k == lit || k == (lit + 5) % 10)) c.drawCircle(x, y, knobR, warnFill) else c.drawCircle(x, y, knobR, stroke)
        }
        for (k in 0 until 5) {
            val a = -90.0 + 72 * k
            c.drawCircle(px(ra, a), py(ra, a), knobR * 0.8f, if (firing) warnFill else stroke)
        }
        if (firing) ctx.redraw(90)
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        engine.stop()
        micLease?.close()
        micLease = null
        disarm()
    }

    companion object {
        private const val G = 9.80665f
        private const val CAL_GAIN = 0.3
        private const val MAX_CAL_ATTEMPTS = 3
        private const val SWEEP_S = 8.0
        private const val LEAD_MS = 600L
        private const val TAIL_MS = 500L
        private const val WARN = 0xFFFF3D7F.toInt()
        private const val PHI = 1.618034f

        /** Settings every pattern shares: indices are used above. */
        val COMMON = listOf(
            ToneParam("vol", "VOLUME", "%", 0f, 100f, 100f, step = 5f),
            ToneParam("limit", "LIMIT", "s", 0f, 600f, 60f, step = 5f),
            ToneParam("trigger", "TRIGGER", "", 0f, 1f, 0f, choices = listOf("MANUAL", "G-HIT")),
            ToneParam("g", "HIT ABOVE", "g", 1.5f, 8f, 3f, step = 0.1f),
        )

        private fun fmt1(v: Float) = String.format(Locale.US, "%.1f", v)
    }
}
