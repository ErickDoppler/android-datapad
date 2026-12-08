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
    /**
     * Keys typed in order on a keyboard with [zzzMods] held: capital letters
     * and digits, [KEYS_MIN] to [KEYS_MAX] of them; empty = off.
     */
    val zzzKeys: String = "",
    val zzzMods: Mods = Mods.CTRL_ALT,
    /** The folder ZZZ erases besides the datapad's own storage: a picker tree URI; empty = none. */
    val zzzFolder: String = "",
    val shadow: Shadow = Shadow.BLACK,
    /** What a condition does: shadow mode instead of the lock. */
    val conditionShadows: Boolean = false,
    val faceDown: Boolean = false,
    val shock: Shock = Shock.OFF,
    val clap: Boolean = false,
    val place: Place = Place.OFF,
    /** The place itself; [placeSet] is false until it has been taken from the GPS. */
    val placeLat: Double = 0.0,
    val placeLon: Double = 0.0,
    val placeSet: Boolean = false,
    val placeRadiusM: Int = 500,
) {
    /** Whether anything besides time is to be watched. */
    val watches: Boolean get() = faceDown || shock != Shock.OFF || clap || (place != Place.OFF && placeSet)

    val idleLockMs: Long get() = idleLockMin * 60_000L

    /** Whether any ZZZ trigger is armed. */
    val zzzArmed: Boolean get() = zzz && (zzzVolumePairs > 0 || zzzLongPresses > 0 || zzzKeys.isNotEmpty())

    fun toJson(): String = JSONObject()
        .put("lockOnLeave", lockOnLeave)
        .put("idleLockMin", idleLockMin)
        .put("zzz", zzz)
        .put("zzzVolumePairs", zzzVolumePairs)
        .put("zzzLongPresses", zzzLongPresses)
        .put("zzzKeys", zzzKeys)
        .put("zzzMods", zzzMods.id)
        .put("zzzFolder", zzzFolder)
        .put("shadow", shadow.id)
        .put("conditionShadows", conditionShadows)
        .put("faceDown", faceDown)
        .put("shock", shock.id)
        .put("clap", clap)
        .put("place", place.id)
        .put("placeLat", placeLat)
        .put("placeLon", placeLon)
        .put("placeSet", placeSet)
        .put("placeRadiusM", placeRadiusM)
        .toString()

    enum class Shadow(val id: String, val label: String) { BLACK("black", "BLACK"), BRICKED("bricked", "BRICKED") }

    /** [g] is the reading, gravity included, that counts as a knock. */
    enum class Shock(val id: String, val label: String, val g: Float) {
        OFF("off", "OFF", 0f), G2("2g", "2 G", 2f), G3("3g", "3 G", 3f), G5("5g", "5 G", 5f), DROP("drop", "DROP", 0f),
    }

    enum class Place(val id: String, val label: String) { OFF("off", "OFF"), LEAVING("leaving", "LEAVING"), ENTERING("entering", "ENTERING") }

    /** The modifiers held while the keys are typed. */
    enum class Mods(val id: String, val label: String, val ctrl: Boolean, val alt: Boolean, val shift: Boolean) {
        CTRL_ALT("ctrl_alt", "CTRL+ALT", true, true, false),
        CTRL_SHIFT("ctrl_shift", "CTRL+SHIFT", true, false, true),
        ALT_SHIFT("alt_shift", "ALT+SHIFT", false, true, true);

        /** Whether what is held down includes these. */
        fun held(ctrlDown: Boolean, altDown: Boolean, shiftDown: Boolean) =
            (!ctrl || ctrlDown) && (!alt || altDown) && (!shift || shiftDown)
    }

    companion object {
        const val KEYS_MIN = 3
        const val KEYS_MAX = 12
        const val PRESET_SHORT = "ZZZ"
        const val PRESET_LONG = "ZZZNOW"

        /** [typed] as a key sequence, or null if it cannot be one. */
        fun keys(typed: CharSequence): String? {
            if (typed.length !in KEYS_MIN..KEYS_MAX) return null
            val out = StringBuilder()
            for (c in typed) {
                val u = if (c in 'a'..'z') c - 32 else c
                if (u !in 'A'..'Z' && u !in '0'..'9') return null
                out.append(u)
            }
            return out.toString()
        }

        val IDLE_MINUTES = intArrayOf(0, 1, 5, 15, 30)
        val VOLUME_PAIRS = intArrayOf(0, 3, 5, 7)
        val LONG_PRESSES = intArrayOf(0, 3, 5)
        val RADII_M = intArrayOf(100, 500, 2000)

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
                    // Before sequences there was one switch for Ctrl+Alt+Z three times.
                    zzzKeys = if (o.has("zzzKeys")) keys(o.optString("zzzKeys")) ?: d.zzzKeys
                    else if (o.optBoolean("zzzKeyboard")) PRESET_SHORT else d.zzzKeys,
                    zzzMods = Mods.values().firstOrNull { it.id == o.optString("zzzMods") } ?: d.zzzMods,
                    zzzFolder = o.optString("zzzFolder"),
                    shadow = Shadow.values().firstOrNull { it.id == o.optString("shadow") } ?: d.shadow,
                    conditionShadows = o.optBoolean("conditionShadows"),
                    faceDown = o.optBoolean("faceDown"),
                    shock = Shock.values().firstOrNull { it.id == o.optString("shock") } ?: d.shock,
                    clap = o.optBoolean("clap"),
                    place = Place.values().firstOrNull { it.id == o.optString("place") } ?: d.place,
                    placeLat = o.optDouble("placeLat", 0.0).takeIf { it in -90.0..90.0 } ?: 0.0,
                    placeLon = o.optDouble("placeLon", 0.0).takeIf { it in -180.0..180.0 } ?: 0.0,
                    placeSet = o.optBoolean("placeSet"),
                    placeRadiusM = pick("placeRadiusM", RADII_M, d.placeRadiusM),
                )
            } catch (_: Exception) {
                SecurityConfig()
            }
        }
    }
}
