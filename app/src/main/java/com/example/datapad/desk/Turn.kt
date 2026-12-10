package com.example.datapad.desk

/**
 * An area turned in quarter steps: the desktop rotates the canvas the tool draws
 * on, so touches have to be turned back the same way before the tool sees them.
 * Pure: unit-tested.
 */
object Turn {

    /**
     * A touch at ([dx], [dy]) from the area's centre, on the screen, as the tool
     * sees it: the inverse of the clockwise [turn] quarter turns. Result in [out].
     */
    fun toTool(turn: Int, dx: Float, dy: Float, out: FloatArray) {
        when (turn and 3) {
            1 -> { out[0] = dy; out[1] = -dx }
            2 -> { out[0] = -dx; out[1] = -dy }
            3 -> { out[0] = -dy; out[1] = dx }
            else -> { out[0] = dx; out[1] = dy }
        }
    }
}
