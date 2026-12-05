package com.example.datapad.desk

/**
 * One working area. Which cells it covers is held by [Layout], not here, so an
 * area can be any shape: L-shapes, holes, separate pieces.
 *
 * @property id      stable for the area's lifetime; never reused within a layout.
 * @property parent  the area it was split from, or -1. Deleting an area gives
 *                   its cells back to its parent when the parent still exists.
 * @property tool    the tool's type id, or null for an empty area.
 * @property zoom    this area's own zoom (1 = the global symbol size).
 * @property config  the tool's own settings as a JSON object string. The
 *                   desktop stores it but never interprets it.
 */
data class Area(
    val id: Int,
    val parent: Int = -1,
    val tool: String? = null,
    val zoom: Float = 1f,
    val config: String = "{}",
) {
    init {
        require(id >= 0) { "area id must be >= 0" }
        require(zoom > 0f && zoom.isFinite()) { "zoom must be positive" }
    }

    companion object {
        const val MIN_ZOOM = 0.5f
        const val MAX_ZOOM = 4f
    }
}
