package com.example.datapad.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * One analysed moment of sound. [db] holds [columns] log-spaced bands from
 * [fMin] to [fMax], in dB relative to a full-scale sine (dBFS). Treat it as
 * immutable: it is shared by every area that shows the microphone.
 */
class SpectrumFrame(
    val db: FloatArray,
    val fMin: Float,
    val fMax: Float,
    /** Strongest frequency, refined between bins, and its level. */
    val peakHz: Float,
    val peakDb: Float,
    /** Level of the whole block, dBFS (a full-scale sine reads -3). */
    val rmsDb: Float,
    /** Frames per second this stream delivers: sampleRate / hop. */
    val frameRate: Float,
)

/**
 * Turns a stream of samples into [SpectrumFrame]s: every [hop] samples, a
 * Hann-windowed FFT of the last [n], each band of the log axis taking the
 * strongest bin it covers (or, where bands are narrower than a bin at the
 * bottom, the level interpolated at its centre).
 *
 * Pure Kotlin and single-threaded: the microphone thread owns it.
 */
class SpectrumAnalyzer(
    val sampleRate: Int,
    val n: Int = 4096,
    val hop: Int = 2048,
    val columns: Int = 512,
    val fMin: Float = 20f,
    fMax: Float = 22_000f,
) {
    val fMax: Float = min(fMax, sampleRate / 2f)
    private val df = sampleRate.toFloat() / n

    private val fft = Fft(n)
    private val window = FloatArray(n) { (0.5 - 0.5 * cos(2 * PI * it / n)).toFloat() }
    private val ring = FloatArray(n)
    private var pos = 0
    private var filled = 0
    private var sinceFrame = 0

    private val re = FloatArray(n)
    private val im = FloatArray(n)
    private val power = FloatArray(n / 2 + 1)

    // Each column covers bins [lo, hi]; narrow columns interpolate at centre.
    private val colLo = IntArray(columns)
    private val colHi = IntArray(columns)
    private val colCentre = FloatArray(columns)

    /** Power of a full-scale sine after the window and FFT: (N/2 * coherent gain 0.5)^2. */
    private val fullScale = (n / 4.0).pow(2).toFloat()

    init {
        val ratio = this.fMax / fMin
        for (c in 0 until columns) {
            val f0 = fMin * ratio.pow(c.toFloat() / columns)
            val f1 = fMin * ratio.pow((c + 1).toFloat() / columns)
            colLo[c] = (f0 / df).toInt().coerceIn(0, n / 2)
            colHi[c] = (f1 / df).toInt().coerceIn(0, n / 2)
            colCentre[c] = sqrt(f0 * f1) / df
        }
    }

    /** x position (0..1) of [hz] on this analyzer's log axis. */
    fun xOf(hz: Float): Float = (ln(hz / fMin) / ln(fMax / fMin))

    /** Feed [count] samples (-1..1); calls [out] for every completed frame. */
    fun feed(samples: FloatArray, count: Int, out: (SpectrumFrame) -> Unit) {
        for (i in 0 until count) {
            ring[pos] = samples[i]
            pos = (pos + 1) % n
            if (filled < n) filled++
            if (++sinceFrame >= hop && filled == n) {
                sinceFrame = 0
                out(analyze())
            }
        }
    }

    private fun analyze(): SpectrumFrame {
        var sumSq = 0.0
        for (i in 0 until n) {
            val s = ring[(pos + i) % n] // oldest first
            sumSq += s * s
            re[i] = s * window[i]
            im[i] = 0f
        }
        fft.transform(re, im)
        var peakK = 1
        for (k in 0..n / 2) {
            power[k] = (re[k] * re[k] + im[k] * im[k]) / fullScale
            if (k >= 1 && power[k] > power[peakK]) peakK = k
        }

        val db = FloatArray(columns)
        for (c in 0 until columns) {
            val p = if (colHi[c] - colLo[c] >= 1) {
                var m = 0f
                for (k in colLo[c]..colHi[c]) m = max(m, power[k])
                m
            } else {
                // Narrower than a bin: interpolate between the two nearest.
                val x = colCentre[c]
                val k = floor(x).toInt().coerceIn(0, n / 2 - 1)
                val t = x - k
                power[k] * (1 - t) + power[k + 1] * t
            }
            db[c] = toDb(p)
        }

        // Quadratic interpolation of the peak on the dB curve: frequency to a
        // fraction of a bin, level corrected for where between bins it fell.
        var peakHz = peakK * df
        var peakDb = toDb(power[peakK])
        if (peakK in 1 until n / 2) {
            val a = toDb(power[peakK - 1])
            val b = peakDb
            val g = toDb(power[peakK + 1])
            val d = a - 2 * b + g
            if (d < 0f) {
                val p = (0.5f * (a - g) / d).coerceIn(-0.5f, 0.5f)
                peakHz = (peakK + p) * df
                peakDb = b - 0.25f * (a - g) * p
            }
        }
        val rms = sqrt(sumSq / n).toFloat()
        // A full-scale sine has RMS 1/sqrt(2): reads -3 dBFS like most meters' "RMS" scale.
        return SpectrumFrame(db, fMin, fMax, peakHz, peakDb, toDb(rms * rms), sampleRate.toFloat() / hop)
    }

    companion object {
        const val FLOOR_DB = -140f

        fun toDb(power: Float): Float = if (power <= 1e-14f) FLOOR_DB else max(FLOOR_DB, 10f * log10(power))
    }
}
