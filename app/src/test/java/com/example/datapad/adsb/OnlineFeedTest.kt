package com.example.datapad.adsb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineFeedTest {

    private val reply = """{"ac":[
        {"hex":"45ce4d","flight":"SRR6228 ","alt_baro":"ground","gs":17.5,"true_heading":56.25,"lat":52.37,"lon":13.49},
        {"hex":"3c426a","flight":"DLH1AB","alt_baro":36000,"gs":451.2,"track":270.5,"baro_rate":-64,"lat":52.6,"lon":13.0},
        {"hex":"~a1b2c3","alt_baro":1200}
        ],"now":1,"total":3}"""

    @Test fun readsTheAircraftOfAnAdsbLolReply() {
        val rx = AdsbReceiver()
        assertEquals(3, rx.ingest(reply, 1000))
        val all = rx.table.snapshot(1500).associateBy { it.icao }
        val a = all.getValue(0x3c426a)
        assertEquals("DLH1AB", a.callsign)
        assertEquals(36000, a.altitudeFt)
        assertEquals(52.6, a.lat, 1e-6)
        assertEquals(270.5f, a.trackDeg, 0.01f)
        assertEquals(-64, a.vrateFpm)
        assertEquals(0, all.getValue(0x45ce4d).altitudeFt)
        assertEquals("SRR6228", all.getValue(0x45ce4d).callsign)
        assertTrue(all.getValue(0xa1b2c3).lat.isNaN()) // heard, no position yet
    }
}
