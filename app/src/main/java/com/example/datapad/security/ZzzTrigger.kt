package com.example.datapad.security

/**
 * Counts the steps of the ZZZ triggers and says what is left. Pure: fed
 * events with their time, unit-tested. Main thread.
 *
 * Each trigger is a run of steps of one kind. A pause longer than [GAP_MS] between
 * one step ending and the next beginning, or a step of another trigger, starts
 * it again. A trigger only arms the wipe: the confirm screen still has to be held.
 */
class ZzzTrigger(var config: SecurityConfig) {

    sealed class Result {
        object None : Result()
        /** Part of a trigger seen: show [text] so the user knows what is left. */
        class Progress(val text: String) : Result()
        /** A trigger completed: ask to confirm. */
        object Fire : Result()
    }

    private enum class Kind { VOLUME, PRESS, KEYBOARD }

    private var kind: Kind? = null
    private var count = 0
    private var last = 0L
    private var volUpSeen = false

    fun reset() {
        kind = null
        count = 0
        volUpSeen = false
    }

    /** [start] is when this step began: a long press is timed from its release, the gap to its start. */
    private fun step(k: Kind, now: Long, start: Long = now): Int {
        if (kind != k || start - last > GAP_MS) {
            kind = k
            count = 0
            volUpSeen = false
        }
        last = now
        return count
    }

    /** A volume key pressed. A pair is up then down. */
    fun onVolume(up: Boolean, now: Long): Result {
        val need = config.zzzVolumePairs
        if (!config.zzz || need <= 0) return Result.None
        step(Kind.VOLUME, now)
        if (up) {
            volUpSeen = true
            return Result.None
        }
        if (!volUpSeen) return Result.None
        volUpSeen = false
        count++
        if (count >= need) { reset(); return Result.Fire }
        return Result.Progress("ZZZ: ${need - count} MORE VOLUME UP+DOWN")
    }

    /** A press held [heldMs] and let go. Only presses of [PRESS_MS] or more count. */
    fun onLongPress(heldMs: Long, now: Long): Result {
        val need = config.zzzLongPresses
        if (!config.zzz || need <= 0 || heldMs < PRESS_MS) return Result.None
        step(Kind.PRESS, now, now - heldMs)
        count++
        if (count >= need) { reset(); return Result.Fire }
        val left = need - count
        return Result.Progress("ZZZ: 2-SECOND PRESS DETECTED. PRESS FOR 2 SECONDS $left MORE TIME" + if (left > 1) "S." else ".")
    }

    /**
     * A letter or digit typed with the configured modifiers held. [count] is how
     * much of the sequence the latest keys spell, so one key too many does not
     * lose what still fits (ZZZZNOW completes ZZZNOW).
     */
    fun onKey(key: Char, now: Long): Result {
        val want = config.zzzKeys
        if (!config.zzz || want.isEmpty()) return Result.None
        step(Kind.KEYBOARD, now)
        val typed = want.take(count) + key
        count = (minOf(typed.length, want.length) downTo 1).firstOrNull { typed.endsWith(want.take(it)) } ?: 0
        if (count == 0) return Result.None
        if (count >= want.length) { reset(); return Result.Fire }
        val left = want.drop(count).toList().joinToString("+")
        return Result.Progress("ZZZ: PRESS ${config.zzzMods.label}+$left")
    }

    companion object {
        const val GAP_MS = 3_000L
        const val PRESS_MS = 2_000L
    }
}
