package com.example.datapad.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class VoiceGainTest {

    private fun block(level: Float) = FloatArray(1024) { if (it % 2 == 0) level else -level }

    private fun peak(g: VoiceGain, level: Float): Int {
        val out = ShortArray(1024)
        g.apply(block(level), 1024, out)
        return out.maxOf { abs(it.toInt()) }
    }

    @Test
    fun quietSpeechIsRaisedButSilenceNotWithoutLimit() {
        assertEquals((0.7f * 32767).toInt().toFloat(), peak(VoiceGain(), 0.1f).toFloat(), 2f)
        // Never more than eight times.
        assertEquals((0.01f * 8 * 32767), peak(VoiceGain(), 0.01f).toFloat(), 2f)
        assertEquals(0, peak(VoiceGain(), 0f))
    }

    @Test
    fun aShoutTurnsItDownAtOnceAndItComesBackSlowly() {
        val g = VoiceGain()
        peak(g, 0.1f)
        assertTrue(peak(g, 1f) < 32767)
        // The very next quiet block is still turned down...
        val soon = peak(g, 0.1f)
        assertTrue(soon < 0.2f * 32767)
        // ...and three seconds later it is back up.
        repeat(150) { peak(g, 0.1f) }
        assertTrue(peak(g, 0.1f) > 0.65f * 32767)
    }
}
