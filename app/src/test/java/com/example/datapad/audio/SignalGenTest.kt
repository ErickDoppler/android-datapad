package com.example.datapad.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SignalGenTest {

    @Test
    fun aToneIsItsFrequencyAtAnyTime() {
        val s = GenSetup(lo = 440f)
        assertEquals(440.0, SignalGen.frequencyAt(s, 0.0), 1e-9)
        assertEquals(440.0, SignalGen.frequencyAt(s, 123.4), 1e-9)
    }

    @Test
    fun aLogSweepGoesThroughTheGeometricMeanHalfway() {
        val s = GenSetup(lo = 100f, hi = 10000f, timeS = 4f, sweep = true)
        assertEquals(100.0, SignalGen.frequencyAt(s, 0.0), 1e-6)
        assertEquals(1000.0, SignalGen.frequencyAt(s, 2.0), 1e-6)
        assertEquals(100.0, SignalGen.frequencyAt(s, 4.0), 1e-6) // and starts again
    }

    @Test
    fun aLinearSweepGoesThroughTheMiddle() {
        val s = GenSetup(lo = 100f, hi = 1100f, timeS = 2f, sweep = true, log = false)
        assertEquals(600.0, SignalGen.frequencyAt(s, 1.0), 1e-6)
    }

    @Test
    fun upDownTurnsAtTheMiddleAndDownRunsBackwards() {
        val ud = GenSetup(lo = 100f, hi = 1100f, timeS = 4f, sweep = true, log = false, shape = SweepShape.UP_DOWN)
        assertEquals(1100.0, SignalGen.frequencyAt(ud, 2.0), 1e-6)
        assertEquals(600.0, SignalGen.frequencyAt(ud, 3.0), 1e-6)
        val down = ud.copy(shape = SweepShape.DOWN)
        assertEquals(1100.0, SignalGen.frequencyAt(down, 0.0), 1e-6)
    }

    @Test
    fun frequenciesAreKeptInTheAudibleRange() {
        assertEquals(20.0, SignalGen.frequencyAt(GenSetup(lo = 1f), 0.0), 1e-9)
        assertEquals(20000.0, SignalGen.frequencyAt(GenSetup(lo = 90000f), 0.0), 1e-9)
    }

    @Test
    fun everyWaveStaysWithinOne() {
        for (w in Wave.values()) for (i in 0..1000) {
            val v = SignalGen.wave(w, i / 1000.0)
            assertTrue("$w at $i: $v", v >= -1.0 - 1e-9 && v <= 1.0 + 1e-9)
        }
    }

    @Test
    fun renderingNeverClipsAndRespectsLevel() {
        val g = SignalGen(48000)
        g.set(GenSetup(wave = Wave.SQUARE, lo = 1000f, level = 0.3f))
        g.start()
        val out = FloatArray(4800)
        g.render(out, out.size)
        assertTrue(out.all { abs(it) <= 0.3f + 1e-6f })
        assertTrue("it starts with a ramp, not a click", abs(out[0]) < 0.05f)
        assertTrue(abs(out[4000]) > 0.29f)
        assertEquals(1000f, g.nowHz, 0.01f)
    }

    @Test
    fun aSineAtOneKilohertzCrossesZeroTwoThousandTimesASecond() {
        val g = SignalGen(48000)
        g.set(GenSetup(lo = 1000f, level = 1f))
        g.start()
        val out = FloatArray(48000)
        g.render(out, out.size)
        var crossings = 0
        for (i in 1 until out.size) if ((out[i - 1] < 0) != (out[i] < 0)) crossings++
        assertEquals(2000.0, crossings.toDouble(), 3.0)
    }

    @Test
    fun nudgeStepsByThreeSignificantDigits() {
        assertEquals(1010f, SignalGen.nudge(1000f, +1), 0.01f)
        assertEquals(990f, SignalGen.nudge(1000f, -1), 0.01f)
        assertEquals(101f, SignalGen.nudge(100f, +1), 0.01f)
        assertEquals(12100f, SignalGen.nudge(12000f, +1), 0.01f)
        assertEquals(20000f, SignalGen.nudge(20000f, +1), 0.01f)
        assertEquals(20f, SignalGen.nudge(20f, -1).coerceAtLeast(20f), 0.01f)
    }
}
