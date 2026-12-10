package com.example.datapad.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DamperTest {
    @Test fun wrapsCleanly() {
        val d = AngleDamper(0.5f)
        var t = 1L
        var out = 0f
        for (i in 0 until 100) { out = d.filter(if (i % 2 == 0) 359f else 1f, t); t += 20_000_000L }
        assertTrue(Math.abs(out) < 3f)
    }

    @Test fun noiseIsFlattened() {
        val d = ValueDamper(1f)
        var t = 1L
        var peak = 0f
        for (i in 0 until 800) { val o = d.filter(if (i % 2 == 0) 5f else -5f, t); t += 10_000_000L; if (i > 600) peak = maxOf(peak, Math.abs(o)) }
        assertTrue(peak < 0.5f)
    }

    @Test fun followsASteadyValue() {
        val d = ValueDamper(0.5f)
        var t = 1L
        var o = 0f
        for (i in 0 until 400) { o = d.filter(3f, t); t += 10_000_000L }
        assertEquals(3f, o, 0.01f)
    }
}
