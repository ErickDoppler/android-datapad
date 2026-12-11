package com.example.datapad.desk

import com.example.datapad.saver.SaverConfig

/**
 * The desktop as the user last edited it, and its persistence. One per
 * process (held by DatapadApp). Main thread only.
 *
 * [layout] is the layout on the grid the user last edited on. Every screen
 * size (rotation, a new symbol size) gets its own resampled view of it, and only
 * a real edit replaces it, so turning the device never degrades the layout.
 */
class Desktop(private val store: DesktopStore) {

    private var state: DesktopState = store.loadLive()
    private val listeners = ArrayList<() -> Unit>()

    val symbolSp: Float get() = state.symbolSp

    val theme: Theme get() = state.theme

    /**
     * New colours. [save] false shows them without writing the file (while a
     * slider is being dragged); the last call of an edit saves.
     */
    fun setTheme(t: Theme, save: Boolean = true) {
        if (t == state.theme && !save) return
        state = state.copy(theme = t)
        if (save) store.saveLive(state)
        listeners.toList().forEach { it() }
    }

    val saver: SaverConfig get() = state.saver

    fun setSaver(c: SaverConfig) {
        if (c == state.saver) return
        state = state.copy(saver = c)
        store.saveLive(state)
        listeners.toList().forEach { it() }
    }

    val cool: Coolness get() = state.cool

    fun setCool(c: Coolness) {
        if (c == state.cool) return
        state = state.copy(cool = c)
        store.saveLive(state)
        listeners.toList().forEach { it() }
    }

    /** The layout as last edited, or null before the first grid existed. */
    val layout: Layout? get() = state.layout

    /** Called after every change (edit, power change, a saved desktop loaded). */
    fun addListener(l: () -> Unit) {
        listeners += l
    }

    fun removeListener(l: () -> Unit) {
        listeners -= l
    }

    /** The layout for a [cols] x [rows] grid. The first call creates the blank desktop. */
    fun layoutFor(cols: Int, rows: Int): Layout {
        val src = state.layout ?: Layout.single(cols, rows).also { commit(it) }
        return src.resampled(cols, rows)
    }

    /** An edit made on the current grid becomes the new source, and is saved at once. */
    fun commit(layout: Layout) {
        state = state.copy(layout = layout)
        store.saveLive(state)
        listeners.toList().forEach { it() }
    }

    /** Changes an area's properties (tool, zoom, power, ...) without touching cells. */
    fun updateArea(area: Area): Boolean {
        val e = state.layout?.withArea(area) as? Layout.Edit.Ok ?: return false
        commit(e.layout)
        return true
    }

    /** The desktops the user saved. */
    val saves = DesktopSaves(store.savesDir).also { saves ->
        // The old single snapshot becomes the first save.
        store.takeLegacySnapshot()?.let { (s, time) ->
            saves.add(saves.nameFor("Snapshot", time), s, time)
        }
    }

    /** What the desktop is called, or empty. */
    val name: String get() = state.name

    /** The whole desktop as it is now, to save. */
    val current: DesktopState get() = state

    /** A ready-made desktop's layout replaces the layout; its name becomes the desktop's. */
    fun commit(layout: Layout, name: String) {
        state = state.copy(layout = layout, name = name)
        store.saveLive(state)
        listeners.toList().forEach { it() }
    }

    /** Replaces everything (layout, colours, screensaver, looks) with a saved desktop. */
    fun replaceWith(s: DesktopState) {
        state = s
        store.saveLive(state)
        listeners.toList().forEach { it() }
    }
}
