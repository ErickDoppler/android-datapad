package com.example.datapad.adsb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class DemodTest {

    private val good = ModeS.fromHex("8D4840D6202CC371C32CE0576098")!!

    /** Magnitudes as the unsigned 8-bit I/Q rtl_tcp sends: I carries the magnitude, Q sits at the centre. */
    private fun iq(m: ShortArray): ByteArray {
        val b = ByteArray(m.size * 2)
        for (k in m.indices) { b[2 * k] = (128 + m[k]).toByte(); b[2 * k + 1] = 128.toByte() }
        return b
    }

    private fun noise(n: Int) = ShortArray(n) { (it * 7 % 3).toShort() }

    @Test fun findsAFrameInQuiet() {
        val got = ArrayList<ByteArray>()
        val d = Demod { got += it }
        val sig = Demod.modulate(good, 100, 300)
        d.feed(iq(sig), sig.size)
        d.feed(iq(noise(600)), 600)
        assertEquals(1, got.size)
        assertArrayEquals(good, got[0])
    }

    @Test fun findsAFrameSplitAcrossTwoReads() {
        val got = ArrayList<ByteArray>()
        val d = Demod { got += it }
        val sig = Demod.modulate(good, 90, 100)
        val cut = 180
        d.feed(iq(sig.copyOfRange(0, cut)), cut)
        d.feed(iq(sig.copyOfRange(cut, sig.size) + noise(400)), sig.size - cut + 400)
        assertEquals(1, got.size)
    }

    @Test fun twoFramesInARow() {
        val got = ArrayList<ByteArray>()
        val d = Demod { got += it }
        val other = ModeS.fromHex("8D485020994409940838175B284F")!!
        val a = Demod.modulate(good, 100, 100)
        val b = Demod.modulate(other, 60, 200)
        val all = a + b + noise(500)
        d.feed(iq(all), all.size)
        assertEquals(2, got.size)
    }

    @Test fun noiseAloneGivesNothing() {
        val got = ArrayList<ByteArray>()
        val d = Demod { got += it }
        d.feed(iq(noise(5000)), 5000)
        assertEquals(0, got.size)
    }

    @Test fun aCorruptedFrameIsDropped() {
        val bad = good.copyOf()
        bad[6] = (bad[6].toInt() xor 0x01).toByte()
        val got = ArrayList<ByteArray>()
        val d = Demod { got += it }
        val sig = Demod.modulate(bad, 100, 100) + noise(500)
        d.feed(iq(sig), sig.size)
        assertEquals(0, got.size)
    }
}
