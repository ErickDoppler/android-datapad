package com.example.datapad.desk

import com.example.datapad.tool.ToolRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PresetsTest {

    private val grids = listOf(Triple(112, 31, 2.0), Triple(49, 53, 2.0), Triple(60, 20, 1.8), Triple(20, 12, 2.0))

    @Test
    fun everyPresetBuildsOnEveryGrid() {
        for (p in Presets.all) for ((c, r, a) in grids) {
            val l = Presets.build(p, c, r, a)
            assertNotNull("${p.id} on ${c}x$r", l)
        }
    }

    @Test
    fun everyToolANameIsRegistered() {
        for (p in Presets.all) for (s in p.slots(Presets.Screen(112, 31, 2.0))) {
            s.tool?.let { assertNotNull("${p.id}: no tool '$it'", ToolRegistry.byId(it)) }
        }
    }

    @Test
    fun everyAreaHasCellsOnARealisticGrid() {
        for (p in Presets.all) {
            val l = Presets.build(p, 112, 31, 2.0)!!
            for (a in l.areas) assertTrue("${p.id}: area ${a.id} (${a.tool}) has no cells", l.cellsOf(a.id) > 0)
        }
    }

    @Test
    fun theRectanglesTileTheScreenWithoutOverlap() {
        for (p in Presets.all) {
            val s = Presets.Screen(112, 31, 2.0)
            val area = p.slots(s).sumOf { it.w * it.h }
            assertEquals("${p.id} covers the screen once", 1.0, area, 1e-6)
        }
    }

    @Test
    fun theTechRadioColumnIsFourSquares() {
        val s = Presets.Screen(112, 31, 2.0)
        val col = Presets.byId("techradio")!!.slots(s).take(4)
        // Each is a quarter of the height; the width, in cells x cell width, is the same in pixels.
        for (c in col) assertEquals(0.25, c.h, 1e-9)
        val pxW = col[0].w * 112 * 1.0 // a cell is 1 wide ...
        val pxH = 0.25 * 31 * 2.0 // ... and 2 tall
        assertEquals(pxH, pxW, 0.6)
    }

    @Test
    fun theBatteryIsInTheTopRightCorner() {
        for (id in listOf("dictaphone", "player", "radio", "coding", "hacker", "analysis", "techradio", "gpsmap")) {
            val p = Presets.byId(id)!!
            val b = p.slots(Presets.Screen(112, 31, 2.0)).first { it.tool == "battery" }
            assertEquals("$id battery right edge", 1.0, b.x + b.w, 1e-9)
            assertEquals("$id battery top", 0.0, b.y, 1e-9)
            assertTrue("$id battery is small", b.w <= 0.25 && b.h <= 0.2)
        }
    }

    @Test
    fun theHackerStripIsTenPercentWide() {
        val s = Presets.Screen(112, 31, 2.0)
        val strip = Presets.byId("hacker")!!.slots(s).filter { it.x > 0.85 }
        assertEquals(listOf("battery", "zooda", "tonegen", "freqgen"), strip.map { it.tool })
        for (x in strip) assertEquals(0.10, x.w, 1e-9)
    }

    @Test
    fun theRadioDesktopsCarryTheRadioArea() {
        for (id in listOf("radio", "analysis", "techradio")) {
            val tools = Presets.byId(id)!!.slots(Presets.Screen(112, 31, 2.0)).map { it.tool }
            assertTrue("$id needs the radio area the radio views attach to", "sdr" in tools)
        }
    }

    @Test
    fun everyConfigIsValidJson() {
        for (p in Presets.all) for (s in p.slots(Presets.Screen(112, 31, 2.0))) {
            org.json.JSONObject(s.config) // throws on a typo
        }
    }

    @Test
    fun blankDesktopsHaveOnlyABatteryAndEmptyAreas() {
        val s = Presets.Screen(112, 31, 2.0)
        val expectEmpty = mapOf("blank3" to 2, "blank1" to 1, "blank2" to 2, "blank32" to 6, "blank42" to 8)
        for ((id, n) in expectEmpty) {
            val slots = Presets.byId(id)!!.slots(s)
            assertEquals("$id empty areas (and the one under the battery)", n + 1, slots.count { it.tool == null })
            assertEquals("$id battery", 1, slots.count { it.tool == "battery" })
            assertEquals("$id covers the screen once", 1.0, slots.sumOf { it.w * it.h }, 1e-6)
            val b = slots.first { it.tool == "battery" }
            assertEquals(1.0, b.x + b.w, 1e-9); assertEquals(0.0, b.y, 1e-9); assertEquals(0.10, b.w, 1e-9)
            for (g in grids) assertNotNull("$id on ${g.first}x${g.second}", Presets.build(Presets.byId(id)!!, g.first, g.second, g.third))
        }
    }

    @Test
    fun theThreeColumnBlankSplitsTheRestEvenly() {
        val slots = Presets.byId("blank3")!!.slots(Presets.Screen(112, 31, 2.0))
        assertEquals(0.45, slots[0].w, 1e-9)
        assertEquals(0.45, slots[1].w, 1e-9)
        assertEquals(0.45, slots[1].x, 1e-9)
    }
}
