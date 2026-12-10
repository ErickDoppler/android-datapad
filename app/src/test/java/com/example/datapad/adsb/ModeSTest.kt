package com.example.datapad.adsb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Frames from "The 1090 MHz Riddle", whose decoded values are published. */
class ModeSTest {

    private fun frame(hex: String) = ModeS.fromHex(hex)!!

    @Test fun crcOfAGoodFrameIsZero() {
        assertEquals(0, ModeS.crc24(frame("8D4840D6202CC371C32CE0576098")))
    }

    @Test fun aFlippedBitIsRejected() {
        val f = frame("8D4840D6202CC371C32CE0576098")
        f[5] = (f[5].toInt() xor 0x04).toByte()
        assertNull(ModeS.decode(f))
    }

    @Test fun identification() {
        val m = ModeS.decode(frame("8D4840D6202CC371C32CE0576098"))!!
        assertEquals("4840D6", m.icaoHex)
        assertEquals("KLM1023", m.callsign)
    }

    @Test fun altitudeAndCprFields() {
        val m = ModeS.decode(frame("8D40621D58C382D690C8AC2863A7"))!!
        assertEquals("40621D", m.icaoHex)
        assertEquals(38000, m.altitudeFt)
        assertTrue(m.hasPosition)
        assertTrue(!m.cprOdd) // even: the F bit is clear
    }

    @Test fun positionFromAnEvenAndAnOddFrame() {
        val e = ModeS.decode(frame("8D40621D58C382D690C8AC2863A7"))!!
        val o = ModeS.decode(frame("8D40621D58C386435CC412692AD6"))!!
        assertTrue(o.cprOdd)
        val (lat, lon) = ModeS.cprGlobal(e.cprLat, e.cprLon, o.cprLat, o.cprLon, newestOdd = true)!!
        // The odd frame's own position, then the even frame's (the aircraft moved between them).
        assertEquals(52.2658, lat, 0.001)
        assertEquals(3.9389, lon, 0.002)
        val (lat2, lon2) = ModeS.cprGlobal(e.cprLat, e.cprLon, o.cprLat, o.cprLon, newestOdd = false)!!
        assertEquals(52.2572, lat2, 0.001)
        assertEquals(3.9194, lon2, 0.002)
    }

    @Test fun velocity() {
        val m = ModeS.decode(frame("8D485020994409940838175B284F"))!!
        assertEquals(159f, m.speedKt, 1f)
        assertEquals(182.88f, m.trackDeg, 0.1f)
        assertEquals(-832, m.vrateFpm)
    }

    @Test fun fromHexTakesTheRawFeedsFraming() {
        assertNotNull(ModeS.fromHex("*8D4840D6202CC371C32CE0576098;"))
        assertNull(ModeS.fromHex("*8D4840D6;"))
        assertNull(ModeS.fromHex("ZZ4840D6202CC371C32CE0576098"))
    }

    @Test fun longitudeZones() {
        assertEquals(59, ModeS.nl(0.0))
        assertEquals(36, ModeS.nl(52.0))
        assertEquals(1, ModeS.nl(88.0))
    }

    @Test fun oldAltitudeCodeIsNotGuessed() {
        assertNull(ModeS.altitude(0))
        assertNull(ModeS.altitude(0x0A0))
    }
}
