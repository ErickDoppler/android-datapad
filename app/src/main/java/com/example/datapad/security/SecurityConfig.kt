package com.example.datapad.security

import org.json.JSONObject

/**
 * SETTINGS > SECURITY, apart from the secret itself (that is [SecretHash] in
 * [SecurityStore]). Kept in its own preferences, never in `desktop.json`, so
 * Save All / Load All can neither carry the lock away nor take it off. Pure:
 * unit-tested.
 */
data class SecurityConfig(
    /** Lock when the datapad leaves the screen: screen off, Home, another app. */
    val lockOnLeave: Boolean = true,
    /** Minutes without a touch or a key before it locks; 0 = never. One of [IDLE_MINUTES]. */
    val idleLockMin: Int = 0,
    /** Master switch: with it off no trigger counts. */
    val zzz: Boolean = false,
    /** Volume up then down, this many times in a row; 0 = off. One of [VOLUME_PAIRS]. */
    val zzzVolumePairs: Int = 0,
    /** Presses of two seconds or more, this many in a row; 0 = off. One of [LONG_PRESSES]. */
    val zzzLongPresses: Int = 0,
    /** Ctrl+Alt+Z three times on a keyboard. */
    val zzzKeyboard: Boolean = false,
) {
    val idleLockMs: Long get() = idleLockMin * 60_000L

    /** Whether any ZZZ trigger is armed. */
    val zzzArmed: Boolean get() = zzz && (zzzVolumePairs > 0 || zzzLongPresses > 0 || zzzKeyboard)

    fun toJson(): String = JSONObject()
        .put("lockOnLeave", lockOnLeave)
        .put("idleLockMin", idleLockMin)
        .put("zzz", zzz)
        .put("zzzVolumePairs", zzzVolumePairs)
        .put("zzzLongPresses", zzzLongPresses)
        .put("zzzKeyboard", zzzKeyboard)
        .toString()

    companion object {
        val IDLE_MINUTES = intArrayOf(0, 1, 5, 15, 30)
        val VOLUME_PAIRS = intArrayOf(0, 3, 5, 7)
        val LONG_PRESSES = intArrayOf(0, 3, 5)

        /** Missing or out-of-range values fall back one by one; unreadable text gives the defaults. */
        fun parse(json: String?): SecurityConfig {
            if (json.isNullOrEmpty()) return SecurityConfig()
            return try {
                val o = JSONObject(json)
                val d = SecurityConfig()
                fun pick(key: String, allowed: IntArray, def: Int) = o.optInt(key, def).let { if (it in allowed) it else def }
                SecurityConfig(
                    lockOnLeave = o.optBoolean("lockOnLeave", d.lockOnLeave),
                    idleLockMin = pick("idleLockMin", IDLE_MINUTES, d.idleLockMin),
                    zzz = o.optBoolean("zzz", d.zzz),
                    zzzVolumePairs = pick("zzzVolumePairs", VOLUME_PAIRS, d.zzzVolumePairs),
                    zzzLongPresses = pick("zzzLongPresses", LONG_PRESSES, d.zzzLongPresses),
                    zzzKeyboard = o.optBoolean("zzzKeyboard", d.zzzKeyboard),
                )
            } catch (_: Exception) {
                SecurityConfig()
            }
        }
    }
}
