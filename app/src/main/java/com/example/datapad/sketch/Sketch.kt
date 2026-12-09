package com.example.datapad.sketch

/** One pen stroke: a colour, a width and the points the finger went through (x, y pairs). */
class Stroke(val color: Int, val width: Float) {
    var pts = FloatArray(32)
        private set
    var count = 0
        private set

    fun add(x: Float, y: Float) {
        if (count * 2 + 2 > pts.size) pts = pts.copyOf(pts.size * 2)
        pts[count * 2] = x
        pts[count * 2 + 1] = y
        count++
    }

    fun x(i: Int) = pts[i * 2]
    fun y(i: Int) = pts[i * 2 + 1]
}

/**
 * The strokes of a drawing that can still be undone. Older ones are handed to
 * [onRetire] (the tool paints them into its base picture) so a long session
 * does not grow without end; undo goes back as far as [maxStrokes] and no further.
 * Pure, so the undo rules are tested without a screen.
 */
class Sketch(private val maxStrokes: Int = 400) {
    private val list = ArrayList<Stroke>()

    /** Told of a stroke that can no longer be undone. */
    var onRetire: ((Stroke) -> Unit)? = null

    val strokes: List<Stroke> get() = list
    val size: Int get() = list.size

    /** Starts a stroke at (x, y) and returns it; add points with [Stroke.add]. */
    fun begin(color: Int, width: Float, x: Float, y: Float): Stroke {
        val s = Stroke(color, width)
        s.add(x, y)
        list.add(s)
        while (list.size > maxStrokes) onRetire?.invoke(list.removeAt(0))
        return s
    }

    /** Takes the last stroke away. False when there is nothing left to undo. */
    fun undo(): Boolean {
        if (list.isEmpty()) return false
        list.removeAt(list.size - 1)
        return true
    }

    fun clear() = list.clear()
}
