package com.example.datapad.desk

import org.junit.Assert.assertEquals
import org.junit.Test

class TurnTest {

    private fun map(turn: Int, dx: Float, dy: Float) = FloatArray(2).also { Turn.toTool(turn, dx, dy, it) }.map { it + 0f } // + 0f: no negative zero

    @Test
    fun aTouchOnTheScreensRightOfAnAreaTurnedClockwiseIsOnTheToolsTop() {
        // Turned 90 clockwise, the tool's top edge faces the screen's right.
        assertEquals(listOf(0f, -10f), map(1, 10f, 0f))
        // and the tool's right edge faces the screen's bottom.
        assertEquals(listOf(10f, 0f), map(1, 0f, 10f))
    }

    @Test
    fun halfAndThreeQuarterTurns() {
        assertEquals(listOf(-3f, -4f), map(2, 3f, 4f))
        assertEquals(listOf(-4f, 3f), map(3, 3f, 4f))
        assertEquals(listOf(3f, 4f), map(0, 3f, 4f))
    }

    @Test
    fun fourQuarterTurnsAreNoTurn() {
        var x = 7f
        var y = -2f
        // Applying the inverse of one turn four times returns where it began.
        repeat(4) {
            val o = FloatArray(2)
            Turn.toTool(1, x, y, o)
            x = o[0]; y = o[1]
        }
        assertEquals(7f, x, 0f)
        assertEquals(-2f, y, 0f)
    }

    @Test
    fun theTurnSurvivesTheDesktopFile() {
        val l = Layout.single(4, 4).withArea(Area(0, tool = "clock", turn = 3)) as Layout.Edit.Ok
        val json = DesktopJson.write(DesktopState(layout = l.layout))
        assertEquals(3, DesktopJson.read(json)!!.layout!!.area(0)!!.turn)
        // An old file has no turn: upright.
        assertEquals(0, DesktopJson.read(DesktopJson.write(DesktopState(layout = Layout.single(4, 4))))!!.layout!!.area(0)!!.turn)
    }
}
