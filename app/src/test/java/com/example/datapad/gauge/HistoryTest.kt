package com.example.datapad.gauge

import com.example.datapad.tools.HumidityTool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryTest {

    private val min = 60_000L

    @Test
    fun emptyHistoryIsAllGaps() {
        val h = History()
        assertTrue(h.series(1_000_000, 60 * min, 10).all { it.isNaN() })
        assertNull(h.oldest())
        assertTrue(h.average(0, 1_000_000).isNaN())
    }

    @Test
    fun bucketsAverageTheirReadings() {
        val h = History(bucketMs = 1000, capacity = 100)
        h.add(10_100, 4f)
        h.add(10_900, 6f) // same bucket
        h.add(11_500, 10f)
        assertEquals(5f, h.average(10_000, 11_000), 1e-6f)
        assertEquals(20f / 3, h.average(10_000, 12_000), 1e-5f)
    }

    @Test
    fun seriesPlacesReadingsInTheirColumns() {
        val h = History(bucketMs = 1000, capacity = 100)
        val now = 100_000L
        h.add(now - 9_500, 1f) // first tenth of a 10 s span
        h.add(now - 500, 9f) // last tenth
        val s = h.series(now, 10_000, 10)
        assertEquals(1f, s[0], 1e-6f)
        assertEquals(9f, s[9], 1e-6f)
        for (k in 1..8) assertTrue("column $k", s[k].isNaN())
    }

    @Test
    fun ringForgetsWhatFallsOffTheEnd() {
        val h = History(bucketMs = 1000, capacity = 10)
        for (t in 0 until 30) h.add(t * 1000L + 500, t.toFloat())
        // Only the last 10 buckets survive.
        assertTrue(h.average(0, 20_000).isNaN())
        assertEquals((20 + 29) / 2f, h.average(20_000, 30_000), 1e-5f)
        assertEquals(20_000L, h.oldest())
        // A reading older than the ring holds is dropped, not written over new data.
        h.add(1_500, 1000f)
        assertEquals((20 + 29) / 2f, h.average(0, 30_000), 1e-5f)
    }

    @Test
    fun rateWaitsForEnoughHistory() {
        val h = History(bucketMs = 10_000, capacity = 8640)
        val start = 1_000_000L
        // 20 minutes of a steady 1 hPa/hour rise, one reading every 10 s.
        var t = start
        while (t <= start + 20 * min) {
            h.add(t, 1000f + (t - start) / (60f * min))
            t += 10_000
        }
        assertNull(h.rate(t, 180 * min, 10 * min, 30 * min, 180 * min))
        while (t <= start + 120 * min) {
            h.add(t, 1000f + (t - start) / (60f * min))
            t += 10_000
        }
        val r = h.rate(t, 180 * min, 10 * min, 30 * min, 180 * min)
        assertNotNull(r)
        assertEquals(3f, r!!, 0.1f) // 1 hPa/h = 3 hPa per 3 h
    }

    @Test
    fun niceStepsAreOneTwoFive() {
        assertEquals(1f, GaugeTool.niceStep(0.8f), 1e-6f)
        assertEquals(2f, GaugeTool.niceStep(1.5f), 1e-6f)
        assertEquals(5f, GaugeTool.niceStep(3f), 1e-6f)
        assertEquals(10f, GaugeTool.niceStep(7f), 1e-6f)
        assertEquals(0.5f, GaugeTool.niceStep(0.3f), 1e-6f)
        assertEquals(1f, GaugeTool.niceStep(0f), 1e-6f)
    }

    @Test
    fun dewPointMatchesTables() {
        // 20 °C at 50 % -> 9.3 °C; at 100 % the dew point is the temperature.
        assertEquals(9.3f, HumidityTool.dewPoint(20f, 50f), 0.1f)
        assertEquals(25f, HumidityTool.dewPoint(25f, 100f), 0.05f)
        assertTrue(HumidityTool.dewPoint(20f, 0f).isNaN())
    }
}
