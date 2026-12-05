package com.example.datapad.saver

import com.example.datapad.desk.DesktopJson
import com.example.datapad.desk.DesktopState
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SaverTest {

    @Test
    fun configRoundTripsAndFallsBack() {
        val c = SaverConfig(SaverConfig.Kind.HOLE, 15, clock = false, keepOn = SaverConfig.KeepOn.ALWAYS)
        assertEquals(c, SaverConfig.fromJson(c.toJson()))
        assertEquals(SaverConfig(), SaverConfig.fromJson(null))
        // Unknown kind and an unoffered wait fall back one by one.
        val odd = SaverConfig.fromJson(JSONObject("""{"kind":"toaster","waitMin":7,"clock":false,"keepOn":"no"}"""))
        assertEquals(SaverConfig.Kind.OFF, odd.kind)
        assertEquals(SaverConfig.DEFAULT_WAIT, odd.waitMin)
        assertFalse(odd.clock)
        assertEquals(SaverConfig.KeepOn.NO, odd.keepOn)
    }

    @Test
    fun keepScreenOnOnlyWithASaver() {
        val off = SaverConfig(kind = SaverConfig.Kind.OFF, keepOn = SaverConfig.KeepOn.ALWAYS)
        assertFalse(off.keepScreenOn(true))
        val charging = SaverConfig(kind = SaverConfig.Kind.MATRIX, keepOn = SaverConfig.KeepOn.CHARGING)
        assertTrue(charging.keepScreenOn(true))
        assertFalse(charging.keepScreenOn(false))
        assertTrue(charging.copy(keepOn = SaverConfig.KeepOn.ALWAYS).keepScreenOn(false))
        assertFalse(charging.copy(keepOn = SaverConfig.KeepOn.NO).keepScreenOn(true))
        assertEquals(5 * 60_000L, SaverConfig(waitMin = 5).waitMs)
    }

    @Test
    fun desktopFileCarriesTheSaver() {
        val s = DesktopState(saver = SaverConfig(SaverConfig.Kind.WALL, 2))
        assertEquals(s.saver, DesktopJson.read(DesktopJson.write(s))!!.saver)
        // A desktop saved before screensavers existed reads with the default.
        val old = DesktopJson.read("""{"format":1,"symbolSp":14}""")!!
        assertEquals(SaverConfig(), old.saver)
    }

    @Test
    fun lensShadowDiskAndSky() {
        val out = DoubleArray(5)
        // Straight at the hole: captured.
        assertEquals(HoleLens.SHADOW, HoleLens.trace(0.0, 0.0, -30.0, 0.0, 0.0, 1.0, out))
        // Straight away from it: open sky.
        assertEquals(HoleLens.SKY, HoleLens.trace(0.0, 0.0, -30.0, 0.0, 0.0, -1.0, out))
        // Seen from above, a ray aimed at r = 10 on the disk is bent inward and lands inside it.
        val d = norm(10.0, -30.0, 0.0)
        assertEquals(HoleLens.DISK, HoleLens.trace(0.0, 30.0, 0.0, d[0], d[1], d[2], out))
        assertTrue("hit r ${out[0]}", out[0] in 7.0..9.9)
    }

    @Test
    fun farSideOfTheDiskBendsOverTheShadow() {
        // Nearly edge-on: straight lines would show the disk as a thin line
        // through the middle. Bent light shows its far side above the shadow too.
        val w = 81; val h = 61
        val v = HoleLens.build(w, h, 34f, 3f, 40f)
        val mid = w / 2
        val column = (0 until h).map { v.kind[it * w + mid] }
        val firstShadow = column.indexOf(HoleLens.SHADOW)
        assertTrue("shadow in the middle column", firstShadow > 0)
        assertTrue("disk above the shadow", (0 until firstShadow).any { column[it] == HoleLens.DISK })
        // And the corner looks out past everything.
        assertEquals(HoleLens.SKY, v.kind[0])
    }

    private fun norm(x: Double, y: Double, z: Double): DoubleArray {
        val l = Math.sqrt(x * x + y * y + z * z)
        return doubleArrayOf(x / l, y / l, z / l)
    }
}
