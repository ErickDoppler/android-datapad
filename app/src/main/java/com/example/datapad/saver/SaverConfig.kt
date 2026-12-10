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
    /** How opaque the dark plate behind the clock is, in percent: 0 shows the saver straight through. One of [PLATES]. */
    val plate: Int = DEFAULT_PLATE,
    /** Lock the desktop when the screensaver starts, if a PIN or password is set. */
    val lock: Boolean = true,
    /** Each screensaver's own look, by kind id; a kind with none uses [Look.defaultFor]. Never the desktop's colours. */
    val looks: Map<String, Look> = emptyMap(),
) {
    /**
     * One screensaver's colour and how it moves and is drawn. [speed] and [density] are multipliers
     * (1 = as designed); [quality] 0..2 trades smoothness and detail against battery and heat.
     */
    data class Look(
        val color: Int,
        val speed: Float = 1f,
        val density: Float = 1f,
        val quality: Int = 1,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("color", String.format("#%06X", color and 0xFFFFFF))
            .put("speed", speed.toDouble())
            .put("density", density.toDouble())
            .put("quality", quality)

        companion object {
            fun defaultFor(k: Kind) = Look(when (k) {
                Kind.MATRIX -> 0xFF00FF41.toInt()
                Kind.WALL -> 0xFF00E5FF.toInt()
                Kind.HOLE -> 0xFFFFB000.toInt()
                Kind.OFF -> 0xFF00E5FF.toInt()
            })

            fun fromJson(o: JSONObject?, d: Look): Look {
                if (o == null) return d
                val s = o.optString("color")
                val col = if (s.length == 7 && s[0] == '#') s.substring(1).toIntOrNull(16)?.let { 0xFF000000.toInt() or it } else null
                return Look(
                    color = col ?: d.color,
                    speed = o.optDouble("speed", d.speed.toDouble()).toFloat().let { if (it in SPEEDS.first()..SPEEDS.last()) it else d.speed },
                    density = o.optDouble("density", d.density.toDouble()).toFloat().let { if (it in DENSITIES.first()..DENSITIES.last()) it else d.density },
                    quality = o.optInt("quality", d.quality).coerceIn(0, 2),
                )
            }
        }
    }

    fun look(k: Kind): Look = looks[k.id] ?: Look.defaultFor(k)

    fun withLook(k: Kind, l: Look): SaverConfig = copy(looks = looks + (k.id to l))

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
        .put("plate", plate)
        .put("lock", lock)
        .put("looks", JSONObject().also { j -> for ((k, v) in looks) j.put(k, v.toJson()) })

    companion object {
        val WAITS = intArrayOf(1, 2, 5, 10, 15, 30)
        const val DEFAULT_WAIT = 5
        val PLATES = intArrayOf(0, 25, 50, 75, 100)
        const val DEFAULT_PLATE = 75
        val SPEEDS = floatArrayOf(0.25f, 0.5f, 1f, 1.5f, 2f, 3f)
        val DENSITIES = floatArrayOf(0.5f, 0.75f, 1f, 1.5f, 2f)
        val QUALITIES = arrayOf("LOW", "MEDIUM", "HIGH")

        /** Opaque colours to pick from: name and value. */
        val COLORS = listOf(
            "GREEN" to 0xFF00FF41.toInt(), "CYAN" to 0xFF00E5FF.toInt(), "AMBER" to 0xFFFFB000.toInt(),
            "RED" to 0xFFFF3030.toInt(), "MAGENTA" to 0xFFFF2BD6.toInt(), "BLUE" to 0xFF3A7BFF.toInt(),
            "WHITE" to 0xFFFFFFFF.toInt(),
        )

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
                lock = o.optBoolean("lock", d.lock),
                plate = o.optInt("plate", d.plate).let { if (it in PLATES) it else d.plate },
                looks = Kind.values().filter { it != Kind.OFF }.mapNotNull { k ->
                    o.optJSONObject("looks")?.optJSONObject(k.id)?.let { k.id to Look.fromJson(it, Look.defaultFor(k)) }
                }.toMap(),
            )
        }
    }
}
