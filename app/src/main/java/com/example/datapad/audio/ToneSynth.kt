package com.example.datapad.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** One adjustable value of a pattern: a slider in the Zooda panel. */
class ToneParam(
    val id: String,
    val label: String,
    val unit: String,
    val min: Float,
    val max: Float,
    val def: Float,
    /** Slider moves on a log scale (frequencies). */
    val log: Boolean = false,
    val step: Float = 1f,
    /** A switch rather than a number: value is the index into these. */
    val choices: List<String>? = null,
) {
    fun clamp(v: Float): Float {
        val c = v.coerceIn(min, max)
        return if (step > 0f) (Math.round(c / step) * step).coerceIn(min, max) else c
    }

    /** Slider position 0..1 of [v]. */
    fun pos(v: Float): Float = if (log) (Math.log((v / min).toDouble()) / Math.log((max / min).toDouble())).toFloat()
    else (v - min) / (max - min)

    /** Value at slider position [p] (0..1), stepped. */
    fun at(p: Float): Float {
        val q = p.coerceIn(0f, 1f)
        val raw = if (log) min * (max / min).pow(q) else min + (max - min) * q
        return clamp(raw)
    }

    fun text(v: Float): String = choices?.getOrNull(v.toInt()) ?: when {
        unit == "Hz" -> "${v.toInt()} Hz"
        step < 1f -> String.format(java.util.Locale.US, "%.1f %s", v, unit).trim()
        else -> "${v.toInt()} $unit".trim()
    }
}

/** The sound shapes Zooda can make. Adding one here adds it to the picker. */
enum class TonePattern(val id: String, val label: String, val params: List<ToneParam>) {
    SINGLE("single", "SINGLE TONE", listOf(freq("f", "FREQ", 2500f), ms("on", "ON", 1000f, 20f), ms("off", "OFF", 0f, 0f))),
    DOUBLE("double", "DOUBLE TONE", listOf(freq("f1", "FREQ 1", 2500f), freq("f2", "FREQ 2", 3150f), ms("on", "ON", 1000f, 20f), ms("off", "OFF", 0f, 0f))),
    TRIPLE("triple", "TRIPLE TONE", listOf(freq("f1", "FREQ 1", 2500f), freq("f2", "FREQ 2", 3150f), freq("f3", "FREQ 3", 3750f), ms("on", "ON", 1000f, 20f), ms("off", "OFF", 0f, 0f))),
    SWITCH("switch", "TONE SWITCH", listOf(freq("f1", "HIGH", 2500f), freq("f2", "LOW", 1900f), ms("hold", "EACH", 400f, 30f, 3000f), ms("glide", "GLIDE", 0f, 0f, 1000f))),
    SHEPARD("shepard", "SHEPARD TONE", listOf(
        freq("f", "CENTRE", 1500f),
        ToneParam("layers", "OCTAVES", "", 2f, 6f, 4f),
        ToneParam("speed", "PER OCTAVE", "s", 0.5f, 20f, 4f, step = 0.5f),
        ToneParam("dir", "DIRECTION", "", 0f, 1f, 1f, choices = listOf("DOWN", "UP")),
    )),
    CHIRP("chirp", "CHIRP TONE", listOf(
        freq("from", "FROM", 2000f), freq("to", "TO", 4000f),
        ms("len", "CHIRP", 80f, 10f, 1000f), ToneParam("count", "CHIRPS", "", 1f, 10f, 3f),
        ms("gap", "GAP", 150f, 0f, 2000f), ms("pause", "PAUSE", 1000f, 0f, 5000f),
    )),
    CRICKET("cricket", "CRICKET TONE", listOf(
        freq("f", "FREQ", 4000f), ms("pulse", "PULSE", 20f, 3f, 200f), ToneParam("count", "PULSES", "", 1f, 12f, 4f),
        ms("gap", "PULSE GAP", 15f, 3f, 200f), ms("pause", "PAUSE", 350f, 20f, 5000f),
    )),
    SWEEP("sweep", "FREQUENCY SWEEP", listOf(
        freq("lo", "LOW", 300f), freq("hi", "HIGH", 4000f),
        ToneParam("time", "TIME", "s", 0.1f, 30f, 2f, step = 0.1f),
        ToneParam("shape", "SHAPE", "", 0f, 2f, 0f, choices = listOf("UP", "DOWN", "UP-DOWN")),
        ToneParam("scale", "SCALE", "", 0f, 1f, 0f, choices = listOf("LOG", "LINEAR")),
    )),
    LRAD("lrad", "LRAD PATTERN", listOf(
        freq("f", "CENTRE", 2500f), ToneParam("depth", "DEPTH", "Hz", 0f, 1500f, 600f, step = 10f),
        ToneParam("rate", "WARBLE", "Hz", 1f, 40f, 12f), ms("burst", "BURST", 1500f, 50f, 5000f), ms("gap", "GAP", 500f, 0f, 5000f),
    ));

    /** The parameter calibration sets to the speaker's resonance, or null. */
    val primary: ToneParam? get() = params.firstOrNull { it.unit == "Hz" && it.log }

    companion object {
        fun of(id: String?): TonePattern = values().firstOrNull { it.id == id } ?: SINGLE
    }
}

private fun freq(id: String, label: String, def: Float) =
    ToneParam(id, label, "Hz", ToneSynth.F_MIN, ToneSynth.F_MAX, def, log = true, step = 5f)

private fun ms(id: String, label: String, def: Float, min: Float, max: Float = 5000f) =
    ToneParam(id, label, "ms", min, max, def, step = if (max <= 200f) 1f else 10f)

/**
 * Makes the sound of one [TonePattern], sample by sample, as a pure function
 * of time since [start]: patterns are periodic in time, never in samples
 * written, so a late buffer does not stretch a rhythm. Phase-continuous
 * oscillators and 4 ms ramps on every edge keep it free of clicks.
 *
 * [render] runs on the audio thread; [set] may be called from any thread and
 * takes effect at the next buffer.
 */
class ToneSynth(private val sampleRate: Int) {

    private class Setup(val pattern: TonePattern, val v: FloatArray, val gain: Float)

    @Volatile
    private var setup = Setup(TonePattern.SINGLE, defaults(TonePattern.SINGLE), 1f)

    private var n = 0L // samples since start
    private val phase = DoubleArray(MAX_OSC)

    /** The frequency sounding now, for the display. */
    @Volatile
    var nowHz = 0f
        private set

    fun set(pattern: TonePattern, values: FloatArray, gain: Float) {
        setup = Setup(pattern, values.copyOf(), gain.coerceIn(0f, 1f))
    }

    fun start() {
        n = 0
        phase.fill(0.0)
    }

    private val f = FloatArray(MAX_OSC)
    private val w = FloatArray(MAX_OSC)

    fun render(out: FloatArray, count: Int) {
        val s = setup
        val v = s.v
        for (i in 0 until count) {
            val t = n.toDouble() / sampleRate
            val osc = frame(s.pattern, v, t)
            var sum = 0.0
            var wsum = 0f
            for (k in 0 until osc) {
                phase[k] += 2 * PI * f[k] / sampleRate
                if (phase[k] > 2 * PI) phase[k] -= 2 * PI
                sum += w[k] * sin(phase[k])
                wsum += w[k]
            }
            // The gate is folded into the weights; normalise by the number of voices, not by the gate.
            out[i] = (sum * env * s.gain / voices(s.pattern, v, osc, wsum)).toFloat()
            n++
        }
        nowHz = if (env > 0f) f[0] else 0f
    }

    private var env = 0f

    /** Normaliser: a chord of k voices is scaled by 1/k so it never clips. */
    private fun voices(p: TonePattern, v: FloatArray, osc: Int, wsum: Float): Float =
        if (p == TonePattern.SHEPARD) (v[1] / 2f).coerceAtLeast(1f) else osc.toFloat().coerceAtLeast(1f)

    /** Fills [f] and [w] for time [t], sets [env]; returns the number of oscillators. */
    private fun frame(p: TonePattern, v: FloatArray, t: Double): Int {
        when (p) {
            TonePattern.SINGLE, TonePattern.DOUBLE, TonePattern.TRIPLE -> {
                val k = p.params.size - 2
                for (i in 0 until k) { f[i] = v[i]; w[i] = 1f }
                env = gate(t, v[k] / 1000.0, v[k + 1] / 1000.0)
                return k
            }
            TonePattern.SWITCH -> {
                val hold = v[2] / 1000.0
                val glide = min(v[3] / 1000.0, hold)
                val period = 2 * hold
                val x = t % period
                val first = x < hold
                val into = if (first) x else x - hold
                val from = if (first) v[1] else v[0]
                val to = if (first) v[0] else v[1]
                f[0] = if (glide > 0 && into < glide) (from + (to - from) * (into / glide)).toFloat() else to
                w[0] = 1f
                env = 1f
                return 1
            }
            TonePattern.SHEPARD -> {
                val layers = v[1].toInt()
                val pos = frac(t / v[2]).let { if (v[3] >= 0.5f) it else 1 - it }
                val low = v[0] / 2.0.pow(layers / 2.0)
                for (k in 0 until layers) {
                    val x = (k + pos) / layers
                    f[k] = (low * 2.0.pow(k + pos)).toFloat()
                    w[k] = (0.5 - 0.5 * cos(2 * PI * x)).toFloat() // fades in at the bottom, out at the top
                }
                env = 1f
                return layers
            }
            TonePattern.CHIRP -> {
                val len = v[2] / 1000.0
                val count = v[3].toInt()
                val gap = v[4] / 1000.0
                val pause = v[5] / 1000.0
                val group = count * len + (count - 1) * gap + pause
                val x = t % group
                val slot = len + gap
                val i = floor(x / slot).toInt()
                val into = x - i * slot
                if (i < count && into < len) {
                    val u = into / len
                    f[0] = (v[0] * (v[1] / v[0]).toDouble().pow(u)).toFloat()
                    env = sin(PI * u).toFloat() // a bird's chirp swells and fades
                } else {
                    env = 0f
                }
                w[0] = 1f
                return 1
            }
            TonePattern.CRICKET -> {
                val pulse = v[1] / 1000.0
                val count = v[2].toInt()
                val gap = v[3] / 1000.0
                val pause = v[4] / 1000.0
                val group = count * pulse + (count - 1) * gap + pause
                val x = t % group
                val slot = pulse + gap
                val i = floor(x / slot).toInt()
                val into = x - i * slot
                f[0] = v[0]
                w[0] = 1f
                env = if (i < count && into < pulse) edge(into, pulse) else 0f
                return 1
            }
            TonePattern.SWEEP -> {
                val time = v[2].toDouble()
                val u = when (v[3].toInt()) {
                    0 -> frac(t / time)
                    1 -> 1 - frac(t / time)
                    else -> frac(t / (2 * time)).let { if (it < 0.5) it * 2 else 2 - it * 2 }
                }
                f[0] = if (v[4] < 0.5f) (v[0] * (v[1] / v[0]).toDouble().pow(u)).toFloat()
                else (v[0] + (v[1] - v[0]) * u).toFloat()
                w[0] = 1f
                env = 1f
                return 1
            }
            TonePattern.LRAD -> {
                f[0] = (v[0] + v[1] * sin(2 * PI * v[2] * t)).toFloat().coerceIn(F_MIN / 2, F_MAX * 1.5f)
                w[0] = 1f
                env = gate(t, v[3] / 1000.0, v[4] / 1000.0)
                return 1
            }
        }
    }

    /** On for [on] s, off for [off] s, with ramps; off = 0 means continuous. */
    private fun gate(t: Double, on: Double, off: Double): Float {
        if (off <= 0.0) return 1f
        val x = t % (on + off)
        return if (x < on) edge(x, on) else 0f
    }

    /** 1 inside a pulse of [len] s, ramping over the first and last [RAMP_S]. */
    private fun edge(x: Double, len: Double): Float {
        val r = min(RAMP_S, len / 2)
        return when {
            x < r -> (x / r).toFloat()
            x > len - r -> ((len - x) / r).toFloat().coerceAtLeast(0f)
            else -> 1f
        }
    }

    private fun frac(x: Double) = x - floor(x)

    companion object {
        const val F_MIN = 300f
        const val F_MAX = 4000f
        const val MAX_OSC = 6
        const val RAMP_S = 0.004

        fun defaults(p: TonePattern) = FloatArray(p.params.size) { p.params[it].def }
    }
}
