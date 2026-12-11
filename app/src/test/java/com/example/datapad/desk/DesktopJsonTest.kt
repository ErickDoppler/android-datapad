package com.example.datapad.desk

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DesktopJsonTest {

    @Test
    fun runsRoundTrip() {
        val cells = intArrayOf(0, 0, 0, 3, 3, 0, 7)
        val text = DesktopJson.encodeRuns(cells)
        assertEquals("0*3,3*2,0*1,7*1", text)
        assertArrayEquals(cells, DesktopJson.decodeRuns(text, cells.size))
    }

    @Test
    fun badRunsAreRejected() {
        assertNull(DesktopJson.decodeRuns("0*3", 4)) // too short
        assertNull(DesktopJson.decodeRuns("0*5", 4)) // too long
        assertNull(DesktopJson.decodeRuns("0*0,1*4", 4)) // empty run
        assertNull(DesktopJson.decodeRuns("x*4", 4))
        assertNull(DesktopJson.decodeRuns("-1*4", 4))
        assertNull(DesktopJson.decodeRuns("", 4))
    }

    @Test
    fun stateRoundTrips() {
        val l0 = Layout.single(6, 4)
        val drawn = BooleanArray(24).also { for (i in 0 until 6) it[i] = true }
        val l1 = (l0.split(0, drawn) as Layout.Edit.Ok).layout
        val l2 = (l1.withArea(Area(1, parent = 0, tool = "gps", zoom = 1.5f, config = """{"fields":["lat","lon"]}""")) as Layout.Edit.Ok).layout
        val state = DesktopState(symbolSp = 18f, layout = l2)

        val back = DesktopJson.read(DesktopJson.write(state))
        assertNotNull(back)
        back!!
        assertEquals(18f, back.symbolSp)
        val l = back.layout!!
        assertEquals(6, l.cols)
        assertEquals(4, l.rows)
        assertEquals(2, l.nextId)
        assertArrayEquals(l2.ownersCopy(), l.ownersCopy())
        assertEquals(l2.areas, l.areas)
    }

    @Test
    fun powerAndTriggersRoundTrip() {
        val l0 = Layout.single(2, 1)
        val a = Area(0, tool = "gforce", power = Power.HALT, triggers = setOf(Trigger.FACE_DOWN, Trigger.SCREEN_OFF))
        val l = (l0.withArea(a) as Layout.Edit.Ok).layout
        val back = DesktopJson.read(DesktopJson.write(DesktopState(layout = l)))!!.layout!!
        assertEquals(a, back.area(0))
        // Defaults (RUN, null triggers) survive too.
        val plain = DesktopJson.read(DesktopJson.write(DesktopState(layout = l0)))!!.layout!!
        assertEquals(Area(0), plain.area(0))
    }

    @Test
    fun anAreasOwnLookRoundTrips() {
        val look = AreaLook(Tone.AMBER.theme, Coolness(scan = Coolness.Scan.HEAVY, frames = Coolness.Frames.CORNERS, backdrop = Coolness.Backdrop.HEX))
        val l = (Layout.single(2, 1).withArea(Area(0, tool = "clock", look = look)) as Layout.Edit.Ok).layout
        val back = DesktopJson.read(DesktopJson.write(DesktopState(layout = l)))!!.layout!!
        assertEquals(look, back.area(0)!!.look)
        assertNull(DesktopJson.read(DesktopJson.write(DesktopState(layout = Layout.single(2, 1))))!!.layout!!.area(0)!!.look)
    }

    @Test
    fun unknownTriggersAreDropped() {
        val s = DesktopJson.read(
            """{"format":1,"layout":{"cols":1,"rows":1,"nextId":1,"cells":"0*1","areas":[{"id":0,"power":"stop","triggers":["face_down","warp_core"]}]}}"""
        )!!
        assertEquals(Area(0, power = Power.STOP, triggers = setOf(Trigger.FACE_DOWN)), s.layout!!.area(0))
    }

    @Test
    fun stateWithoutLayoutIsValid() {
        val back = DesktopJson.read(DesktopJson.write(DesktopState()))
        assertEquals(DesktopState(), back)
    }

    @Test
    fun brokenFilesReadAsNull() {
        assertNull(DesktopJson.read("not json"))
        assertNull(DesktopJson.read("""{"format":99}"""))
        assertNull(DesktopJson.read(
            """{"format":1,"layout":{"cols":2,"rows":1,"nextId":1,"cells":"0*2","areas":[{"id":0,"zoom":-1}]}}"""
        ))
        assertNull(DesktopJson.read(
            """{"format":1,"layout":{"cols":2,"rows":1,"nextId":1,"cells":"0*1,4*1","areas":[{"id":0}]}}"""
        ))
    }

    @Test
    fun symbolSizeIsClamped() {
        assertEquals(DesktopState.MAX_SYMBOL_SP, DesktopJson.read("""{"format":1,"symbolSp":500}""")!!.symbolSp)
    }
}
