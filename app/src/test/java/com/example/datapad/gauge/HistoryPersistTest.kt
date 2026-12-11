package com.example.datapad.gauge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryPersistTest {
    @Test fun exportThenImportAfterARestartKeepsTheShape() {
        val h = History()
        // 30 minutes of 1000.0 rising 0.1 a minute, at elapsed 1 000 000 on wall clock 5 000 000.
        for (m in 0 until 30) h.add(10_000_000 - (30 - m) * 60_000L, 1000f + m * 0.1f)
        val text = h.export(10_000_000, 50_000_000, 24 * 3_600_000L)
        assertTrue(text.lines().filter { it.isNotEmpty() }.size in 29..31)
        // The app restarts 10 minutes later: the elapsed clock reads 3 000 000, the wall clock moved on.
        val g = History()
        g.import(text, 3_000_000, 50_600_000, 24 * 3_600_000L)
        val s = g.series(3_000_000, 40 * 60_000L, 40)
        val data = s.filter { !it.isNaN() }
        assertTrue(data.size in 28..31)
        assertEquals(1000f, data.first(), 0.2f)
        assertEquals(1002.9f, data.last(), 0.2f)
    }

    @Test fun oldAndFutureLinesAreDropped() {
        val g = History()
        g.import("1000,5\n99999999,6\nrubbish\n", 10_000_000, 2_000_000, 500_000)
        assertEquals(null, g.oldest()) // 1000 is too old, 99999999 lies ahead
    }
}
