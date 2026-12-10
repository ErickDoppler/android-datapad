package com.example.datapad.adsb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdsbTableTest {

    private fun msg(hex: String) = ModeS.decode(ModeS.fromHex(hex)!!)!!

    @Test fun pairsAnEvenAndAnOddFrameIntoAPosition() {
        val t = AdsbTable()
        t.add(msg("8D40621D58C382D690C8AC2863A7"), 1000)
        t.add(msg("8D40621D58C386435CC412692AD6"), 2000)
        val a = t.snapshot(2500).single()
        assertEquals(52.2658, a.lat, 0.001)
        assertEquals(38000, a.altitudeFt)
        assertEquals(1, a.trail.size / 2)
    }

    @Test fun framesTooFarApartDoNotPair() {
        val t = AdsbTable()
        t.add(msg("8D40621D58C382D690C8AC2863A7"), 1000)
        t.add(msg("8D40621D58C386435CC412692AD6"), 1000 + AdsbTable.PAIR_MS + 1)
        assertTrue(t.snapshot(20_000).single().lat.isNaN())
    }

    @Test fun keepsWhatItKnowsWhenAMessageSaysLess() {
        val t = AdsbTable()
        t.add(msg("8D4840D6202CC371C32CE0576098"), 1000)
        t.add(msg("8D485020994409940838175B284F"), 1500) // a different aircraft
        t.add(msg("8D4840D6202CC371C32CE0576098"), 2000)
        assertEquals(2, t.snapshot(2000).size)
        assertEquals("KLM1023", t.snapshot(2000).first { it.icao == 0x4840D6 }.callsign)
    }

    @Test fun aircraftNotHeardForAMinuteDropOut() {
        val t = AdsbTable()
        t.add(msg("8D4840D6202CC371C32CE0576098"), 1000)
        assertEquals(1, t.snapshot(1000 + AdsbTable.GONE_MS).size)
        assertEquals(0, t.snapshot(1001 + AdsbTable.GONE_MS).size)
    }

    @Test fun trailIsBounded() {
        val t = AdsbTable()
        for (i in 0 until 100) t.put(1, i * 1000L, lat = 50.0 + i * 0.001, lon = 10.0)
        assertEquals(AdsbTable.TRAIL, t.snapshot(99_000).single().trail.size / 2)
    }
}
