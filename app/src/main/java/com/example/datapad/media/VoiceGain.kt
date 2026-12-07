package com.example.datapad.media

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Brings a voice note up to a listenable level. The shared microphone is the
 * unprocessed one (the analysers need it so), which records speech quietly.
 * The gain follows the loudest recent block: down at once, back up over about
 * a second, never beyond [MAX_GAIN], and ramped across a block so it makes no
 * clicks. Pure: unit-tested.
 */
class VoiceGain {

    private var peak = 0f
    private var gain = 1f
    private var first = true

    fun apply(input: FloatArray, count: Int, out: ShortArray) {
        var block = 0f
        for (i in 0 until count) block = max(block, abs(input[i]))
        peak = max(block, peak * RELEASE)
        val want = min(MAX_GAIN, TARGET / max(peak, 1e-4f))
        if (first) { gain = want; first = false }
        // Going down takes effect over this block's start; going up ramps over all of it.
        val from = if (want < gain) want else gain
        for (i in 0 until count) {
            val g = from + (want - from) * (i + 1) / count
            out[i] = (input[i] * g * 32767f).coerceIn(-32768f, 32767f).toInt().toShort()
        }
        gain = want
    }

    companion object {
        const val MAX_GAIN = 8f
        private const val TARGET = 0.7f
        /** Per block of about 21 ms. */
        private const val RELEASE = 0.98f
    }
}
