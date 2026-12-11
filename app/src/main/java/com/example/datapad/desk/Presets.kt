package com.example.datapad.desk

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Ready-made desktops: a list of tools and the rectangles they take, in fractions of the
 * screen. [build] draws them on a grid of any size, so a preset is right on every screen and
 * both orientations. Pure Kotlin, unit-tested.
 *
 * The rectangles of one preset tile the screen. When they do not (rounding, a slip in a
 * preset), a cell nobody claimed goes to the first area, so the layout is always valid.
 */
object Presets {

    /** The grid a preset is drawn on, and what it needs to size things in pixels. */
    class Screen(val cols: Int, val rows: Int, /** Height over width of one cell. */ val cellAspect: Double) {
        /** The strip down the right edge that holds the small battery. */
        val strip = 0.10

        /** The battery's height: about four rows, never a sliver and never a quarter of the screen. */
        val bar: Double get() = (4.0 / rows).coerceIn(0.08, 0.2)

        /** The width, as a fraction of the screen's width, of a square [fracOfHeight] of the screen's height tall. */
        fun square(fracOfHeight: Double): Double =
            (fracOfHeight * rows * cellAspect / cols).coerceIn(0.05, 0.5)
    }

    class Slot(
        val tool: String?,
        val x: Double, val y: Double, val w: Double, val h: Double,
        val config: String = "{}",
        /** The area's own looks (ADD COOLNESS), or null for the desktop's. */
        val look: AreaLook? = null,
    )

    class Preset(val id: String, val name: String, val about: String, val blank: Boolean = false, val slots: (Screen) -> List<Slot>)

    private fun slot(tool: String?, x: Double, y: Double, w: Double, h: Double, config: String = "{}", look: AreaLook? = null) =
        Slot(tool, x, y, w, h, config, look)

    /** Tool settings the presets ask for. */
    private const val GYRO = """{"rateMs":200,"details":false,"others":false,"formats":{
        "4":"GRAPH","1":"GRAPH","11":"NUMBERS","9":"NUMBERS",
        "2":"OFF","3":"OFF","5":"OFF","6":"OFF","8":"OFF","10":"OFF","12":"OFF","13":"OFF","14":"OFF","15":"OFF","16":"OFF","17":"OFF",
        "18":"OFF","19":"OFF","20":"OFF","21":"OFF","28":"OFF","29":"OFF","30":"OFF","31":"OFF","34":"OFF","35":"OFF","36":"OFF"}}"""
    /** A face that fits the narrow strip: the digital one wraps its date. */
    private const val STRIP_CLOCK = """{"face":"analog"}"""
    private const val NOTES = """{"tab":"RECORDINGS"}"""
    private const val MAP_ME = """{"zoom":15,"follow":true}"""

    /** The battery in the top right corner and what goes under it, down the right-hand strip. */
    private fun strip(s: Screen, below: String?): List<Slot> {
        val x = 1 - s.strip
        return listOf(
            slot("battery", x, 0.0, s.strip, s.bar),
            slot(below, x, s.bar, s.strip, 1 - s.bar, if (below == "clock") STRIP_CLOCK else "{}"),
        )
    }

    /**
     * Empty areas to fill by hand, with the battery small in the top right corner of a 10% strip
     * down the right edge. [cols] by [rows] tiles share the rest of the width and the full height.
     */
    private fun blank(id: String, name: String, about: String, cols: Int, rows: Int) =
        Preset(id, name, about, blank = true) { s ->
            val m = 1 - s.strip
            val out = ArrayList<Slot>()
            for (r in 0 until rows) for (c in 0 until cols)
                out += slot(null, m * c / cols, r.toDouble() / rows, m / cols, 1.0 / rows)
            out + strip(s, null)
        }

    val blanks: List<Preset> = listOf(
        blank("blank3", "THREE COLUMNS", "two equal columns and the battery strip", 2, 1),
        blank("blank1", "ONE WHOLE AREA", "one big area and the battery strip", 1, 1),
        blank("blank2", "TWO ROWS", "the big area split in two, top and bottom", 1, 2),
        blank("blank32", "GRID 3 BY 2", "a grid of 3 by 2 and the battery strip", 3, 2),
        blank("blank42", "GRID 4 BY 2", "a grid of 4 by 2 and the battery strip", 4, 2),
    )

    val all: List<Preset> = listOf(
        Preset("launchpad", "LAUNCHPAD", "every tool as an icon to tap, and on the right the few that stay live: the weather, system, barometer, battery, clock, level, compass and zooda") { _ ->
            // The layout the user arranged on the Note 3, a 112 by 31 grid, as fractions so it fits any screen.
            // Only the tools on the right listen to anything; the rest are icons, which cost nothing.
            listOf(
                slot("help", 0.0 / 112, 0.0 / 31, 12.0 / 112, 6.0 / 31),
                slot("files", 12.0 / 112, 0.0 / 31, 12.0 / 112, 6.0 / 31),
                slot("code", 24.0 / 112, 0.0 / 31, 12.0 / 112, 6.0 / 31),
                slot("runner", 36.0 / 112, 0.0 / 31, 12.0 / 112, 6.0 / 31),
                slot("notepad", 48.0 / 112, 0.0 / 31, 12.0 / 112, 6.0 / 31),
                slot("ssh", 0.0 / 112, 6.0 / 31, 12.0 / 112, 6.0 / 31),
                slot("serial", 12.0 / 112, 6.0 / 31, 12.0 / 112, 6.0 / 31),
                slot("sms", 24.0 / 112, 6.0 / 31, 12.0 / 112, 6.0 / 31),
                slot("keypad", 36.0 / 112, 6.0 / 31, 12.0 / 112, 6.0 / 31),
                slot("draw", 48.0 / 112, 6.0 / 31, 12.0 / 112, 6.0 / 31),
                slot("tonegen", 0.0 / 112, 12.0 / 31, 12.0 / 112, 6.0 / 31),
                slot("freqgen", 12.0 / 112, 12.0 / 31, 12.0 / 112, 6.0 / 31),
                slot("sdr", 24.0 / 112, 12.0 / 31, 12.0 / 112, 6.0 / 31),
                slot("spectrum", 36.0 / 112, 12.0 / 31, 12.0 / 112, 6.0 / 31),
                slot("waterfall", 48.0 / 112, 12.0 / 31, 12.0 / 112, 6.0 / 31),
                slot("map", 0.0 / 112, 18.0 / 31, 12.0 / 112, 6.0 / 31),
                slot("adsb", 12.0 / 112, 18.0 / 31, 12.0 / 112, 6.0 / 31),
                slot("weather", 24.0 / 112, 18.0 / 31, 12.0 / 112, 6.0 / 31),
                slot("forecast", 36.0 / 112, 18.0 / 31, 12.0 / 112, 6.0 / 31),
                slot("sensors", 48.0 / 112, 18.0 / 31, 12.0 / 112, 6.0 / 31),
                slot("camera", 0.0 / 112, 24.0 / 31, 12.0 / 112, 7.0 / 31),
                slot("gallery", 12.0 / 112, 24.0 / 31, 12.0 / 112, 7.0 / 31),
                slot("player", 24.0 / 112, 24.0 / 31, 12.0 / 112, 7.0 / 31, """{"repeat":"all","shuffle":false}"""),
                slot("playlist", 36.0 / 112, 24.0 / 31, 12.0 / 112, 7.0 / 31),
                slot("flashlight", 48.0 / 112, 24.0 / 31, 12.0 / 112, 7.0 / 31, """{"mode":"plain","pulse":500,"pause":200}"""),
                slot("weather", 60.0 / 112, 0.0 / 31, 40.0 / 112, 12.0 / 31),
                slot("battery", 100.0 / 112, 0.0 / 31, 12.0 / 112, 6.0 / 31),
                slot("clock", 100.0 / 112, 6.0 / 31, 12.0 / 112, 6.0 / 31, """{"face":"analog","h12":false,"sec":true}"""),
                slot("level", 100.0 / 112, 12.0 / 31, 12.0 / 112, 6.0 / 31),
                slot("compass", 100.0 / 112, 18.0 / 31, 12.0 / 112, 6.0 / 31, """{"view":0}"""),
                slot("zooda", 100.0 / 112, 24.0 / 31, 12.0 / 112, 7.0 / 31),
                slot("system", 60.0 / 112, 12.0 / 31, 40.0 / 112, 8.0 / 31),
                slot("pressure", 60.0 / 112, 20.0 / 31, 40.0 / 112, 11.0 / 31),
            )
        },
        Preset("dictaphone", "DICTAPHONE", "voice notes, level meter, player, battery") { s ->
            val m = 1 - s.strip
            listOf(
                slot("playlist", 0.0, 0.0, 0.38, 1.0, NOTES),
                slot("spectrum", 0.38, 0.0, m - 0.38, 0.5),
                slot("player", 0.38, 0.5, m - 0.38, 0.5),
            ) + strip(s, "clock")
        },
        Preset("player", "PLAYER", "player, telemetry, battery") { s ->
            val m = 1 - s.strip
            listOf(
                slot("player", 0.0, 0.0, 0.5, 1.0),
                slot("sensors", 0.5, 0.0, m - 0.5, 1.0),
            ) + strip(s, "clock")
        },
        Preset("radio", "RADIO", "frequency panel, FFT, waterfall, battery") { s ->
            val m = 1 - s.strip
            listOf(
                slot("sdrdial", 0.0, 0.0, 0.36, 1.0),
                slot("sdrfft", 0.36, 0.0, m - 0.36, 0.4),
                slot("sdrwf", 0.36, 0.4, m - 0.36, 0.6),
            ) + strip(s, "sdr")
        },
        Preset("coding", "CODING", "editor, two runners, battery") { s ->
            val m = 1 - s.strip
            listOf(
                slot("code", 0.0, 0.0, 0.55, 1.0),
                slot("runner", 0.55, 0.0, m - 0.55, 0.5),
                slot("runner", 0.55, 0.5, m - 0.55, 0.5),
            ) + strip(s, "clock")
        },
        Preset("hacker", "HACKER TOOLS", "files, SSH, zooda, tone and frequency generators, battery") { s ->
            val x = 1 - s.strip
            listOf(
                slot("files", 0.0, 0.0, 0.45, 1.0),
                slot("ssh", 0.45, 0.0, x - 0.45, 1.0),
                slot("battery", x, 0.0, s.strip, s.bar),
                slot("zooda", x, s.bar, s.strip, 0.45),
                slot("tonegen", x, s.bar + 0.45, s.strip, (1 - s.bar - 0.45) / 2),
                slot("freqgen", x, s.bar + 0.45 + (1 - s.bar - 0.45) / 2, s.strip, (1 - s.bar - 0.45) / 2),
            )
        },
        Preset("analysis", "ANALYSIS", "sound analysis, radio waterfall and frequency, telemetry, battery") { s ->
            val m = 1 - s.strip
            listOf(
                slot("spectrum", 0.0, 0.0, 0.4, 0.5),
                slot("sensors", 0.0, 0.5, 0.4, 0.5),
                slot("sdrwf", 0.4, 0.0, m - 0.4, 0.55),
                slot("sdrfreq", 0.4, 0.55, m - 0.4, 0.45),
            ) + strip(s, "sdr")
        },
        Preset("gyro", "GYRO", "horizon, turn rate and gyroscope graphs") { _ ->
            listOf(
                slot("horizon", 0.0, 0.0, 0.34, 0.55),
                slot("turn", 0.0, 0.55, 0.34, 0.45),
                slot("sensors", 0.34, 0.0, 0.66, 1.0, GYRO),
            )
        },
        Preset("hiking", "HIKING", "map, compass, zooda, weather, prediction") { _ ->
            listOf(
                slot("map", 0.0, 0.0, 0.5, 1.0, MAP_ME),
                slot("compass", 0.5, 0.0, 0.25, 0.4),
                slot("zooda", 0.75, 0.0, 0.25, 0.4),
                slot("weather", 0.5, 0.4, 0.25, 0.6),
                slot("forecast", 0.75, 0.4, 0.25, 0.6),
            )
        },
        Preset("aviation", "AVIATION", "horizon, speed, altitude, turn, compass, vertical speed") { _ ->
            val t = 1.0 / 3
            listOf(
                slot("horizon", 0.0, 0.0, t, 0.5), slot("speedo", t, 0.0, t, 0.5), slot("altimeter", 2 * t, 0.0, 1 - 2 * t, 0.5),
                slot("turn", 0.0, 0.5, t, 0.5), slot("compass", t, 0.5, t, 0.5), slot("vsi", 2 * t, 0.5, 1 - 2 * t, 0.5),
            )
        },
        Preset("techradio", "TECH RADIO", "COM radio, horizon, compass, vertical speed, ADS-B map, battery") { s ->
            val w = s.square(0.25)
            val m = 1 - s.strip
            listOf(
                slot("sdrdial", 0.0, 0.0, w, 0.25),
                slot("horizon", 0.0, 0.25, w, 0.25),
                slot("compass", 0.0, 0.5, w, 0.25),
                slot("vsi", 0.0, 0.75, w, 0.25),
                slot("adsb", w, 0.0, m - w, 1.0),
            ) + strip(s, "sdr")
        },
        Preset("marine", "MARINE", "compass, speed, heel, drift, trip, barometer") { _ ->
            val t = 1.0 / 3
            listOf(
                slot("compass", 0.0, 0.0, t, 0.5), slot("speedo", t, 0.0, t, 0.5), slot("heel", 2 * t, 0.0, 1 - 2 * t, 0.5),
                slot("drift", 0.0, 0.5, t, 0.5), slot("trip", t, 0.5, t, 0.5), slot("pressure", 2 * t, 0.5, 1 - 2 * t, 0.5),
            )
        },
        Preset("levels", "LEVELS", "a round bubble level, and tube levels across, up and on the diagonal, each in its own area, with a 3D globe compass") { s ->
            val c = 0.36
            listOf(
                slot("level", 0.0, 0.0, (1 - c) / 2, 0.5, """{"view":0}"""),
                slot("level", (1 - c) / 2, 0.0, (1 - c) / 2, 0.5, """{"view":1}"""),
                slot("level", 0.0, 0.5, (1 - c) / 2, 0.5, """{"view":2}"""),
                slot("level", (1 - c) / 2, 0.5, (1 - c) / 2, 0.5, """{"view":3}"""),
                slot("battery", 1 - c, 0.0, c, s.bar),
                slot("compass", 1 - c, s.bar, c, 1 - s.bar, """{"view":1}"""),
            )
        },
        Preset("camera", "CAMERA", "the camera on most of the screen, with battery, light meter, level and compass beside it") { s ->
            val c = 0.26
            val rest = 1 - s.bar
            listOf(
                slot("camera", 0.0, 0.0, 1 - c, 1.0),
                slot("battery", 1 - c, 0.0, c, s.bar),
                slot("light", 1 - c, s.bar, c, rest * 0.28),
                slot("level", 1 - c, s.bar + rest * 0.28, c, rest * 0.36),
                slot("compass", 1 - c, s.bar + rest * 0.64, c, rest * 0.36),
            )
        },
        Preset("time", "TIME TOOLS", "a world clock, a stopwatch and a timer in neon, with the battery and a clock beside them") { s ->
            val strip = s.strip * 1.6
            val m = 1 - strip
            listOf(
                slot("worldclock", 0.0, 0.0, m * 0.5, 1.0, WORLD, PINK),
                slot("stopwatch", m * 0.5, 0.0, m * 0.5, 0.5, "{}", CYAN),
                slot("timer", m * 0.5, 0.5, m * 0.5, 0.5, "{}", AMBER),
                slot("battery", m, 0.0, strip, s.bar, "{}", GREEN),
                slot("clock", m, s.bar, strip, 1 - s.bar, STRIP_CLOCK, GREEN),
            )
        },
        Preset("gpsmap", "GPS MAP", "the map on four fifths, and down the right: battery, weather prediction, clock and compass") { _ ->
            // The layout the user arranged on the Note 3: a 112 by 31 grid, the right strip 22 columns
            // wide, split 4, 7, 8 and 12 rows.
            val c = 22.0 / 112
            listOf(
                slot("map", 0.0, 0.0, 1 - c, 1.0, MAP_ME),
                slot("battery", 1 - c, 0.0, c, 4.0 / 31),
                slot("forecast", 1 - c, 4.0 / 31, c, 7.0 / 31),
                slot("clock", 1 - c, 11.0 / 31, c, 8.0 / 31),
                slot("compass", 1 - c, 19.0 / 31, c, 12.0 / 31),
            )
        },
    )

    // The TIME desktop is neon: each area in its own colour, over a pattern, with scan lines and glowing frames.
    private fun neon(main: Int, background: Int, frame: Int, backdrop: Coolness.Backdrop, frames: Coolness.Frames, scan: Coolness.Scan) =
        AreaLook(
            Theme(Theme.opaque(main), Theme.opaque(background), Theme.opaque(frame), 0.8f),
            Coolness(scan = scan, frames = frames, backdrop = backdrop, strength = 35),
        )

    private val PINK = neon(0xFF2A6D, 0x0D0221, 0xB967FF, Coolness.Backdrop.CIRCUIT, Coolness.Frames.GLOW, Coolness.Scan.FINE)
    private val CYAN = neon(0x05D9E8, 0x01012B, 0x05D9E8, Coolness.Backdrop.GRID, Coolness.Frames.CORNERS, Coolness.Scan.FINE)
    private val AMBER = neon(0xFFB000, 0x0A0600, 0xFF6E00, Coolness.Backdrop.HEX, Coolness.Frames.DASHED, Coolness.Scan.MEDIUM)
    private val GREEN = neon(0x39FF14, 0x020A02, 0x39FF14, Coolness.Backdrop.STARS, Coolness.Frames.GLOW, Coolness.Scan.FINE)
    private const val WORLD = """{"zones":["local","UTC","America/New_York","Europe/London","Asia/Tokyo","Australia/Sydney"],"sec":false}"""

    /** The ids of the tools a preset holds, each once, in layout order. */
    fun toolsOf(p: Preset): List<String> = p.slots(Screen(100, 30, 2.0)).mapNotNull { it.tool }.distinct()

    fun byId(id: String?): Preset? = (all + blanks).firstOrNull { it.id == id }

    /**
     * The preset on a [cols] x [rows] grid, every area a fresh one with the tool and settings the
     * preset gives it. Null only for a grid too small to hold the areas at all.
     */
    fun build(p: Preset, cols: Int, rows: Int, cellAspect: Double = 2.0): Layout? {
        if (cols < 1 || rows < 1) return null
        val slots = p.slots(Screen(cols, rows, cellAspect))
        if (slots.isEmpty() || slots.size > Layout.MAX_AREAS) return null
        val owner = IntArray(cols * rows) { -1 }
        for ((i, s) in slots.withIndex()) {
            val c0 = edge(s.x, cols)
            val c1 = max(edge(s.x + s.w, cols), min(c0 + 1, cols))
            val r0 = edge(s.y, rows)
            val r1 = max(edge(s.y + s.h, rows), min(r0 + 1, rows))
            for (r in r0 until r1) for (c in c0 until c1) owner[r * cols + c] = i
        }
        for (i in owner.indices) if (owner[i] < 0) owner[i] = 0
        val areas = slots.mapIndexed { i, s -> Area(i, tool = s.tool, config = s.config, look = s.look) }
        return Layout.of(cols, rows, owner, areas, slots.size)
    }

    /** Whole cells nearest a fractional edge, so neighbours share their edge exactly. */
    private fun edge(f: Double, n: Int): Int = (f * n).roundToInt().coerceIn(0, n)
}
