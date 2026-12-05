package com.example.datapad.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class SpectrumTest {

    private fun sine(sr: Int, hz: Double, amp: Double, count: Int) =
        FloatArray(count) { (amp * sin(2 * PI * hz * it / sr)).toFloat() }

    private fun lastFrame(a: SpectrumAnalyzer, s: FloatArray): SpectrumFrame {
        var f: SpectrumFrame? = null
        a.feed(s, s.size) { f = it }
        return f!!
    }

    @Test
    fun fftFindsABinCentredTone() {
        val n = 64
        val re = FloatArray(n) { cos8(it, n) }
        val im = FloatArray(n)
        Fft(n).transform(re, im)
        val mag = FloatArray(n) { sqrt(re[it] * re[it] + im[it] * im[it]) }
        assertEquals(n / 2f, mag[8], 1e-3f) // cos of amplitude 1: N/2 in bin 8
        assertEquals(n / 2f, mag[n - 8], 1e-3f)
        for (k in 0 until n) if (k != 8 && k != n - 8) assertTrue("bin $k = ${mag[k]}", mag[k] < 1e-3f)
    }

    private fun cos8(i: Int, n: Int) = kotlin.math.cos(2 * PI * 8 * i / n).toFloat()

    @Test
    fun fullScaleSineReadsZeroDbfsAtItsFrequency() {
        val sr = 48_000
        val a = SpectrumAnalyzer(sr)
        val binHz = sr / 4096.0
        val f = lastFrame(a, sine(sr, 86 * binHz, 1.0, 16_384))
        assertEquals(86 * binHz, f.peakHz.toDouble(), 0.5)
        assertEquals(0f, f.peakDb, 0.2f)
        assertEquals(-3.01f, f.rmsDb, 0.1f)
    }

    @Test
    fun offBinToneIsLocatedAndLevelledByInterpolation() {
        val sr = 48_000
        val a = SpectrumAnalyzer(sr)
        val f = lastFrame(a, sine(sr, 1000.0, 0.5, 16_384))
        assertEquals(1000.0, f.peakHz.toDouble(), 2.0) // a bin is 11.7 Hz
        assertEquals((20 * log10(0.5)).toFloat(), f.peakDb, 0.6f) // -6 dB, Hann scalloping corrected
    }

    @Test
    fun logColumnsPutTheToneInTheRightPlace() {
        val sr = 48_000
        val a = SpectrumAnalyzer(sr)
        val f = lastFrame(a, sine(sr, 1000.0, 0.5, 16_384))
        val loudest = f.db.indices.maxByOrNull { f.db[it] }!!
        val expected = (a.xOf(1000f) * a.columns).toInt()
        assertTrue("column $loudest, expected ~$expected", abs(loudest - expected) <= 2)
        // Far from the tone (100 Hz and 10 kHz) the window keeps leakage far below.
        val at100 = f.db[(a.xOf(100f) * a.columns).toInt()]
        val at10k = f.db[(a.xOf(10_000f) * a.columns).toInt()]
        assertTrue("100 Hz at $at100", at100 < -80f)
        assertTrue("10 kHz at $at10k", at10k < -80f)
    }

    @Test
    fun framesComeEveryHop() {
        val a = SpectrumAnalyzer(48_000, n = 4096, hop = 2048)
        var frames = 0
        a.feed(FloatArray(4096 + 2048 * 3), 4096 + 2048 * 3) { frames++ }
        assertEquals(4, frames) // first when the window fills, then one per hop
    }

    @Test
    fun silenceIsTheFloor() {
        val a = SpectrumAnalyzer(48_000)
        val f = lastFrame(a, FloatArray(8192))
        assertEquals(SpectrumAnalyzer.FLOOR_DB, f.rmsDb, 0f)
        assertTrue(f.db.all { it == SpectrumAnalyzer.FLOOR_DB })
    }
}
