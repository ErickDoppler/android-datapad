package com.example.datapad.desk

/**
 * How the screen is divided: a [cols] x [rows] grid of symbol cells, every cell
 * owned by exactly one area. Immutable (every edit returns a new Layout), so a
 * layout can be handed to the render or tool threads without copying.
 *
 * Pure Kotlin: no Android types, unit-tested on the JVM.
 */
class Layout private constructor(
    val cols: Int,
    val rows: Int,
    private val owner: IntArray,
    /** Areas in creation order. May include areas with no cells in a resampled grid. */
    val areas: List<Area>,
    /** The id the next split will use. Ids are never reused. */
    val nextId: Int,
) {

    sealed class Edit {
        /** [areaId] is the area the edit created or changed. */
        data class Ok(val layout: Layout, val areaId: Int) : Edit()
        data class Refused(val reason: String) : Edit()
    }

    val cellCount: Int get() = owner.size

    fun ownerAt(col: Int, row: Int): Int = owner[row * cols + col]

    fun ownerAt(index: Int): Int = owner[index]

    fun area(id: Int): Area? = areas.firstOrNull { it.id == id }

    fun cellsOf(id: Int): Int = owner.count { it == id }

    /** The owner array, copied. For serialisation and tests. */
    fun ownersCopy(): IntArray = owner.copyOf()

    /** True when a split of [areaId] can succeed: room for one more area, and two cells to share. */
    fun canSplit(areaId: Int): Boolean =
        areas.size < MAX_AREAS && cellsOf(areaId) >= 2

    /**
     * Cuts the [drawn] cells (a mask over the whole grid) out of [areaId] into a
     * new area. Every drawn cell must belong to [areaId], and the drawn cells
     * may not be the whole area: a split leaves two areas.
     */
    fun split(areaId: Int, drawn: BooleanArray): Edit {
        if (drawn.size != owner.size) return Edit.Refused("mask does not match the grid")
        area(areaId) ?: return Edit.Refused("no area $areaId")
        if (areas.size >= MAX_AREAS) return Edit.Refused("already $MAX_AREAS areas")

        var taken = 0
        var left = 0
        for (i in owner.indices) {
            if (drawn[i]) {
                if (owner[i] != areaId) return Edit.Refused("the drawing leaves area $areaId")
                taken++
            } else if (owner[i] == areaId) {
                left++
            }
        }
        if (taken == 0) return Edit.Refused("nothing drawn")
        if (left == 0) return Edit.Refused("the drawing covers the whole area")

        val id = nextId
        val next = owner.copyOf()
        for (i in next.indices) if (drawn[i]) next[i] = id
        return Edit.Ok(Layout(cols, rows, next, areas + Area(id, parent = areaId), id + 1), id)
    }

    /**
     * Deletes [areaId] and gives its cells to its parent or, when the parent is
     * gone, to the neighbour sharing the longest border. Its children are
     * re-parented to whichever area received the cells. The last area cannot go.
     */
    fun remove(areaId: Int): Edit {
        val gone = area(areaId) ?: return Edit.Refused("no area $areaId")
        if (areas.size == 1) return Edit.Refused("the last area cannot be deleted")

        val receiver = gone.parent.takeIf { p -> p != areaId && area(p) != null }
            ?: longestBorderNeighbour(areaId)
            ?: areas.first { it.id != areaId }.id // no cells in this grid: any will do

        val next = owner.copyOf()
        for (i in next.indices) if (next[i] == areaId) next[i] = receiver
        val kept = areas.filter { it.id != areaId }.map {
            if (it.parent == areaId) it.copy(parent = receiver) else it
        }
        return Edit.Ok(Layout(cols, rows, next, kept, nextId), receiver)
    }

    /** Replaces an area's properties (tool, zoom, config). Cells are unchanged. */
    fun withArea(area: Area): Edit {
        val i = areas.indexOfFirst { it.id == area.id }
        if (i < 0) return Edit.Refused("no area ${area.id}")
        val list = areas.toMutableList().also { it[i] = area }
        return Edit.Ok(Layout(cols, rows, owner, list, nextId), area.id)
    }

    /**
     * The same layout on a grid of another size (rotation, a new global symbol
     * size): each new cell takes the owner of the old cell under its centre. A
     * small area can lose all its cells on a coarser grid; it stays in [areas]
     * and comes back with the grid, because the caller always resamples from the
     * layout as the user last edited it, never from a resampled copy.
     */
    fun resampled(newCols: Int, newRows: Int): Layout {
        require(newCols > 0 && newRows > 0)
        if (newCols == cols && newRows == rows) return this
        val next = IntArray(newCols * newRows)
        for (r in 0 until newRows) {
            val sr = ((r + 0.5) * rows / newRows).toInt().coerceIn(0, rows - 1)
            for (c in 0 until newCols) {
                val sc = ((c + 0.5) * cols / newCols).toInt().coerceIn(0, cols - 1)
                next[r * newCols + c] = owner[sr * cols + sc]
            }
        }
        return Layout(newCols, newRows, next, areas, nextId)
    }

    private fun longestBorderNeighbour(areaId: Int): Int? {
        val border = HashMap<Int, Int>()
        fun touch(i: Int) {
            val o = owner[i]
            if (o != areaId) border[o] = (border[o] ?: 0) + 1
        }
        for (r in 0 until rows) for (c in 0 until cols) {
            if (owner[r * cols + c] != areaId) continue
            if (c > 0) touch(r * cols + c - 1)
            if (c < cols - 1) touch(r * cols + c + 1)
            if (r > 0) touch((r - 1) * cols + c)
            if (r < rows - 1) touch((r + 1) * cols + c)
        }
        // Ties go to the older area, so the result never depends on HashMap order.
        return border.entries
            .sortedWith(
                compareByDescending<Map.Entry<Int, Int>> { it.value }
                    .thenBy { e -> areas.indexOfFirst { it.id == e.key } }
            )
            .firstOrNull()?.key
    }

    companion object {
        const val MAX_AREAS = 32

        /** One empty area covering the whole grid: the blank desktop. */
        fun single(cols: Int, rows: Int): Layout {
            require(cols > 0 && rows > 0)
            return Layout(cols, rows, IntArray(cols * rows), listOf(Area(0)), 1)
        }

        /**
         * Builds a layout from stored parts, or returns null when they do not
         * describe a valid one: every cell owned by a listed area, ids unique, at
         * most [MAX_AREAS], and [nextId] above every id.
         */
        fun of(cols: Int, rows: Int, owner: IntArray, areas: List<Area>, nextId: Int): Layout? {
            if (cols <= 0 || rows <= 0 || owner.size != cols * rows) return null
            if (areas.isEmpty() || areas.size > MAX_AREAS) return null
            val ids = areas.map { it.id }.toSet()
            if (ids.size != areas.size) return null
            if (nextId <= ids.max()) return null
            if (owner.any { it !in ids }) return null
            return Layout(cols, rows, owner.copyOf(), areas.toList(), nextId)
        }
    }
}
