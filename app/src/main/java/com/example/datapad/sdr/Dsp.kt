package com.example.datapad.sdr

import com.example.datapad.audio.Fft
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * How a channel is turned into sound. The widths are the steps the bandwidth
 * moves through; the first is the narrowest.
 */
enum class Mode(val label: String, val widths: IntArray, val defaultWidth: Int) {
    WFM("WFM", intArrayOf(120_000, 150_000, 180_000, 200_000), 180_000),
    NFM("NFM", intArrayOf(6_000, 8_500, 12_500, 15_000), 12_500),
    AM("AM", intArrayOf(3_000, 5_000, 6_000, 9_000, 12_000), 9_000),
    USB("USB", intArrayOf(1_800, 2_400, 3_000, 3_600), 2_400),
    LSB("LSB", intArrayOf(1_800, 2_400, 3_000, 3_600), 2_400);

    /** The width in [widths] nearest [hz]. */
    fun nearest(hz: Int): Int = widths.minByOrNull { Math.abs(it - hz) } ?: defaultWidth

    companion object {
        fun of(name: String?): Mode = values().firstOrNull { it.name == name } ?: WFM
    }
}

/** Filter design. Pure maths. */
object Fir {
    /** A Hamming-windowed sinc low-pass of an odd [taps], passing DC at unity. */
    fun lowpass(taps: Int, cutoffHz: Double, fs: Double): FloatArray {
        val n = taps or 1
        val m = (n - 1) / 2
        val fc = (cutoffHz / fs).coerceIn(1e-5, 0.499)
        val h = DoubleArray(n)
        var sum = 0.0
        for (i in 0 until n) {
            val k = i - m
            val sinc = if (k == 0) 2 * fc else sin(2 * PI * fc * k) / (PI * k)
            h[i] = sinc * (0.54 - 0.46 * cos(2 * PI * i / (n - 1)))
            sum += h[i]
        }
        return FloatArray(n) { (h[it] / sum).toFloat() }
    }
}

/** A streaming low-pass that keeps every [factor]th output, on interleaved I/Q. */
class ComplexDecimator(private val taps: FloatArray, private val factor: Int) {
    private val n = taps.size
    private val bi = FloatArray(2 * n)
    private val bq = FloatArray(2 * n)
    private var idx = 0
    private var phase = 0

    /** Filters [count] complex samples of [src]; writes the kept ones to [dst]; returns how many. */
    fun process(src: FloatArray, count: Int, dst: FloatArray): Int {
        var out = 0
        for (s in 0 until count) {
            val i = src[2 * s]
            val q = src[2 * s + 1]
            bi[idx] = i; bi[idx + n] = i
            bq[idx] = q; bq[idx + n] = q
            idx = if (idx + 1 == n) 0 else idx + 1
            if (++phase >= factor) {
                phase = 0
                // The last n samples run from [idx] (oldest) to [idx + n - 1] (newest).
                var ai = 0f
                var aq = 0f
                val top = idx + n - 1
                for (k in 0 until n) {
                    val t = taps[k]
                    ai += t * bi[top - k]
                    aq += t * bq[top - k]
                }
                dst[2 * out] = ai
                dst[2 * out + 1] = aq
                out++
            }
        }
        return out
    }
}

/** The same on a real signal. */
class RealDecimator(private val taps: FloatArray, private val factor: Int) {
    private val n = taps.size
    private val b = FloatArray(2 * n)
    private var idx = 0
    private var phase = 0

    fun process(src: FloatArray, count: Int, dst: FloatArray): Int {
        var out = 0
        for (s in 0 until count) {
            val x = src[s]
            b[idx] = x; b[idx + n] = x
            idx = if (idx + 1 == n) 0 else idx + 1
            if (++phase >= factor) {
                phase = 0
                var a = 0f
                val top = idx + n - 1
                for (k in 0 until n) a += taps[k] * b[top - k]
                dst[out++] = a
            }
        }
        return out
    }
}

/**
 * The power spectrum of a block of I/Q: [size] bins from -rate/2 to +rate/2
 * (the left edge is the lowest frequency), in dB relative to a full-scale tone,
 * so a signal at the ADC's limit reads 0 and the 8-bit floor reads about -50.
 */
class IqSpectrum(val size: Int = 1024) {
    private val fft = Fft(size)
    private val re = FloatArray(size)
    private val im = FloatArray(size)
    private val window = FloatArray(size) { (0.5 - 0.5 * cos(2 * PI * it / size)).toFloat() }
    private val sumW = window.sum()

    /** Transforms the first [size] complex samples of [iq] (interleaved) into [out] (length [size]). */
    fun compute(iq: FloatArray, out: FloatArray) {
        for (i in 0 until size) {
            re[i] = iq[2 * i] * window[i]
            im[i] = iq[2 * i + 1] * window[i]
        }
        fft.transform(re, im)
        val norm = sumW * sumW
        for (k in 0 until size) {
            val b = (k + size / 2) % size
            val p = (re[b] * re[b] + im[b] * im[b]) / norm
            out[k] = (10.0 * log10(p.toDouble() + 1e-12)).toFloat()
        }
    }
}

/**
 * One channel out of the band: shifts it to zero, narrows it, demodulates it
 * and gates it with the squelch. Input is I/Q at [fsIn]; output is mono audio
 * at [AUDIO_RATE]. Not thread safe: the DSP thread owns it.
 *
 * The first stage is a plain average over groups of samples, which is cheap
 * and leaves the channel clean; the second is a proper FIR at the lower rate.
 */
class Channel(private val fsIn: Int = SdrReceiver.RATE) {

    var mode = Mode.WFM; private set
    var bandwidth = 180_000; private set
    private var offsetHz = 0
    private var sqlOn = false
    private var sqlDb = -40f

    /** The channel's power in dB relative to full scale, smoothed. */
    var levelDb = -120f; private set

    /** True while the squelch lets sound through (always, with it off). */
    var open = true; private set

    // First stage.
    private var groupSize = 8
    private var rotRe = 1.0
    private var rotIm = 0.0
    private var stepRe = 1.0
    private var stepIm = 0.0
    private var sumI = 0f
    private var sumQ = 0f
    private var inGroup = 0
    private var stageA = FloatArray(0)

    // Second stage and what follows it.
    private var dec: ComplexDecimator = ComplexDecimator(floatArrayOf(1f), 1)
    private var stageB = FloatArray(0)
    private var audioDec: RealDecimator? = null
    private var raw = FloatArray(0)
    private var rawDec = FloatArray(0)

    // Demodulator state.
    private var prevI = 0f
    private var prevQ = 0f
    private var amAvg = 0f
    private var agc = 1f
    private var deemph = 0f
    private var deemphK = 0f
    private var gate = 1f
    private var shiftRe = 1.0
    private var shiftIm = 0.0
    private var shiftStepRe = 1.0
    private var shiftStepIm = 0.0

    /** Output of the last [process]. */
    var audio = FloatArray(0); private set

    init {
        configure(Mode.WFM, 180_000, 0, false, -40f)
    }

    fun configure(mode: Mode, bandwidthHz: Int, offsetHz: Int, squelchOn: Boolean, squelchDb: Float) {
        sqlOn = squelchOn
        sqlDb = squelchDb
        val rebuild = mode != this.mode || bandwidthHz != bandwidth || stageA.isEmpty()
        if (offsetHz != this.offsetHz || rebuild) {
            this.offsetHz = offsetHz
            // A sideband is moved to sit on zero as a whole, and moved back after the filter.
            val ssb = when (mode) { Mode.USB -> bandwidthHz / 2; Mode.LSB -> -bandwidthHz / 2; else -> 0 }
            val w = 2 * PI * (offsetHz + ssb) / fsIn
            stepRe = cos(w); stepIm = -sin(w)
        }
        if (!rebuild) return
        this.mode = mode
        bandwidth = bandwidthHz
        groupSize = if (mode == Mode.WFM) 4 else 8
        val ra = fsIn / groupSize
        val taps: FloatArray
        val factor: Int
        if (mode == Mode.WFM) {
            taps = Fir.lowpass(31, bandwidthHz / 2.0, ra.toDouble())
            factor = 1
        } else {
            taps = Fir.lowpass(min(255, max(63, ra * 4 / (bandwidthHz / 2).coerceAtLeast(500))) or 1, bandwidthHz / 2.0, ra.toDouble())
            factor = ra / AUDIO_RATE
        }
        dec = ComplexDecimator(taps, factor)
        val rb = ra / factor
        audioDec = if (mode == Mode.WFM) RealDecimator(Fir.lowpass(63, 15_000.0, rb.toDouble()), rb / AUDIO_RATE) else null
        deemphK = (1.0 - Math.exp(-1.0 / (AUDIO_RATE * 50e-6))).toFloat()
        val maxIn = 1 shl 16
        stageA = FloatArray(2 * (maxIn / groupSize + 2))
        stageB = FloatArray(2 * (maxIn / groupSize / factor + 2))
        raw = FloatArray(maxIn / groupSize / factor + 2)
        rawDec = FloatArray(maxIn / groupSize / factor / (rb / AUDIO_RATE) + 2)
        audio = FloatArray(rawDec.size.coerceAtLeast(raw.size))
        sumI = 0f; sumQ = 0f; inGroup = 0
        prevI = 0f; prevQ = 0f
        amAvg = 0f; agc = 1f; deemph = 0f
        // The way back: audio frequency f sits at f - width/2 after the filter, and goes back up by width/2.
        val half = 2 * PI * (bandwidthHz / 2.0) / (fsIn.toDouble() / groupSize / factor)
        val sign = if (mode == Mode.LSB) -1.0 else 1.0
        shiftStepRe = cos(half); shiftStepIm = sign * sin(half)
        shiftRe = 1.0; shiftIm = 0.0
    }

    /** Takes [count] complex samples of [iq] (at most 65536); the sound is in [audio], and its length is returned. */
    fun process(iq: FloatArray, count: Int): Int {
        // Shift by the offset and average down.
        var na = 0
        var rr = rotRe
        var ri = rotIm
        val sr = stepRe
        val si = stepIm
        var gi = sumI
        var gq = sumQ
        var g = inGroup
        for (s in 0 until count) {
            val xi = iq[2 * s]
            val xq = iq[2 * s + 1]
            gi += (xi * rr - xq * ri).toFloat()
            gq += (xi * ri + xq * rr).toFloat()
            val nr = rr * sr - ri * si
            ri = rr * si + ri * sr
            rr = nr
            if (++g == groupSize) {
                stageA[2 * na] = gi / groupSize
                stageA[2 * na + 1] = gq / groupSize
                na++
                gi = 0f; gq = 0f; g = 0
            }
        }
        sumI = gi; sumQ = gq; inGroup = g
        val mag = sqrt(rr * rr + ri * ri)
        rotRe = rr / mag
        rotIm = ri / mag

        val nb = dec.process(stageA, na, stageB)
        if (nb == 0) return 0

        // The channel's power, for the meter and the squelch.
        var p = 0.0
        for (k in 0 until nb) p += (stageB[2 * k] * stageB[2 * k] + stageB[2 * k + 1] * stageB[2 * k + 1]).toDouble()
        val db = (10.0 * log10(p / nb + 1e-12)).toFloat()
        levelDb = if (levelDb < -119f) db else levelDb + (db - levelDb) * 0.4f
        open = !sqlOn || (if (open) levelDb >= sqlDb - 2f else levelDb >= sqlDb)

        val n = when (mode) {
            Mode.WFM -> {
                for (k in 0 until nb) raw[k] = discriminate(stageB[2 * k], stageB[2 * k + 1]) / WFM_SWING
                val m = audioDec!!.process(raw, nb, rawDec)
                for (k in 0 until m) {
                    deemph += deemphK * (rawDec[k] - deemph)
                    audio[k] = deemph
                }
                m
            }
            Mode.NFM -> {
                for (k in 0 until nb) audio[k] = discriminate(stageB[2 * k], stageB[2 * k + 1]) / NFM_SWING
                nb
            }
            Mode.AM -> {
                for (k in 0 until nb) {
                    val env = hypot(stageB[2 * k], stageB[2 * k + 1])
                    if (amAvg == 0f) amAvg = env
                    amAvg +=0.002f * (env - amAvg)
                    audio[k] = (env - amAvg) / max(amAvg, 1e-3f) * 0.6f
                }
                nb
            }
            Mode.USB, Mode.LSB -> {
                var r = shiftRe
                var i = shiftIm
                var peak = 0f
                for (k in 0 until nb) {
                    // Centre the sideband, it has already been filtered at half a width either side of zero.
                    val xi = stageB[2 * k]
                    val xq = stageB[2 * k + 1]
                    val v = (xi * r - xq * i).toFloat()
                    val nr = r * shiftStepRe - i * shiftStepIm
                    i = r * shiftStepIm + i * shiftStepRe
                    r = nr
                    audio[k] = v
                    if (Math.abs(v) > peak) peak = Math.abs(v)
                }
                val m = sqrt(r * r + i * i)
                shiftRe = r / m; shiftIm = i / m
                // Slow automatic gain: the loudest recent peak sets the level.
                val want = 0.5f / max(peak, 1e-4f)
                agc += (min(want, 2000f) - agc) * (if (want < agc) 0.2f else 0.01f)
                for (k in 0 until nb) audio[k] *= agc
                nb
            }
        }
        // The squelch: a short ramp so opening and closing do not click.
        val target = if (open) 1f else 0f
        for (k in 0 until n) {
            gate += (target - gate) * 0.01f
            audio[k] = (audio[k] * gate).coerceIn(-1f, 1f)
        }
        return n
    }

    /** The phase step between this sample and the last, in radians (-pi..pi). */
    private fun discriminate(i: Float, q: Float): Float {
        val d = atan2(q * prevI - i * prevQ, i * prevI + q * prevQ)
        prevI = i; prevQ = q
        return d
    }

    companion object {
        const val AUDIO_RATE = 32_000

        /** The phase step per sample at full deviation: 75 kHz of 256 kHz, and 5 kHz of 32 kHz. */
        private val WFM_SWING = (2 * PI * 75_000 / 256_000).toFloat()
        private val NFM_SWING = (2 * PI * 5_000 / 32_000).toFloat()
    }
}
