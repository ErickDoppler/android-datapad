package com.example.datapad.ui

import com.example.datapad.desk.Layout

/**
 * Draw Split state: which cells of [areaId] are drawn, and the brush.
 *
 * The brush is a coarser grid laid over the base one, [brush] x [brush] cells,
 * anchored at the screen's top-left corner. Touching a brush cell toggles it as
 * a whole: if every one of its cells (inside the area) is drawn it is cleared,
 * otherwise it is filled. So a big brush swallows the undrawn cells under it,
 * and the base grid is always there to fall back to with brush 1.
 */
class SplitEditor(val layout: Layout, val areaId: Int) {

    val drawn = BooleanArray(layout.cellCount)
    var drawnCount = 0
        private set

    var brush = 1
        set(v) {
            field = v.coerceIn(1, MAX_BRUSH)
        }

    fun inArea(col: Int, row: Int): Boolean = layout.ownerAt(col, row) == areaId

    /** Identifies the brush cell containing (col, row), for "entered a new cell" checks. */
    fun brushKey(col: Int, row: Int): Long = ((row / brush).toLong() shl 32) or (col / brush).toLong()

    /** Toggles the brush cell under (col, row). Cells outside the area are never touched. */
    fun toggle(col: Int, row: Int) {
        val c0 = col / brush * brush
        val r0 = row / brush * brush
        val c1 = minOf(c0 + brush, layout.cols)
        val r1 = minOf(r0 + brush, layout.rows)
        var inside = 0
        var allDrawn = true
        for (r in r0 until r1) for (c in c0 until c1) {
            if (!inArea(c, r)) continue
            inside++
            if (!drawn[r * layout.cols + c]) allDrawn = false
        }
        if (inside == 0) return
        val set = !allDrawn
        for (r in r0 until r1) for (c in c0 until c1) {
            if (!inArea(c, r)) continue
            val i = r * layout.cols + c
            if (drawn[i] != set) {
                drawn[i] = set
                drawnCount += if (set) 1 else -1
            }
        }
    }

    companion object {
        const val MAX_BRUSH = 8
    }
}
