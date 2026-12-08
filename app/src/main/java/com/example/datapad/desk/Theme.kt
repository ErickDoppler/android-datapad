package com.example.datapad.desk

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The desktop's colours, chosen in SETTINGS and saved with the desktop. Every
 * other colour of the chrome is derived from these four, so a choice always
 * gives a consistent look: dim text is the main colour sunk into the
 * background, the frame is its colour at [frameBrightness] over the
 * background.
 *
 * Colours are opaque ARGB ints. Pure: no Android colour classes, so it is
 * unit-tested.
 */
data class Theme(
    val main: Int = DEFAULT_MAIN,
    val background: Int = DEFAULT_BACKGROUND,
    val frame: Int = DEFAULT_MAIN,
    /** 0 = frames vanish into the background, 1 = frames at full [frame] colour. */
    val frameBrightness: Float = DEFAULT_FRAME_BRIGHTNESS,
    /** The colour of text, or null to write in the main colour. */
    val text: Int? = null,
) {
    /** What text is written in. */
    val ink: Int get() = text ?: main

    /** What area borders are drawn in. */
    val frameLine: Int get() = mix(background, frame, frameBrightness)

    /** Secondary text: labels, units, axes. */
    val dim: Int get() = mix(background, ink, 0.45f)

    /** Faint grid of Draw Split. */
    val gridBase: Int get() = mix(background, frame, 0.18f)
    val gridBrush: Int get() = mix(background, frame, 0.5f)

    /** Menus and panels: the background lifted a touch towards the main colour. */
    val panel: Int get() = mix(background, main, 0.05f)

    fun toJson(): JSONObject = JSONObject().apply {
        put("main", hex(main))
        put("background", hex(background))
        put("frame", hex(frame))
        put("frameBrightness", frameBrightness.toDouble())
        text?.let { put("text", hex(it)) }
    }

    companion object {
        const val DEFAULT_MAIN = 0xFF00E5FF.toInt()
        const val DEFAULT_BACKGROUND = 0xFF000000.toInt()
        const val DEFAULT_FRAME_BRIGHTNESS = 0.38f

        /** Missing or unreadable values fall back one by one, never the whole theme. */
        fun fromJson(o: JSONObject?): Theme {
            if (o == null) return Theme()
            val d = Theme()
            return Theme(
                main = parse(o.optString("main"), d.main),
                background = parse(o.optString("background"), d.background),
                frame = parse(o.optString("frame"), d.frame),
                frameBrightness = o.optDouble("frameBrightness", d.frameBrightness.toDouble()).toFloat()
                    .let { if (it.isFinite()) it.coerceIn(0f, 1f) else d.frameBrightness },
                text = o.optString("text").takeIf { it.isNotEmpty() }?.let { s -> parse(s, 0).takeIf { it != 0 } },
            )
        }

        fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)

        private fun parse(s: String, def: Int): Int {
            if (s.length != 7 || s[0] != '#') return def
            val v = s.substring(1).toIntOrNull(16) ?: return def
            return opaque(v)
        }

        fun opaque(rgb: Int) = rgb or 0xFF000000.toInt()

        private fun r(c: Int) = (c shr 16) and 0xFF
        private fun g(c: Int) = (c shr 8) and 0xFF
        private fun b(c: Int) = c and 0xFF

        fun rgb(r: Int, g: Int, b: Int) = opaque((r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255))

        /** [a] at t = 0, [b] at t = 1. */
        fun mix(a: Int, b: Int, t: Float): Int {
            val u = t.coerceIn(0f, 1f)
            fun ch(x: Int, y: Int) = (x + (y - x) * u).roundToInt()
            return rgb(ch(r(a), r(b)), ch(g(a), g(b)), ch(b(a), b(b)))
        }

        /** [c] with [alpha] (0..255). */
        fun withAlpha(c: Int, alpha: Int) = (c and 0xFFFFFF) or (alpha.coerceIn(0, 255) shl 24)

        /** Hue 0..360, saturation and value 0..1 to an opaque colour. */
        fun hsv(h: Float, s: Float, v: Float): Int {
            val hh = ((h % 360f) + 360f) % 360f / 60f
            val c = v * s
            val x = c * (1 - abs(hh % 2 - 1))
            val (r1, g1, b1) = when (hh.toInt()) {
                0 -> Triple(c, x, 0f)
                1 -> Triple(x, c, 0f)
                2 -> Triple(0f, c, x)
                3 -> Triple(0f, x, c)
                4 -> Triple(x, 0f, c)
                else -> Triple(c, 0f, x)
            }
            val m = v - c
            return rgb(((r1 + m) * 255).roundToInt(), ((g1 + m) * 255).roundToInt(), ((b1 + m) * 255).roundToInt())
        }

        /** An opaque colour to (hue 0..360, saturation 0..1, value 0..1). */
        fun toHsv(col: Int): FloatArray {
            val rf = r(col) / 255f
            val gf = g(col) / 255f
            val bf = b(col) / 255f
            val mx = max(rf, max(gf, bf))
            val mn = min(rf, min(gf, bf))
            val d = mx - mn
            val h = when {
                d == 0f -> 0f
                mx == rf -> 60f * (((gf - bf) / d) % 6f)
                mx == gf -> 60f * ((bf - rf) / d + 2f)
                else -> 60f * ((rf - gf) / d + 4f)
            }.let { if (it < 0f) it + 360f else it }
            return floatArrayOf(h, if (mx == 0f) 0f else d / mx, mx)
        }

        /** Quick picks shown above each colour's sliders. */
        val PRESETS = intArrayOf(
            0xFF00E5FF.toInt(), // cyan
            0xFF39FF14.toInt(), // phosphor green
            0xFFFFB000.toInt(), // amber
            0xFFFF2A6D.toInt(), // hot pink
            0xFFB967FF.toInt(), // violet
            0xFF3D7BFF.toInt(), // blue
            0xFFFFFFFF.toInt(), // white
            0xFF7A7A7A.toInt(), // grey
            0xFF000000.toInt(), // black
            0xFF06121A.toInt(), // night blue
        )
    }
}
