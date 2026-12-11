package com.example.datapad.desk

/** What the user asked an area's tool to do: double tap toggles RUN/STOP, triple tap HALT. */
enum class Power(val id: String) {
    /** Working. */
    RUN("run"),
    /** Paused: keeps its resources and its last picture (a paused player keeps its place). */
    STOP("stop"),
    /** Deep sleep: releases everything (sensors, mic, radio) until woken. */
    HALT("halt");

    companion object {
        fun of(id: String?): Power = values().firstOrNull { it.id == id } ?: RUN
    }
}

/**
 * Situations that take a tool out of RUN without the user. Which ones apply is
 * per area ([Area.triggers]), defaulting to the tool type's choice.
 */
enum class Trigger(val id: String, val label: String) {
    /** External power was cut: the tool is STOPPED (an event; the user resumes it). */
    POWER_CUT("power_cut", "POWER CUT"),
    /** Lying screen-down and still: held asleep until picked up. */
    FACE_DOWN("face_down", "FACE DOWN"),
    /** Battery below 25 % and not charging: held asleep. */
    BATTERY_LOW("battery_low", "BATTERY LOW"),
    /** Screen off: held asleep until it comes on. */
    SCREEN_OFF("screen_off", "SCREEN OFF");

    companion object {
        fun of(id: String): Trigger? = values().firstOrNull { it.id == id }
    }
}

/**
 * One working area. Which cells it covers is held by [Layout], not here, so an
 * area can be any shape: L-shapes, holes, separate pieces.
 *
 * @property id       stable for the area's lifetime; never reused within a layout.
 * @property parent   the area it was split from, or -1. Deleting an area gives
 *                    its cells back to its parent when the parent still exists.
 * @property tool     the tool's type id, or null for an empty area.
 * @property zoom     this area's own zoom (1 = the global symbol size).
 * @property config   the tool's own settings as a JSON object string. The
 *                    desktop stores it but never interprets it.
 * @property power    RUN / STOP / HALT as the user (or a power cut) left it.
 * @property triggers which [Trigger]s apply, or null for the tool's defaults.
 * @property look    this area's own colours and looks, or null for the desktop's.
 * @property turn     quarter turns clockwise the tool's picture is shown at (0..3): a tool
 *                    drawn for a tall area can lie on its side. Not saved by tools; the
 *                    desktop turns the canvas and the touches.
 */
data class Area(
    val id: Int,
    val parent: Int = -1,
    val tool: String? = null,
    val zoom: Float = 1f,
    val config: String = "{}",
    val power: Power = Power.RUN,
    val triggers: Set<Trigger>? = null,
    val turn: Int = 0,
    /** ADD COOLNESS for this area alone; null takes the desktop's looks. */
    val look: AreaLook? = null,
) {
    init {
        require(id >= 0) { "area id must be >= 0" }
        require(turn in 0..3) { "turn is quarter turns, 0..3" }
        require(zoom > 0f && zoom.isFinite()) { "zoom must be positive" }
    }

    companion object {
        const val MIN_ZOOM = 0.5f
        const val MAX_ZOOM = 4f
    }
}
