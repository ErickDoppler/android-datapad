package com.example.datapad.saver

import org.junit.Assert.assertEquals
import org.junit.Test

class SaverLookTest {
    @Test fun looksSurviveJson() {
        val c = SaverConfig(kind = SaverConfig.Kind.WALL, plate = 25)
            .withLook(SaverConfig.Kind.WALL, SaverConfig.Look(0xFFFF3030.toInt(), speed = 2f, density = 1.5f, quality = 2))
        val back = SaverConfig.fromJson(c.toJson())
        assertEquals(c.look(SaverConfig.Kind.WALL), back.look(SaverConfig.Kind.WALL))
        assertEquals(25, back.plate)
    }

    @Test fun eachSaverKeepsItsOwnColour() {
        val c = SaverConfig().withLook(SaverConfig.Kind.MATRIX, SaverConfig.Look(0xFFFFFFFF.toInt()))
        assertEquals(0xFFFFFFFF.toInt(), c.look(SaverConfig.Kind.MATRIX).color)
        assertEquals(SaverConfig.Look.defaultFor(SaverConfig.Kind.HOLE), c.look(SaverConfig.Kind.HOLE))
    }

    @Test fun badValuesFallBack() {
        val o = org.json.JSONObject("""{"plate":33,"looks":{"hole":{"color":"nope","speed":99,"quality":9}}}""")
        val c = SaverConfig.fromJson(o)
        assertEquals(SaverConfig.DEFAULT_PLATE, c.plate)
        val l = c.look(SaverConfig.Kind.HOLE)
        assertEquals(SaverConfig.Look.defaultFor(SaverConfig.Kind.HOLE).color, l.color)
        assertEquals(1f, l.speed, 0f)
        assertEquals(2, l.quality)
    }
}
