package com.example.datapad.desk

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class ThemeTest {

    @Test
    fun hsvRoundTripsAndKnowsThePrimaries() {
        assertEquals(0xFFFF0000.toInt(), Theme.hsv(0f, 1f, 1f))
        assertEquals(0xFF00FF00.toInt(), Theme.hsv(120f, 1f, 1f))
        assertEquals(0xFF0000FF.toInt(), Theme.hsv(240f, 1f, 1f))
        assertEquals(0xFF000000.toInt(), Theme.hsv(77f, 0.5f, 0f))
        for (c in Theme.PRESETS) {
            val h = Theme.toHsv(c)
            assertEquals(Theme.hex(c), Theme.hex(Theme.hsv(h[0], h[1], h[2])))
        }
    }

    @Test
    fun frameIsItsColourAtItsBrightnessOverTheBackground() {
        val t = Theme(frame = 0xFFFFFFFF.toInt(), background = 0xFF000000.toInt(), frameBrightness = 0.5f)
        assertEquals(0xFF808080.toInt(), t.frameLine)
        assertEquals(t.background, t.copy(frameBrightness = 0f).frameLine)
        assertEquals(t.frame, t.copy(frameBrightness = 1f).frameLine)
    }

    @Test
    fun defaultsLookAsBefore() {
        // The original hand-picked frame was #0E5560; the default theme lands beside it.
        val f = Theme().frameLine
        assertArrayEquals(intArrayOf(0x00, 0x57, 0x61), intArrayOf((f shr 16) and 0xFF, (f shr 8) and 0xFF, f and 0xFF))
    }

    @Test
    fun jsonRoundTripsAndBadValuesFallBackOneByOne() {
        val t = Theme(main = 0xFFFFB000.toInt(), background = 0xFF06121A.toInt(), frame = 0xFF39FF14.toInt(), frameBrightness = 0.7f)
        assertEquals(t, Theme.fromJson(t.toJson()))
        val broken = t.toJson().apply { put("main", "orange"); put("frameBrightness", 9.0) }
        val back = Theme.fromJson(broken)
        assertEquals(Theme.DEFAULT_MAIN, back.main)
        assertEquals(t.background, back.background)
        assertEquals(1f, back.frameBrightness, 0f)
        assertEquals(Theme(), Theme.fromJson(null))
    }

    @Test
    fun desktopFileKeepsTheTheme() {
        val t = Theme(main = 0xFFFF2A6D.toInt())
        val back = DesktopJson.read(DesktopJson.write(DesktopState(theme = t)))!!
        assertEquals(t, back.theme)
        // A file written before themes existed reads with the default.
        assertEquals(Theme(), DesktopJson.read("{\"format\":1,\"symbolSp\":14}")!!.theme)
    }
}
