package com.example.datapad.nav

import org.junit.Assert.assertEquals
import org.junit.Test

class DistanceUnitTest {
    @Test fun heightsAndTrips() {
        assertEquals(3280.84, DistanceUnit.NAUTICAL.short(1000.0), 0.01)
        assertEquals(1.0, DistanceUnit.NAUTICAL.long(1852.0), 1e-9)
        assertEquals(1.0, DistanceUnit.IMPERIAL.long(1609.344), 1e-9)
        assertEquals(12.0, DistanceUnit.METRIC.short(12.0), 1e-9)
    }

    @Test fun verticalSpeedFollowsTheUnit() {
        assertEquals(1.0, DistanceUnit.METRIC.vertical(1.0), 1e-9)
        assertEquals(196.85, DistanceUnit.IMPERIAL.vertical(1.0), 0.01)
    }

    @Test fun cyclesThroughAll() {
        assertEquals(DistanceUnit.METRIC, DistanceUnit.IMPERIAL.next())
        assertEquals(DistanceUnit.METRIC, DistanceUnit.of("nonsense"))
    }
}
