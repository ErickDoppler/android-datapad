package com.example.datapad.desk

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoolnessTest {

    @Test fun survivesSaving() {
        val c = Coolness(Coolness.Scan.HEAVY, Coolness.Frames.CORNERS, Coolness.Backdrop.PICTURE, 60, 3)
        val state = DesktopState(cool = c, theme = Theme(text = Theme.opaque(0xFFFFFF)))
        val back = DesktopJson.read(DesktopJson.write(state))!!
        assertEquals(c, back.cool)
        assertEquals(Theme.opaque(0xFFFFFF), back.theme.text)
    }

    @Test fun oldAndOddFilesReadAsDefaults() {
        assertEquals(Coolness(), Coolness.fromJson(null))
        assertEquals(Coolness(), Coolness.fromJson(JSONObject("""{"scan":"laser","strength":7}""")))
        assertNull(Theme.fromJson(JSONObject("""{"main":"#00E5FF"}""")).text)
    }

    @Test fun textFollowsMainUntilChosen() {
        val t = Theme(main = Theme.opaque(0x112233))
        assertEquals(t.main, t.ink)
        assertEquals(Theme.opaque(0xFFFFFF), t.copy(text = Theme.opaque(0xFFFFFF)).ink)
    }

    @Test fun aRectangleHasFourCorners() {
        val found = Corners.find(3, 2) { _, _ -> 0 }
        assertEquals(
            setOf(Corners.Corner(0, 0, 1, 1), Corners.Corner(3, 0, -1, 1), Corners.Corner(0, 2, 1, -1), Corners.Corner(3, 2, -1, -1)),
            found.toSet(),
        )
    }

    @Test fun anLShapeHasItsOuterCornersOnly() {
        // 0 0 / 0 1 : area 0 is an L; its inner turn is not a corner to mark.
        val grid = intArrayOf(0, 0, 0, 1)
        val found = Corners.find(2, 2) { c, r -> grid[r * 2 + c] }
        assertEquals(5, found.count { grid[(if (it.dy > 0) it.row else it.row - 1) * 2 + (if (it.dx > 0) it.col else it.col - 1)] == 0 })
        assertEquals(9, found.size)
    }
}
