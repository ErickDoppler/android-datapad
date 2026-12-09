package com.example.datapad.sketch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SketchTest {

    @Test
    fun aStrokeKeepsItsPointsInOrder() {
        val sk = Sketch()
        val s = sk.begin(0xFF00FF, 4f, 1f, 2f)
        for (i in 2..100) s.add(i.toFloat(), i * 2f) // past the first buffer, so it has to grow
        assertEquals(100, s.count)
        assertEquals(1f, s.x(0), 0f)
        assertEquals(2f, s.y(0), 0f)
        assertEquals(100f, s.x(99), 0f)
        assertEquals(200f, s.y(99), 0f)
    }

    @Test
    fun undoTakesTheLastStrokeAndStopsWhenThereIsNone() {
        val sk = Sketch()
        sk.begin(1, 1f, 0f, 0f)
        val second = sk.begin(2, 1f, 0f, 0f)
        assertEquals(2, sk.size)
        assertTrue(sk.undo())
        assertEquals(1, sk.size)
        assertTrue(second !in sk.strokes)
        assertTrue(sk.undo())
        assertFalse(sk.undo())
    }

    @Test
    fun theOldestStrokeIsRetiredNotLostWhenThereAreTooMany() {
        val sk = Sketch(maxStrokes = 3)
        val retired = ArrayList<Int>()
        sk.onRetire = { retired.add(it.color) }
        for (i in 1..5) sk.begin(i, 1f, 0f, 0f)
        assertEquals(3, sk.size)
        assertEquals(listOf(1, 2), retired)
        assertEquals(listOf(3, 4, 5), sk.strokes.map { it.color })
    }

    @Test
    fun clearEmptiesTheList() {
        val sk = Sketch()
        sk.begin(1, 1f, 0f, 0f)
        sk.clear()
        assertEquals(0, sk.size)
        assertFalse(sk.undo())
    }
}
