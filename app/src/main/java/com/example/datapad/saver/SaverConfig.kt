package com.example.datapad.saver

import org.json.JSONObject

/**
 * The screensaver as chosen in SETTINGS > SCREENSAVER, saved with the desktop
 * as `"saver"`. Pure: unit-tested.
 */
data class SaverConfig(
    val kind: Kind = Kind.OFF,
    /** Minutes without a touch or a key before it starts. One of [WAITS]. */
    val waitMin: Int = DEFAULT_WAIT,
    /** The time drawn over it, drifting so it never burns in. */
    val clock: Boolean = true,
    val keepOn: KeepOn = KeepOn.CHARGING,
) {
    enum class Kind(val id: String, val label: String) {
        OFF("off", "OFF"),
        MATRIX("matrix", "MATRIX"),
        WALL("wall", "BLACK WALL"),
        HOLE("hole", "BLACK HOLE"),
    }

    /**
     * Whether the datapad holds the screen on while it is in front, so the
     * screensaver gets to start: the system's own timeout (a minute on many
     * devices) would otherwise switch the screen off first.
     */
    enum class KeepOn(val id: String, val label: String) {
        NO("no", "NO"),
        CHARGING("charging", "WHILE CHARGING"),
        ALWAYS("always", "ALWAYS"),
    }

    val waitMs: Long get() = waitMin * 60_000L

    /** Hold the screen on now? Never with the screensaver off: then the system decides. */
    fun keepScreenOn(plugged: Boolean): Boolean =
        kind != Kind.OFF && (keepOn == KeepOn.ALWAYS || (keepOn == KeepOn.CHARGING && plugged))

    fun toJson(): JSONObject = JSONObject()
        .put("kind", kind.id)
        .put("waitMin", waitMin)
        .put("clock", clock)
        .put("keepOn", keepOn.id)

    companion object {
        val WAITS = intArrayOf(1, 2, 5, 10, 15, 30)
        const val DEFAULT_WAIT = 5

        /** Missing or unknown values fall back one by one. */
        fun fromJson(o: JSONObject?): SaverConfig {
            if (o == null) return SaverConfig()
            val d = SaverConfig()
            val wait = o.optInt("waitMin", d.waitMin)
            return SaverConfig(
                kind = Kind.values().firstOrNull { it.id == o.optString("kind") } ?: d.kind,
                waitMin = if (wait in WAITS) wait else d.waitMin,
                clock = o.optBoolean("clock", d.clock),
                keepOn = KeepOn.values().firstOrNull { it.id == o.optString("keepOn") } ?: d.keepOn,
            )
        }
    }
}
