package com.example.datapad.audio

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow

/**
 * Finds where a speaker is loudest from what the microphone heard while a
 * steady-level sweep played. Each heard frame gives the loudest frequency
 * inside the sweep's band and its level; the band is cut into [bins] log
 * bins, each keeping the loudest it heard.
 *
 * Binning by the frequency *heard*, not the one being played, makes the
 * result immune to the output-to-input latency of the phone.
 *
 * Pure; one per calibration.
 */
class ResonanceFinder(val fLo: Float = ToneSynth.F_MIN, val fHi: Float = ToneSynth.F_MAX, val bins: Int = 48) {

    val level = FloatArray(bins) { Float.NaN }
    private val bestHz = FloatArray(bins)
    var frames = 0
        private set
    var clipped = 0
        private set

    fun binOf(hz: Float): Int = (bins * ln(hz / fLo) / ln(fHi / fLo)).toInt()

    fun centre(bin: Int): Float = fLo * (fHi / fLo).pow((bin + 0.5f) / bins)

    /** One heard frame: the loudest frequency in band, its level (dBFS), the block's RMS. */
    fun add(hz: Float, db: Float, rmsDb: Float) {
        frames++
        if (db > CLIP_DB || rmsDb > CLIP_RMS_DB) clipped++
        if (hz < fLo || hz > fHi) return
        val b = binOf(hz).coerceIn(0, bins - 1)
        if (level[b].isNaN() || db > level[b]) {
            level[b] = db
            bestHz[b] = hz
        }
    }

    /** Share of bins that heard anything: the sweep was audible across the band. */
    val coverage: Float get() = level.count { !it.isNaN() }.toFloat() / bins

    /**
     * The resonance: the bin that stands highest once each bin is taken as the
     * median of itself and its neighbours (so one stray loud frame cannot win),
     * refined to the exact frequency heard loudest inside it. Null when nothing was heard.
     */
    fun resonance(): Float? {
        var best = -1
        var bestScore = Float.NEGATIVE_INFINITY
        for (b in 0 until bins) {
            if (level[b].isNaN()) continue
            // Median of the bin and its two neighbours: a lone spike is outvoted, a
            // real resonance (several loud bins in a row) is not. At the band's edges, the lower of two.
            val near = (b - 1..b + 1).filter { it in 0 until bins && !level[it].isNaN() }.map { level[it] }.sorted()
            val score = if (near.size == 3) near[1] else near.first()
            if (score > bestScore) { bestScore = score; best = b }
        }
        return if (best < 0) null else bestHz[best]
    }

    /** Loudest level heard anywhere in band. */
    val peakDb: Float get() = level.filter { !it.isNaN() }.fold(Float.NEGATIVE_INFINITY) { a, b -> max(a, b) }

    companion object {
        /** A block this loud has hit the converter's ceiling: the response is flattened. */
        const val CLIP_RMS_DB = -4f

        /** A band this loud has reached full scale: the converter clips. */
        const val CLIP_DB = -3f

        /** The loudest column of [f] between [lo] and [hi]: (hz, dB). */
        fun loudestIn(f: SpectrumFrame, lo: Float, hi: Float): Pair<Float, Float> {
            val n = f.db.size
            val r = ln(f.fMax / f.fMin)
            val c0 = (n * ln(lo / f.fMin) / r).toInt().coerceIn(0, n - 1)
            val c1 = (n * ln(hi / f.fMin) / r).toInt().coerceIn(0, n - 1)
            var best = c0
            for (c in c0..c1) if (f.db[c] > f.db[best]) best = c
            val hz = f.fMin * (f.fMax / f.fMin).pow((best + 0.5f) / n)
            return hz to f.db[best]
        }
    }
}
