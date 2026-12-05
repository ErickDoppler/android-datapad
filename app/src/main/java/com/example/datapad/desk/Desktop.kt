package com.example.datapad.desk

/**
 * The desktop as the user last edited it, and its persistence. Main thread only.
 *
 * [source] is the layout on the grid the user last edited on. Every screen size
 * (rotation, a new symbol size) gets its own resampled view of it, and only a
 * real edit replaces it, so turning the device back and forth never degrades
 * the layout.
 */
class Desktop(private val store: DesktopStore) {

    private var state: DesktopState = store.loadLive()

    val symbolSp: Float get() = state.symbolSp

    /** The layout for a [cols] x [rows] grid. The first call creates the blank desktop. */
    fun layoutFor(cols: Int, rows: Int): Layout {
        val src = state.layout ?: Layout.single(cols, rows).also { commit(it) }
        return src.resampled(cols, rows)
    }

    /** An edit made on the current grid becomes the new source, and is saved at once. */
    fun commit(layout: Layout) {
        state = state.copy(layout = layout)
        store.saveLive(state)
    }

    fun saveAll(): Boolean = store.saveSnapshot(state)

    fun hasSnapshot(): Boolean = store.hasSnapshot()

    /** Replaces the desktop with the Save All snapshot. False if there is none or it is unreadable. */
    fun loadAll(): Boolean {
        val snap = store.loadSnapshot() ?: return false
        state = snap
        store.saveLive(state)
        return true
    }
}
