package com.example.datapad.map

import org.junit.Assert.assertEquals
import org.junit.Test

class TileMathTest {

    @Test fun theWorldIsOneTileAtZoomZero() {
        assertEquals(256.0, TileMath.world(0, 256f), 0.0)
        assertEquals(256.0 * 8, TileMath.world(3, 256f), 0.0)
    }

    @Test fun equatorAndMeridianAreTheCentre() {
        assertEquals(128.0, TileMath.x(0.0, 0, 256f), 1e-9)
        assertEquals(128.0, TileMath.y(0.0, 0, 256f), 1e-6)
    }

    @Test fun roundTrip() {
        val z = 9
        val x = TileMath.x(30.52, z, 384f)
        val y = TileMath.y(50.45, z, 384f)
        assertEquals(30.52, TileMath.lon(x, z, 384f), 1e-9)
        assertEquals(50.45, TileMath.lat(y, z, 384f), 1e-9)
    }

    @Test fun knownTile() {
        // London (51.5, -0.12) at zoom 10 is tile 511/340 of 256 px tiles.
        assertEquals(511, TileMath.tile(TileMath.x(-0.12, 10, 256f), 256f))
        assertEquals(340, TileMath.tile(TileMath.y(51.5, 10, 256f), 256f))
    }

    @Test fun distance() {
        // One degree of latitude is 60 nautical miles.
        assertEquals(60.0, TileMath.distanceNm(50.0, 10.0, 51.0, 10.0), 0.2)
    }
}
