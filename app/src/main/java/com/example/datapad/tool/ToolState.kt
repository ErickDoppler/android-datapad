package com.example.datapad.tool

import com.example.datapad.desk.Power
import com.example.datapad.desk.Trigger

/** How much a tool may do right now. */
enum class Run {
    /** Working. */
    RUNNING,
    /** Paused: keep resources and the last picture, do no work. */
    STOPPED,
    /** Deep sleep: release every resource (sensors, mic, radio, players). */
    HALTED,
}

/**
 * A tool's effective state: what it may do, and why. [heldBy] is set when a
 * [Trigger] (not the user) is holding it asleep; it wakes by itself when the
 * condition clears.
 */
data class ToolState(val run: Run, val heldBy: Trigger? = null) {
    companion object {
        val RUNNING = ToolState(Run.RUNNING)
        val STOPPED = ToolState(Run.STOPPED)
        val HALTED = ToolState(Run.HALTED)
    }
}

/**
 * The one rule deciding a tool's state. Pure, so it is unit-tested rather than
 * discovered on a device at 2 % battery.
 *
 * The user's word comes first: HALT and STOP stand whatever the conditions.
 * Otherwise any enabled trigger whose condition is active holds the tool
 * asleep. POWER_CUT is not a condition but an event (the runtime turns it into
 * STOP), so it never appears here.
 */
object PowerPolicy {
    /** Trigger order when several hold at once: the one named is the first. */
    private val held = listOf(Trigger.BATTERY_LOW, Trigger.SCREEN_OFF, Trigger.FACE_DOWN)

    fun effective(power: Power, triggers: Set<Trigger>, active: Set<Trigger>): ToolState = when (power) {
        Power.HALT -> ToolState.HALTED
        Power.STOP -> ToolState.STOPPED
        Power.RUN -> held.firstOrNull { it in triggers && it in active }
            ?.let { ToolState(Run.HALTED, it) }
            ?: ToolState.RUNNING
    }
}
