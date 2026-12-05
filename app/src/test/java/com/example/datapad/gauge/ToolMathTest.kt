package com.example.datapad.gauge

import com.example.datapad.tools.GpsTool
import com.example.datapad.tools.LightTool
import org.junit.Assert.assertEquals
import org.junit.Test

class ToolMathTest {

    @Test
    fun gpsWeekAndTimeOfWeek() {
        // The GPS epoch itself is week 0, and GPS time is 18 s ahead of UTC.
        assertEquals(0 to 18L, GpsTool.gpsWeekTow(315_964_800_000L))
        // 2024-01-07 00:00:00 UTC, a Sunday: week 2296 begins at GPS 00:00:18.
        assertEquals(2296 to 18L, GpsTool.gpsWeekTow(1_704_585_600_000L))
        // 18 s before that, it is the first second of the GPS week.
        assertEquals(2296 to 0L, GpsTool.gpsWeekTow(1_704_585_582_000L))
        assertEquals(2295 to 604_799L, GpsTool.gpsWeekTow(1_704_585_581_000L))
    }

    @Test
    fun exposureValueAtIso100() {
        assertEquals(0f, LightTool.ev100(2.5f), 1e-4f)
        assertEquals(10f, LightTool.ev100(2.5f * 1024), 1e-4f)
        assertEquals("DARK", LightTool.describe(0.2f))
        assertEquals("INDOOR", LightTool.describe(300f))
        assertEquals("DIRECT SUN", LightTool.describe(80_000f))
    }

    @Test
    fun compactAxisLabels() {
        assertEquals("950", GaugeTool.compact(950f))
        assertEquals("12.0K", GaugeTool.compact(12_000f))
        assertEquals("100K", GaugeTool.compact(100_000f))
        assertEquals("3.40M", GaugeTool.compact(3_400_000f))
    }
}
