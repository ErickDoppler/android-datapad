package com.example.datapad.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

/** The shapes of wave the generators make. */
enum class Wave(val label: String) { SINE("SINE"), SQUARE("SQUARE"), TRIANGLE("TRIANGLE"), SAW("SAW") }

/** What a sweep does with its frequency range each [GenSetup.timeS] seconds. */
enum class SweepShape(val label: String) { UP("UP"), DOWN("DOWN"), UP_DOWN("UP-DOWN") }

/**
 * Everything the generators are told. A tone is [sweep] false and sounds [lo]; a sweep runs
 * from [lo] to [hi] in [timeS] seconds, logarithmically or linearly.
 */
data class GenSetup(
    val wave: Wave = Wave.SINE,
    val lo: Float = 1000f,
    val hi: Float = 4000f,
    val timeS: Float = 5f,
    val shape: SweepShape = SweepShape.UP,
    val log: Boolean = true,
    val sweep: Boolean = false,
    val level: Float = 0.25f,
)

/**
 * Makes a continuous tone or a repeating sweep, sample by sample. The frequency is a pure
 * function of time since [start], and the phase is integrated from it, so a sweep has no
 * clicks and a late buffer does not stretch it. [render] runs on the audio thread; [set]
 * may be called from any.
 */
class SignalGen(private val sampleRate: Int) {

    @Volatile
    private var setup = GenSetup()
    private var n = 0L
    private var phase = 0.0

    /** The frequency sounding now, for the display. */
    @Volatile
    var nowHz = 0f
        private set

    fun set(s: GenSetup) {
        setup = s.copy(level = s.level.coerceIn(0f, 1f))
    }

    fun start() {
        n = 0
        phase = 0.0
    }

    fun render(out: FloatArray, count: Int) {
        val s = setup
        var f = 0.0
        for (i in 0 until count) {
            f = frequencyAt(s, n.toDouble() / sampleRate)
            phase += f / sampleRate
            phase -= floor(phase)
            val ramp = minOf(1.0, n.toDouble() / (sampleRate * RAMP_S))
            out[i] = (wave(s.wave, phase) * s.level * ramp).toFloat()
            n++
        }
        nowHz = f.toFloat()
    }

    companion object {
        const val F_MIN = 20f
        const val F_MAX = 20000f
        const val RAMP_S = 0.01

        /** The frequency at [t] seconds in. Pure. */
        fun frequencyAt(s: GenSetup, t: Double): Double {
            val lo = s.lo.toDouble().coerceIn(F_MIN.toDouble(), F_MAX.toDouble())
            if (!s.sweep) return lo
            val hi = s.hi.toDouble().coerceIn(F_MIN.toDouble(), F_MAX.toDouble())
            val period = s.timeS.toDouble().coerceAtLeast(0.1)
            val p = (t % period) / period // 0..1 through the sweep
            val x = when (s.shape) {
                SweepShape.UP -> p
                SweepShape.DOWN -> 1 - p
                SweepShape.UP_DOWN -> if (p < 0.5) p * 2 else 2 - p * 2
            }
            return if (s.log) lo * (hi / lo).pow(x) else lo + (hi - lo) * x
        }

        /** One sample of [w] at [ph], a phase in 0..1: -1..1. */
        fun wave(w: Wave, ph: Double): Double = when (w) {
            Wave.SINE -> sin(2 * PI * ph)
            Wave.SQUARE -> if (ph < 0.5) 1.0 else -1.0
            Wave.TRIANGLE -> 4 * abs(ph - 0.5) - 1
            Wave.SAW -> 2 * ph - 1
        }

        /**
         * The frequency one press of + or - moves to: three significant digits, so every press
         * is a visible change and the step grows with the number. Pure.
         */
        fun nudge(hz: Float, dir: Int): Float {
            val step = 10.0.pow(floor(log10(hz.toDouble().coerceAtLeast(1.0))) - 2).coerceAtLeast(1.0)
            return (hz + dir * step).toFloat().coerceIn(F_MIN, F_MAX)
        }
    }
}
