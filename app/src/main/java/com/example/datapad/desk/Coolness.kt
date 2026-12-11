package com.example.datapad.desk

import org.json.JSONObject

/**
 * ADD COOLNESS: the looks laid over the desktop, saved with it. The colours
 * themselves stay in [Theme]; a [Tone] is a ready-made set of them.
 *
 * Pure, so it is unit-tested.
 */
data class Coolness(
    val scan: Scan = Scan.OFF,
    val frames: Frames = Frames.LINE,
    val backdrop: Backdrop = Backdrop.NONE,
    /** How strongly the backdrop shows over the background colour, in percent. */
    val strength: Int = DEFAULT_STRENGTH,
    /** Goes up when the user picks another picture, so it is loaded again. */
    val picture: Int = 0,
) {
    /** CRT scan lines: dark every [period] pixels (scaled to the screen) at [alpha]. */
    enum class Scan(val id: String, val label: String, val period: Int, val alpha: Int) {
        OFF("off", "OFF", 0, 0),
        FINE("fine", "FINE", 3, 70),
        MEDIUM("medium", "MEDIUM", 4, 110),
        HEAVY("heavy", "HEAVY", 6, 150),
    }

    /** How the borders between areas are drawn. */
    enum class Frames(val id: String, val label: String) {
        LINE("line", "LINE"),
        DOUBLE("double", "DOUBLE"),
        GLOW("glow", "GLOW"),
        DASHED("dashed", "DASHED"),
        CORNERS("corners", "CORNERS"),
        NONE("none", "NONE"),
    }

    /** What lies behind the tools. */
    enum class Backdrop(val id: String, val label: String) {
        NONE("none", "NONE"),
        GRID("grid", "GRID"),
        HEX("hex", "HEX"),
        CIRCUIT("circuit", "CIRCUIT"),
        STARS("stars", "STARS"),
        PICTURE("picture", "PICTURE"),
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("scan", scan.id)
        put("frames", frames.id)
        put("backdrop", backdrop.id)
        put("strength", strength)
        put("picture", picture)
    }

    companion object {
        val STRENGTHS = listOf(10, 20, 35, 60, 100)
        const val DEFAULT_STRENGTH = 35

        /** Missing or unknown values fall back one by one. */
        fun fromJson(o: JSONObject?): Coolness {
            if (o == null) return Coolness()
            return Coolness(
                scan = Scan.values().firstOrNull { it.id == o.optString("scan") } ?: Scan.OFF,
                frames = Frames.values().firstOrNull { it.id == o.optString("frames") } ?: Frames.LINE,
                backdrop = Backdrop.values().firstOrNull { it.id == o.optString("backdrop") } ?: Backdrop.NONE,
                strength = o.optInt("strength", DEFAULT_STRENGTH).takeIf { it in STRENGTHS } ?: DEFAULT_STRENGTH,
                picture = o.optInt("picture", 0),
            )
        }
    }
}

/**
 * The looks of one area on its own: its colours and everything ADD COOLNESS offers. An area without one
 * takes the desktop's.
 */
data class AreaLook(val theme: Theme = Theme(), val cool: Coolness = Coolness()) {
    fun toJson(): JSONObject = JSONObject().put("theme", theme.toJson()).put("cool", cool.toJson())

    companion object {
        fun fromJson(o: JSONObject?): AreaLook? =
            if (o == null) null else AreaLook(Theme.fromJson(o.optJSONObject("theme")), Coolness.fromJson(o.optJSONObject("cool")))
    }
}

/** Ready-made colour sets. */
enum class Tone(val label: String, val theme: Theme) {
    CYAN("CYAN", Theme()),
    PHOSPHOR("PHOSPHOR", tone(0x39FF14, 0x000000)),
    AMBER("AMBER", tone(0xFFB000, 0x0A0600)),
    SYNTHWAVE("SYNTHWAVE", tone(0xFF2A6D, 0x0D0221, frame = 0xB967FF, brightness = 0.6f)),
    ICE("ICE", tone(0xCFE8FF, 0x06121A, frame = 0x3D7BFF, brightness = 0.55f)),
    ALERT("RED ALERT", tone(0xFF3B30, 0x120000, brightness = 0.5f)),
    PAPER("PAPER", tone(0x1A1A1A, 0xD8D4C4, brightness = 0.5f));
}

private fun tone(main: Int, background: Int, frame: Int = main, brightness: Float = Theme.DEFAULT_FRAME_BRIGHTNESS) =
    Theme(Theme.opaque(main), Theme.opaque(background), Theme.opaque(frame), brightness)

/** The corners of the areas, for the CORNERS frame style. */
object Corners {
    /** A corner of one area at grid point ([col], [row]); the area lies towards ([dx], [dy]). */
    data class Corner(val col: Int, val row: Int, val dx: Int, val dy: Int)

    /**
     * Every convex corner of every area on a [cols] x [rows] grid: a cell whose
     * neighbours across and down both belong to someone else (or are off the
     * screen).
     */
    fun find(cols: Int, rows: Int, owner: (Int, Int) -> Int): List<Corner> {
        val out = ArrayList<Corner>()
        for (r in 0 until rows) for (c in 0 until cols) {
            val me = owner(c, r)
            for (dx in intArrayOf(1, -1)) for (dy in intArrayOf(1, -1)) {
                val nc = c - dx
                val nr = r - dy
                val across = nc in 0 until cols && owner(nc, r) == me
                val down = nr in 0 until rows && owner(c, nr) == me
                if (!across && !down) out += Corner(if (dx > 0) c else c + 1, if (dy > 0) r else r + 1, dx, dy)
            }
        }
        return out
    }
}
