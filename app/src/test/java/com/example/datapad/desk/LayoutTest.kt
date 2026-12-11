package com.example.datapad.desk

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutTest {

    private fun mask(l: Layout, vararg cells: Pair<Int, Int>): BooleanArray =
        BooleanArray(l.cellCount).also { m -> cells.forEach { (c, r) -> m[r * l.cols + c] = true } }

    private fun rect(l: Layout, c0: Int, r0: Int, c1: Int, r1: Int): BooleanArray =
        BooleanArray(l.cellCount).also { m ->
            for (r in r0..r1) for (c in c0..c1) m[r * l.cols + c] = true
        }

    private fun ok(e: Layout.Edit): Layout.Edit.Ok {
        assertTrue("expected Ok, got $e", e is Layout.Edit.Ok)
        return e as Layout.Edit.Ok
    }

    private fun refused(e: Layout.Edit) =
        assertTrue("expected Refused, got $e", e is Layout.Edit.Refused)

    @Test
    fun blankDesktopIsOneArea() {
        val l = Layout.single(4, 3)
        assertEquals(1, l.areas.size)
        assertEquals(12, l.cellsOf(0))
        assertTrue(l.canSplit(0))
    }

    @Test
    fun splitMakesANewAreaFromTheDrawnCells() {
        val l = Layout.single(4, 3)
        val e = ok(l.split(0, rect(l, 2, 0, 3, 2)))
        assertEquals(1, e.areaId)
        assertEquals(6, e.layout.cellsOf(0))
        assertEquals(6, e.layout.cellsOf(1))
        assertEquals(0, e.layout.area(1)!!.parent)
        assertEquals(2, e.layout.nextId)
        // The original is untouched.
        assertEquals(12, l.cellsOf(0))
    }

    @Test
    fun anyShapeIsAllowedIncludingDisjointPieces() {
        val l = Layout.single(5, 5)
        val e = ok(l.split(0, mask(l, 0 to 0, 4 to 4, 2 to 2)))
        assertEquals(3, e.layout.cellsOf(e.areaId))
    }

    @Test
    fun splitRefusesNothingWholeAreaAndForeignCells() {
        val l = Layout.single(3, 3)
        refused(l.split(0, BooleanArray(9)))
        refused(l.split(0, BooleanArray(9) { true }))
        val two = ok(l.split(0, rect(l, 0, 0, 0, 2))).layout
        // Cells of area 1 cannot be drawn into a split of area 0.
        refused(two.split(0, mask(two, 0 to 0, 1 to 0)))
        refused(l.split(7, mask(l, 0 to 0)))
        refused(l.split(0, BooleanArray(4)))
    }

    @Test
    fun atMost32Areas() {
        var l = Layout.single(8, 8)
        repeat(Layout.MAX_AREAS - 1) { i ->
            l = ok(l.split(0, mask(l, (i % 8) to (i / 8)))).layout
        }
        assertEquals(Layout.MAX_AREAS, l.areas.size)
        assertFalse(l.canSplit(0))
        refused(l.split(0, mask(l, 7 to 7)))
    }

    @Test
    fun removeGivesCellsBackToTheParent() {
        val l0 = Layout.single(4, 4)
        val l1 = ok(l0.split(0, rect(l0, 2, 0, 3, 3))).layout // area 1 = right half
        val l2 = ok(l1.split(1, rect(l1, 2, 0, 3, 1))).layout // area 2 = top right, child of 1
        val e = ok(l2.remove(2))
        assertEquals(1, e.areaId)
        assertEquals(8, e.layout.cellsOf(1))
        assertNull(e.layout.area(2))
    }

    @Test
    fun removeWithoutParentPicksTheLongestBorderAndReparentsChildren() {
        val l0 = Layout.single(6, 2)
        val l1 = ok(l0.split(0, rect(l0, 2, 0, 5, 1))).layout // 1 = cols 2..5
        val l2 = ok(l1.split(1, rect(l1, 4, 0, 5, 1))).layout // 2 = cols 4..5, child of 1
        // Removing 1 (parent 0 alive) gives its cells to 0, and 2 becomes 0's child.
        val e = ok(l2.remove(1))
        assertEquals(0, e.areaId)
        assertEquals(0, e.layout.area(2)!!.parent)
        // Now remove 0: its parent is -1, so its only neighbour, 2, takes it.
        val e2 = ok(e.layout.remove(0))
        assertEquals(2, e2.areaId)
        assertEquals(12, e2.layout.cellsOf(2))
    }

    @Test
    fun theLastAreaCannotBeRemoved() {
        refused(Layout.single(2, 2).remove(0))
    }

    @Test
    fun withAreaChangesPropertiesOnly() {
        val l = Layout.single(2, 2)
        val e = ok(l.withArea(Area(0, tool = "battery", zoom = 2f)))
        assertEquals("battery", e.layout.area(0)!!.tool)
        assertEquals(4, e.layout.cellsOf(0))
        refused(l.withArea(Area(9)))
    }

    @Test
    fun resampleKeepsProportionsAndIsLosslessFromTheSource() {
        val l0 = Layout.single(10, 10)
        val src = ok(l0.split(0, rect(l0, 5, 0, 9, 9))).layout // right half
        val big = src.resampled(20, 30)
        assertEquals(300, big.cellsOf(1))
        assertEquals(300, big.cellsOf(0))
        val back = big.resampled(10, 10)
        assertArrayEquals(src.ownersCopy(), back.ownersCopy())
    }

    @Test
    fun aTinyAreaCanVanishOnACoarseGridButStaysListed() {
        val l0 = Layout.single(10, 10)
        val src = ok(l0.split(0, mask(l0, 0 to 0))).layout
        val small = src.resampled(2, 2)
        assertEquals(0, small.cellsOf(1))
        assertNotNull(small.area(1))
        assertEquals(1, src.resampled(10, 10).cellsOf(1))
    }

    @Test
    fun ofRejectsInconsistentParts() {
        val a = listOf(Area(0), Area(1, parent = 0))
        assertNotNull(Layout.of(2, 1, intArrayOf(0, 1), a, 2))
        assertNull(Layout.of(2, 1, intArrayOf(0, 5), a, 2)) // unknown owner
        assertNull(Layout.of(2, 1, intArrayOf(0, 1), a, 1)) // nextId not above ids
        assertNull(Layout.of(2, 1, intArrayOf(0), a, 2)) // wrong size
        assertNull(Layout.of(2, 1, intArrayOf(0, 0), listOf(Area(0), Area(0)), 1)) // duplicate
        assertNull(Layout.of(1, 1, intArrayOf(0), (0..50).map { Area(it) }, 40)) // > 50
    }
}
