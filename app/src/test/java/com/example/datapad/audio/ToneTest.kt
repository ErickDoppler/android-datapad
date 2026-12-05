package com.example.datapad.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ToneTest {

    private val sr = 48_000

    private fun render(p: TonePattern, v: FloatArray = ToneSynth.defaults(p), seconds: Double = 1.0, gain: Float = 1f): FloatArray {
        val s = ToneSynth(sr)
        s.set(p, v, gain)
        s.start()
        val out = FloatArray((sr * seconds).toInt())
        s.render(out, out.size)
        return out
    }

    /** Strongest frequency in the last 16384 samples, through the app's own analyzer. */
    private fun peakHz(x: FloatArray): Float {
        var f: SpectrumFrame? = null
        SpectrumAnalyzer(sr).feed(x, x.size) { f = it }
        return f!!.peakHz
    }

    private fun v(p: TonePattern, vararg pairs: Pair<String, Float>): FloatArray {
        val v = ToneSynth.defaults(p)
        for ((id, x) in pairs) v[p.params.indexOfFirst { it.id == id }] = x
        return v
    }

    @Test
    fun singleToneSoundsAtItsFrequencyWithinFullScale() {
        val x = render(TonePattern.SINGLE, v(TonePattern.SINGLE, "f" to 2870f))
        assertEquals(2870f, peakHz(x), 3f)
        assertTrue(x.all { abs(it) <= 1f })
        assertTrue(x.maxOrNull()!! > 0.99f)
    }

    @Test
    fun chordsNeverClip() {
        for (p in listOf(TonePattern.DOUBLE, TonePattern.TRIPLE, TonePattern.SHEPARD)) {
            val x = render(p, seconds = 3.0)
            assertTrue("$p peaks at ${x.maxOrNull()}", x.all { abs(it) <= 1.0001f })
        }
    }

    @Test
    fun gateIsOffForTheOffTime() {
        val x = render(TonePattern.SINGLE, v(TonePattern.SINGLE, "on" to 100f, "off" to 100f), seconds = 0.4)
        val onPart = x.copyOfRange(sr * 20 / 1000, sr * 80 / 1000)
        val offPart = x.copyOfRange(sr * 110 / 1000, sr * 190 / 1000)
        assertTrue(onPart.maxOrNull()!! > 0.9f)
        assertTrue(offPart.all { it == 0f })
    }

    @Test
    fun toneSwitchAlternates() {
        val p = TonePattern.SWITCH
        val x = render(p, v(p, "f1" to 3000f, "f2" to 1000f, "hold" to 500f), seconds = 1.0)
        // 0-0.5 s: f1 (the high), 0.5-1 s: f2.
        assertEquals(3000f, peakHz(x.copyOfRange(0, 20_000)), 5f)
        assertEquals(1000f, peakHz(x.copyOfRange(24_500, 44_500)), 5f)
    }

    @Test
    fun sweepCoversItsRangeAndChirpAndCricketPause() {
        val s = ToneSynth(sr)
        val p = TonePattern.SWEEP
        s.set(p, v(p, "lo" to 300f, "hi" to 4000f, "time" to 1f), 1f)
        s.start()
        val buf = FloatArray(480)
        var lo = Float.MAX_VALUE
        var hi = 0f
        repeat(100) { s.render(buf, buf.size); lo = minOf(lo, s.nowHz); hi = maxOf(hi, s.nowHz) }
        assertTrue("lo $lo", lo < 330f)
        assertTrue("hi $hi", hi > 3700f)

        val c = render(TonePattern.CRICKET, seconds = 0.5)
        // 4 pulses of 20 ms with 15 ms gaps = 125 ms of sound, then 350 ms of silence.
        assertTrue(c.copyOfRange(sr * 140 / 1000, sr * 460 / 1000).all { it == 0f })
        assertTrue(c.copyOfRange(0, sr * 125 / 1000).any { abs(it) > 0.9f })
    }

    @Test
    fun lradWarblesAroundItsCentre() {
        val s = ToneSynth(sr)
        val p = TonePattern.LRAD
        s.set(p, v(p, "f" to 2500f, "depth" to 600f, "rate" to 10f, "gap" to 0f), 1f)
        s.start()
        val buf = FloatArray(48)
        var lo = Float.MAX_VALUE
        var hi = 0f
        repeat(1000) { s.render(buf, buf.size); lo = minOf(lo, s.nowHz); hi = maxOf(hi, s.nowHz) }
        assertEquals(1900f, lo, 30f)
        assertEquals(3100f, hi, 30f)
    }

    @Test
    fun paramsStepClampAndMapLogarithmically() {
        val f = TonePattern.SINGLE.params[0]
        assertEquals(300f, f.at(0f), 0f)
        assertEquals(4000f, f.at(1f), 0f)
        assertEquals(0.5f, f.pos(f.at(0.5f)), 0.01f)
        assertEquals(1095f, f.clamp(1093f), 0f) // 5 Hz steps
        assertEquals(4000f, f.clamp(9000f), 0f)
    }

    @Test
    fun resonanceIsTheLoudestBandNotAStraySpike() {
        val r = ResonanceFinder()
        // A smooth response peaking at 2870 Hz...
        var hz = 300f
        while (hz < 4000f) {
            val db = -40f - 20f * abs(kotlin.math.ln(hz / 2870f))
            r.add(hz, db, -30f)
            hz *= 1.01f
        }
        // ...and one isolated spike that must not win.
        r.add(600f, -20f, -30f)
        assertEquals(2870f, r.resonance()!!, 2870f * 0.04f)
        assertTrue(r.coverage > 0.9f)
        assertEquals(0, r.clipped)
    }

    @Test
    fun resonanceNeedsSomethingHeard() {
        val r = ResonanceFinder()
        r.add(50f, -10f, -20f) // out of band
        assertNull(r.resonance())
        assertEquals(0f, r.coverage, 0f)
    }
}
