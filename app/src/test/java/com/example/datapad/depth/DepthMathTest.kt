package com.example.datapad.depth

import org.junit.Assert.assertEquals
import org.junit.Test

class DepthMathTest {
    private fun frame(w: Int, h: Int, mm: Int, conf: Int = 0) = ShortArray(w * h) { ((conf shl 13) or mm).toShort() }

    @Test
    fun samplesSplitIntoMillimetresAndConfidence() {
        val raw = (5 shl 13) or 1234
        assertEquals(1234, DepthMath.mm(raw))
        assertEquals(5, DepthMath.confidenceCode(raw))
    }

    @Test
    fun medianIgnoresNoReadingAndNoise() {
        val d = frame(9, 9, 2000)
        d[4 * 9 + 4] = 0                    // a hole
        d[4 * 9 + 5] = 7000.toShort()       // an outlier
        assertEquals(2000, DepthMath.median(d, 9, 9, 9, 4, 4, 2))
    }

    @Test
    fun lowConfidenceIsNotTrusted() {
        assertEquals(0, DepthMath.median(frame(9, 9, 1500, conf = 1), 9, 9, 9, 4, 4, 2))
        assertEquals(1500, DepthMath.median(frame(9, 9, 1500, conf = 6), 9, 9, 9, 4, 4, 2))
    }

    @Test
    fun mostlyEmptyWindowGivesNothing() {
        val d = ShortArray(81)
        for (i in 0 until 15) d[i] = 1000
        assertEquals(0, DepthMath.median(d, 9, 9, 9, 4, 4, 4))
    }

    @Test
    fun windowAtTheEdgeIsClipped() {
        assertEquals(800, DepthMath.median(frame(6, 6, 800), 6, 6, 6, 0, 0, 3))
    }

    @Test
    fun rowStrideCanBeWiderThanTheRow() {
        val w = 4; val h = 4; val stride = 6
        val d = ShortArray(stride * h)
        for (y in 0 until h) for (x in 0 until w) d[y * stride + x] = 1200
        assertEquals(1200, DepthMath.median(d, w, h, stride, 2, 2, 1))
    }

    @Test
    fun displayedPointMapsBackToTheRawFrame() {
        // A turn of 90 clockwise puts the raw top-left corner at the display's top-right.
        assertEquals(0f to 0f, DepthMath.toRaw(90, 1f, 0f))
        assertEquals(1f to 1f, DepthMath.toRaw(180, 0f, 0f))
        assertEquals(1f to 0f, DepthMath.toRaw(270, 0f, 0f))
        assertEquals(0.25f to 0.75f, DepthMath.toRaw(0, 0.25f, 0.75f))
    }

    @Test
    fun distanceText() {
        assertEquals("1.50 M", DepthMath.format(1500f, false))
        assertEquals("12.3 M", DepthMath.format(12300f, false))
        assertEquals("4.92 FT", DepthMath.format(1500f, true))
        assertEquals("---", DepthMath.format(0f, false))
    }
}
